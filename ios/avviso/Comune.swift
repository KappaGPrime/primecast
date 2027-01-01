// L'avviso fisso «sei in diretta» (schermata di blocco e Dynamic Island), come la notifica di Android
import ActivityKit
import Foundation

@available(iOS 16.2, *)
struct PbLive: ActivityAttributes {
    struct ContentState: Codable, Hashable { var titolo: String; var testo: String }
    var inizio: Date
}
