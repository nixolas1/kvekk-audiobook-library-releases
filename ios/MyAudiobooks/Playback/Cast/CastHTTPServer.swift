import Foundation
import Network
import Darwin

/// Only pending requests are replaceable. A peer cannot evict another peer's
/// pending request by opening more sockets once it has two of its own.
struct CastPendingHeaders {
    private var entries: [(id: UUID, peer: NWEndpoint.Host)] = []
    func contains(_ id: UUID) -> Bool { entries.contains { $0.id == id } }
    mutating func remove(_ id: UUID) { entries.removeAll { $0.id == id } }
    mutating func admit(_ id: UUID, peer: NWEndpoint.Host, connections: Int) -> (accepted: Bool, evicted: UUID?) {
        let own = entries.filter { $0.peer == peer }
        let victim = own.count >= 2 ? own.first : (connections >= 8 ? entries.first : nil)
        if let victim { remove(victim.id) }
        else if connections >= 8 { return (false, nil) }
        entries.append((id, peer))
        return (true, victim?.id)
    }
}

/// LAN only, one explicitly approved asset, random capability per selection; never a directory server.
final class CastHTTPServer: @unchecked Sendable {
    private let addressProvider: @Sendable () -> String?
    private let interfaceType: NWInterface.InterfaceType?
    init(addressProvider: @escaping @Sendable () -> String? = { CastHTTPServer.wifiAddress() }, interfaceType: NWInterface.InterfaceType? = .wifi) { self.addressProvider=addressProvider;self.interfaceType=interfaceType }
    private let queue = DispatchQueue(label:"Kvekk.Cast.LocalMedia")
    private let lock = NSLock()
    private var listener: NWListener?
    private var connections: [UUID:NWConnection] = [:]
    private var pendingHeaders = CastPendingHeaders()
    private var approved: (path:String,media:CastAuthorizedMedia)?
    private var host: String?
    func start() async throws {
        guard let address=addressProvider() else { throw CastMediaError.noWiFi }
        try await withCheckedThrowingContinuation { (result:CheckedContinuation<Void,Error>) in
            queue.async { [self] in
                do {
                    let parameters=NWParameters.tcp
                    if let interfaceType=self.interfaceType { parameters.requiredInterfaceType = interfaceType }
                    parameters.requiredLocalEndpoint = .hostPort(host:NWEndpoint.Host(address),port:.any)
                    let listener=try NWListener(using:parameters)
                    self.lock.withLock { self.listener=listener;self.host=address }
                    var settled=false
                    listener.stateUpdateHandler={ state in
                        guard !settled else { return }
                        switch state {
                        case .ready: settled=true;result.resume()
                        case .failed: settled=true;result.resume(throwing:CastMediaError.unavailable)
                        case .cancelled: settled=true;result.resume(throwing:CastMediaError.unavailable)
                        default:break
                        }
                    }
                    listener.newConnectionHandler={ [weak self] connection in self?.accept(connection) }
                    listener.start(queue:self.queue)
                    self.queue.asyncAfter(deadline: .now()+12) {
                        guard !settled else { return }; settled=true; listener.cancel();result.resume(throwing:CastMediaError.unavailable)
                    }
                } catch { result.resume(throwing:CastMediaError.unavailable) }
            }
        }
    }
    func authorize(_ media: CastAuthorizedMedia) throws -> URL {
        try lock.withLock {
            guard let port=listener?.port,let host else { throw CastMediaError.unavailable }
            for connection in connections.values { connection.cancel() };connections=[:];pendingHeaders=CastPendingHeaders()
            let path="/"+UUID().uuidString+"/"+UUID().uuidString
            approved=(path,media)
            return URL(string:"http://\(host):\(port.rawValue)\(path)")!
        }
    }
    func revoke() {
        lock.withLock { approved=nil;for connection in connections.values { connection.cancel() };connections=[:];pendingHeaders=CastPendingHeaders() }
    }
    func stop() { revoke();lock.withLock { listener?.cancel();listener=nil;host=nil } }
    private func accept(_ connection:NWConnection) {
        let id=UUID()
        guard case let .hostPort(peer, _) = connection.endpoint else { connection.cancel(); return }
        let accepted = lock.withLock {
            let admission = pendingHeaders.admit(id, peer: peer, connections: connections.count)
            guard admission.accepted else { return false }
            if let victim = admission.evicted { connections.removeValue(forKey: victim)?.cancel() }
            connections[id] = connection
            return true
        }
        guard accepted else {connection.cancel();return}
        connection.stateUpdateHandler={ [weak self] state in if case .cancelled=state {self?.lock.withLock {self?.connections[id]=nil;self?.pendingHeaders.remove(id)}} }
        connection.start(queue:queue)
        receive(connection,id:id,data:Data())
        queue.asyncAfter(deadline:.now()+15) { [weak self,weak connection] in
            guard let self,let connection,self.lock.withLock({self.pendingHeaders.contains(id)}) else{return}
            // Bound clients that never finish a header; streaming sends refresh their own connection lifetime.
            connection.cancel()
        }
    }
    private func receive(_ connection:NWConnection,id:UUID,data:Data) {
        connection.receive(minimumIncompleteLength:1,maximumLength:16384-data.count) { [weak self] bytes,_,complete,error in
            guard let self else{return}
            var data=data;if let bytes {data.append(bytes)}
            guard data.count<=16384 else {connection.cancel();return}
            if data.range(of:Data("\r\n\r\n".utf8)) != nil {
                self.respond(connection,id:id,request:String(data:data,encoding:.utf8) ?? "")
            } else if !complete,error==nil,data.count<16384 {self.receive(connection,id:id,data:data)} else {connection.cancel()}
        }
    }
    private func respond(_ connection:NWConnection,id:UUID,request:String) {
        let asset=lock.withLock {approved}
        let reply=CastHTTPRequest.reply(request,expectedPath:asset?.path ?? "",media:asset?.media)
        // An invalid request remains evictable until its error response closes.
        if reply.status == 200 || reply.status == 206 {
            lock.withLock { pendingHeaders.remove(id) }
        }
        let headers="HTTP/1.1 \(reply.status) \([200:"OK",206:"Partial Content",404:"Not Found",416:"Range Not Satisfiable"][reply.status] ?? "Error")\r\n"+reply.headers.sorted{$0.key<$1.key}.map{"\($0.key): \($0.value)\r\n"}.joined()+"\r\n"
        connection.send(content:Data(headers.utf8),completion:.contentProcessed { [weak self] error in
            guard let self,error==nil,!reply.head,reply.count>0,let asset,let file=try? FileHandle(forReadingFrom:asset.media.url) else {connection.cancel();return}
            do {try file.seek(toOffset:UInt64(reply.offset));self.send(connection,file:file,remaining:reply.count,path:asset.path)} catch {try? file.close();connection.cancel()}
        })
    }
    private func send(_ connection:NWConnection,file:FileHandle,remaining:Int64,path:String) {
        guard remaining>0,lock.withLock({approved?.path==path && approved?.media.isCurrent()==true}) else {try? file.close();connection.cancel();return}
        do {
            guard let data=try file.read(upToCount:Int(min(65536,remaining))),!data.isEmpty else {try? file.close();connection.cancel();return}
            connection.send(content:data,completion:.contentProcessed { [weak self] error in
                guard let self,error==nil else {try? file.close();connection.cancel();return}
                if Int64(data.count)==remaining {try? file.close();connection.cancel()} else {self.send(connection,file:file,remaining:remaining-Int64(data.count),path:path)}
            })
        } catch {try? file.close();connection.cancel()}
    }
    static func wifiAddress()->String? {
        var list:UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list)==0 else{return nil};defer{freeifaddrs(list)}
        var cursor=list
        while let value=cursor {
            defer{cursor=value.pointee.ifa_next}
            guard let address=value.pointee.ifa_addr,address.pointee.sa_family==UInt8(AF_INET),String(cString:value.pointee.ifa_name).hasPrefix("en") else{continue}
            var text=[CChar](repeating:0,count:Int(NI_MAXHOST))
            guard getnameinfo(address,socklen_t(address.pointee.sa_len),&text,socklen_t(text.count),nil,0,NI_NUMERICHOST)==0 else{continue}
            let ip=String(cString:text),parts=ip.split(separator:".").compactMap{Int($0)}
            if parts.count==4 && (parts[0]==10 || (parts[0]==192 && parts[1]==168) || (parts[0]==172 && (16...31).contains(parts[1]))) {return ip}
        }
        return nil
    }
}
