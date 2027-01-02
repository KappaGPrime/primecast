// Come si vede l'avviso
import ActivityKit
import SwiftUI
import WidgetKit

private let giallo = Color(red: 1, green: 0xC8 / 255.0, blue: 0x3D / 255.0), rosso = Color(red: 0xE9 / 255.0, green: 0x19 / 255.0, blue: 0x3A / 255.0)

private struct Marchio: View { var lato: CGFloat
    var body: some View { Group { if let i = UIImage(named: "marchio") { Image(uiImage: i).resizable() } else { Circle().fill(rosso) } }.frame(width: lato, height: lato).clipShape(RoundedRectangle(cornerRadius: lato * 0.24)) } }
private struct Tempo: View { var da: Date
    var body: some View { Text(timerInterval: da...da.addingTimeInterval(24 * 3600), countsDown: false).monospacedDigit().foregroundColor(giallo) } }

private let italiano = Locale.preferredLanguages.first?.hasPrefix("it") ?? true
// «Termina»: la prima volta chiede conferma qui, senza aprire l'app
private struct Ferma: View { var s: PbLive.ContentState
    var body: some View { if #available(iOS 17.0, *), let t = s.tasto {
        if s.conferma { HStack(spacing: 8) { Text(italiano ? "Sei sicuro?" : "Are you sure?").font(.system(size: 14, weight: .semibold)).foregroundColor(.white); Spacer(minLength: 4)
            Button(intent: PbAnnulla()) { Text("No").font(.system(size: 14, weight: .bold)).foregroundColor(.white).padding(.horizontal, 18).padding(.vertical, 8).background(Capsule().fill(Color(white: 0.25))) }.buttonStyle(.plain)
            Button(intent: PbTermina()) { Text(italiano ? "Sì" : "Yes").font(.system(size: 14, weight: .bold)).foregroundColor(.white).padding(.horizontal, 20).padding(.vertical, 8).background(Capsule().fill(rosso)) }.buttonStyle(.plain) } }
        else { Button(intent: PbChiedi()) { Text(t).font(.system(size: 14, weight: .bold)).foregroundColor(.white).frame(maxWidth: .infinity).padding(.vertical, 8).background(Capsule().fill(Color(white: 0.2))) }.buttonStyle(.plain) } } } }

@main
struct PbAvviso: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: PbLive.self) { c in
            VStack(spacing: 10) {
                HStack(spacing: 12) {
                    Marchio(lato: 44)
                    VStack(alignment: .leading, spacing: 2) { HStack(spacing: 7) { Circle().fill(rosso).frame(width: 8, height: 8); Text(c.state.titolo).font(.system(size: 16, weight: .bold)).foregroundColor(.white).lineLimit(1).minimumScaleFactor(0.75) }; Text(c.state.testo).font(.system(size: 13)).foregroundColor(Color(white: 0.65)).lineLimit(2) }
                    Spacer(minLength: 8)
                    Tempo(da: c.state.inizio).font(.system(size: 16, weight: .bold)).frame(maxWidth: 76, alignment: .trailing).multilineTextAlignment(.trailing)
                }
                Ferma(s: c.state)
            }.padding(14).activityBackgroundTint(Color(red: 10 / 255, green: 10 / 255, blue: 15 / 255)).activitySystemActionForegroundColor(.white)
        } dynamicIsland: { c in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) { Marchio(lato: 40) }
                DynamicIslandExpandedRegion(.trailing) { Tempo(da: c.state.inizio).font(.system(size: 16, weight: .bold)).frame(maxWidth: 76).multilineTextAlignment(.trailing) }
                DynamicIslandExpandedRegion(.center) { Text(c.state.titolo).font(.system(size: 15, weight: .bold)).lineLimit(1).minimumScaleFactor(0.75) }
                DynamicIslandExpandedRegion(.bottom) { VStack(spacing: 8) { Text(c.state.testo).font(.system(size: 13)).foregroundColor(Color(white: 0.65)).lineLimit(1); Ferma(s: c.state) } }
            } compactLeading: { HStack(spacing: 5) { Circle().fill(rosso).frame(width: 8, height: 8); Marchio(lato: 20) } }
              compactTrailing: { Tempo(da: c.state.inizio).font(.system(size: 13, weight: .bold)).frame(maxWidth: 48).multilineTextAlignment(.trailing) }
              minimal: { Circle().fill(rosso).frame(width: 10, height: 10) }
              .keylineTint(rosso)
        }
    }
}
