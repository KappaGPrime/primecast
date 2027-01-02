// L'avviso fisso «sei in diretta» (schermata di blocco e Dynamic Island), come la notifica di Android
import ActivityKit
import AppIntents
import Foundation

@available(iOS 16.2, *)
struct PbLive: ActivityAttributes {
    struct ContentState: Codable, Hashable { var titolo: String; var testo: String; var tasto: String?; var conferma = false }
    var inizio: Date
}

// I tasti dell'avviso. Li preme chi guarda la schermata di blocco, ma girano dentro l'app.
@available(iOS 17.0, *)
struct PbChiedi: LiveActivityIntent {
    static let title: LocalizedStringResource = "Prime Broadcaster: termina"
    static let isDiscoverable = false
    init() {}
    func perform() async throws -> some IntentResult { await Tasti.conferma(true); return .result() }
}
@available(iOS 17.0, *)
struct PbAnnulla: LiveActivityIntent {
    static let title: LocalizedStringResource = "Prime Broadcaster: annulla"
    static let isDiscoverable = false
    init() {}
    func perform() async throws -> some IntentResult { await Tasti.conferma(false); return .result() }
}
@available(iOS 17.0, *)
struct PbTermina: LiveActivityIntent {
    static let title: LocalizedStringResource = "Prime Broadcaster: sì, termina"
    static let isDiscoverable = false
    init() {}
    func perform() async throws -> some IntentResult { Tasti.ferma?(); return .result() }
}
@available(iOS 16.2, *)
enum Tasti {
    nonisolated(unsafe) static var ferma: (@convention(c) () -> Void)?
    static func conferma(_ si: Bool) async {
        for a in Activity<PbLive>.activities { var s = a.content.state; s.conferma = si; await a.update(ActivityContent(state: s, staleDate: nil)) }
        guard si else { return }
        Task.detached { try? await Task.sleep(nanoseconds: 12_000_000_000) // nessuna risposta: torna com'era
            for a in Activity<PbLive>.activities where a.content.state.conferma { var s = a.content.state; s.conferma = false; await a.update(ActivityContent(state: s, staleDate: nil)) } }
    }
}
