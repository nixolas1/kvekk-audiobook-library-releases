import Foundation

/// Pure native port of Android's arena model. Rendering never owns collision geometry.
struct FrogGameState {
    enum Status { case ready, running, paused, ended }
    enum Hazard: Int, CaseIterable { case log, mushroom, flying, appIcon, playerIcon, logo, book, bookCover, sourceIcon }
    struct Obstacle { var x:Double; var width:Double; var height:Double; var kind:Hazard; var bottom:Double; var variant:Int
        func hits(_ frogHeight:Double)->Bool { x < 0.24 && x+width > 0.15 && frogHeight < bottom+height-0.012 && frogHeight+0.12 > bottom+0.012 }
    }
    struct Fly { var x:Double; var height:Double; var caught=false; var points:Int }
    struct Capture { var x:Double; var height:Double; var remaining=0.20 }
    private(set) var status:Status = .ready
    private(set) var height=0.0, velocity=0.0, distance=0.0, elapsed=0.0
    private(set) var score=0
    private(set) var obstacles:[Obstacle]=[]
    private(set) var flies:[Fly]=[]
    private(set) var capture:Capture?
    private var held=false, semanticHold=false
    private var heldTime=0.0, spawnIn=1.7
    private var spawned=0
    private var randomState:UInt64=7
    var speed:Double { Self.scrollSpeed(distance) }
    static func scrollSpeed(_ distance:Double)->Double { 0.40+0.80*distance/(distance+12) }
    static func reward(_ speed:Double)->Int { speed < 0.6 ? 1 : speed < 0.8 ? 2 : speed < 1 ? 3 : 4 }
    static func hazard(score:Int,index:Int)->Hazard {
        let count = score >= 90 ? 9 : score >= 80 ? 8 : score >= 65 ? 7 : score >= 50 ? 6 : score >= 35 ? 5 : score >= 20 ? 4 : score >= 10 ? 3 : 2
        return Hazard.allCases[index % count]
    }
    static func encounter(score:Int,index:Int,speed:Double)->[Obstacle] {
        let kind=hazard(score:score,index:index), airborne=[Hazard.flying,.appIcon,.playerIcon,.logo,.sourceIcon].contains(kind)
        var obstacle=Obstacle(x:1.08,width:kind == .log ? 0.085 : 0.065,height:kind == .log ? 0.055 : 0.07,kind:kind,bottom:airborne ? 0.20 : 0,variant:index)
        guard !airborne && score >= 25 else { return [obstacle] }
        let maxWidth=max(speed*0.46-0.09,obstacle.width), gap=0.02
        var count=score >= 100 && index % 5 == 0 ? 3 : score >= 50 && index % 4 == 0 ? 2 : 1
        while count > 1 && Double(count)*0.055+Double(count-1)*gap > maxWidth { count-=1 }
        if count > 1 { let width=min(0.085,(maxWidth-Double(count-1)*gap)/Double(count)); return (0..<count).map { Obstacle(x:obstacle.x+Double($0)*(width+gap),width:width,height:obstacle.height,kind:kind,bottom:0,variant:index) } }
        if [.log,.book,.bookCover].contains(kind) && index % 3 == 0 { obstacle.width=min(obstacle.width*1.6,maxWidth) }
        return [obstacle]
    }
    mutating func start() { self=FrogGameState(); status = .running }
    mutating func press() {
        if status == .ready || status == .ended { start() }; if status == .paused { status = .running }
        if status == .running && !held && height <= 0 { velocity=0.98; heldTime=0; held=true }
    }
    mutating func release() { held=false; semanticHold=false }
    mutating func accessibleHop(high:Bool) { press(); if high { semanticHold=held } else { release() } }
    mutating func pause() { if status == .running { status = .paused }; release() }
    mutating func advance(_ seconds:Double,motion:Bool) {
        guard status == .running else { return }; var remaining=min(0.05,max(0,seconds))
        while remaining > 0 && status == .running { let dt=min(remaining,1.0/120); step(dt,motion:motion); remaining-=dt }
    }
    func flyHeight(_ fly:Fly,motion:Bool)->Double { fly.height+(motion ? sin(elapsed*5+fly.height*17)*0.007 : 0) }
    private mutating func random()->Double { randomState = randomState &* 6364136223846793005 &+ 1442695040888963407; return Double(randomState >> 11)/Double(UInt64.max >> 11) }
    private mutating func step(_ dt:Double,motion:Bool) {
        elapsed+=dt
        if var value=capture { value.remaining-=dt; capture=value.remaining>0 ? value : nil }
        let pace=speed; distance+=pace*dt
        if held && heldTime<0.22 && velocity>0 { velocity+=2.1*dt; heldTime+=dt }; if semanticHold && heldTime>=0.22 { release() }
        velocity-=2.9*dt; height=max(0,height+velocity*dt); if height == 0 { velocity=0 }
        for i in obstacles.indices { obstacles[i].x-=pace*dt }; obstacles.removeAll { $0.x < -0.1 }
        for i in flies.indices { flies[i].x-=pace*dt }; flies.removeAll { $0.x < -0.1 }
        spawnIn-=dt
        if spawnIn<=0 {
            let encounter=Self.encounter(score:score,index:spawned,speed:pace); spawned+=1
            let first=encounter[0], last=encounter[encounter.count-1], airborne=first.bottom>0
            obstacles+=encounter
            let lead=airborne ? max(0.20,pace*0.55) : 0.13, height=airborne ? 0.045 : random()<0.5 ? 0.16 : 0.27
            flies.append(Fly(x:1.08-lead,height:height,points:Self.reward(pace)))
            spawnIn=1.7+random()*0.6+(last.x+last.width-first.x-first.width)/pace
        }
        for i in flies.indices {
            let y=flyHeight(flies[i],motion:motion)
            if !flies[i].caught && (0.125...0.265).contains(flies[i].x) && (height-0.02...height+0.12).contains(y) { capture=Capture(x:flies[i].x,height:y); score+=flies[i].points; flies[i].caught=true }
        }
        if obstacles.contains(where:{ $0.hits(height) }) { status = .ended; release() }
    }
}
