// Dalla parte dell'app: accende, aggiorna e spegne l'avviso. Chiamata da Kotlin.
import ActivityKit
import Foundation

@_cdecl("pb_avviso")
public func pbAvviso(_ titolo: UnsafePointer<CChar>?, _ testo: UnsafePointer<CChar>?) {
    guard #available(iOS 16.2, *) else { return }
    let t = titolo.map { String(cString: $0) }, s = testo.map { String(cString: $0) } ?? ""
    Coda.metti {
        guard let t else { for a in Activity<PbLive>.activities { await a.end(nil, dismissalPolicy: .immediate) }; return }
        let c = ActivityContent(state: PbLive.ContentState(titolo: t, testo: s), staleDate: nil)
        if let a = Activity<PbLive>.activities.first(where: { $0.activityState == .active }) { await a.update(c); return }
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        do { _ = try Activity.request(attributes: PbLive(inizio: Date()), content: c) } catch { NSLog("PB avviso: \(error)") }
    }
}
// una cosa alla volta, nell'ordine in cui arrivano
private enum Coda {
    static let (flusso, entra) = AsyncStream<@Sendable () async -> Void>.makeStream()
    static let lavoro = Task.detached { for await f in flusso { await f() } }
    static func metti(_ f: @escaping @Sendable () async -> Void) { _ = lavoro; entra.yield(f) }
}
