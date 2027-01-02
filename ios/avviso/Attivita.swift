// Dalla parte dell'app: accende, aggiorna e spegne l'avviso. Chiamata da Kotlin.
import ActivityKit
import Foundation

@_cdecl("pb_avviso")
public func pbAvviso(_ titolo: UnsafePointer<CChar>?, _ testo: UnsafePointer<CChar>?, _ tasto: UnsafePointer<CChar>?) {
    guard #available(iOS 16.2, *) else { return }
    let t = titolo.map { String(cString: $0) }, s = testo.map { String(cString: $0) } ?? "", k = tasto.map { String(cString: $0) }
    Coda.metti {
        guard let t else { for a in Activity<PbLive>.activities { await a.end(nil, dismissalPolicy: .immediate) }; return }
        let a = Activity<PbLive>.activities.first(where: { $0.activityState == .active }), prima = a?.content.state // il tempo riparte quando cambia quello che sta facendo (dallo schermo pronto alla diretta)
        let c = ActivityContent(state: PbLive.ContentState(titolo: t, testo: s, tasto: k, inizio: prima?.titolo == t ? prima!.inizio : Date()), staleDate: nil)
        if let a { await a.update(c); return }
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        do { _ = try Activity.request(attributes: PbLive(), content: c) } catch { NSLog("PB avviso: \(error)") }
    }
}
@_cdecl("pb_avviso_tasto")
public func pbAvvisoTasto(_ f: @escaping @convention(c) () -> Void) { if #available(iOS 16.2, *) { Tasti.ferma = f } }
// una cosa alla volta, nell'ordine in cui arrivano
private enum Coda {
    static let (flusso, entra) = AsyncStream<@Sendable () async -> Void>.makeStream()
    static let lavoro = Task.detached { for await f in flusso { await f() } }
    static func metti(_ f: @escaping @Sendable () async -> Void) { _ = lavoro; entra.yield(f) }
}
