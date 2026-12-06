import Foundation

struct CastPlaybackPoint: Equatable, Sendable {
    let bookID: String
    let track: Int
    let position: Double
    let playing: Bool
}
/// The receiver must confirm a current selection; requests never manufacture listening progress.
struct CastPlaybackHandoff {
    private(set) var point: CastPlaybackPoint?
    private(set) var generation = UUID()
    mutating func begin(_ point: CastPlaybackPoint) -> UUID { generation=UUID();self.point=point;return generation }
    mutating func receive(_ value: CastPlaybackPoint, generation: UUID) -> Bool {
        guard self.generation==generation,let old=point,old.bookID==value.bookID,old.track==value.track,value.position.isFinite,value.position>=0 else{return false}
        point=value;return true
    }
    mutating func disconnect() -> CastPlaybackPoint? {
        defer{point=nil;generation=UUID()}
        return point.map{.init(bookID:$0.bookID,track:$0.track,position:$0.position,playing:false)}
    }
}
@MainActor protocol CastPlaybackRouting: AnyObject {
    var active: Bool { get }
    var position: Double { get }
    func play()
    func pause()
    func seek(track: Int, position: Double, autoplay: Bool)
    func setRate(_ rate: Float)
    func setVolume(_ volume: Float)
    func stop()
    func revokeSelection()
}
