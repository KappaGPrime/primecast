import XCTest

// Allarga l'avviso, preme «Termina» e poi «No»; blocca il telefono, lo riaccende, preme «Termina» e poi «Sì». Le foto vanno nella cartella DOVE
final class Dita: XCTestCase {
    let sb = XCUIApplication(bundleIdentifier: "com.apple.springboard"), dove = ProcessInfo.processInfo.environment["DOVE"] ?? "/tmp"
    func foto(_ n: String) { try? XCUIScreen.main.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: "\(dove)/\(n).png")) }
    func scrivi(_ n: String, _ s: String) { try? s.write(toFile: "\(dove)/\(n).txt", atomically: true, encoding: .utf8) }
    var detto = ""; func dico(_ s: String) { detto += s + "\n"; scrivi("dita", detto) }
    @discardableResult func premi(_ t: String) -> Bool { let e = sb.descendants(matching: .any).matching(NSPredicate(format: "label == %@", t)).firstMatch
        guard e.waitForExistence(timeout: 8) else { dico("manca «\(t)»"); return false }; dico("premo «\(t)» \(e.frame)"); e.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap(); Thread.sleep(forTimeInterval: 2.5); return true }
    func blocco() { let d = XCUIDevice.shared, s = NSSelectorFromString("pressLockButton"); if d.responds(to: s) { d.perform(s) } else { dico("manca il tasto laterale") } }
    func testAvviso() { continueAfterFailure = true
        sb.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.033)).press(forDuration: 1.5); Thread.sleep(forTimeInterval: 1.5); foto("isola"); scrivi("isola", sb.debugDescription)
        if premi("Termina la diretta") { foto("isola_conferma"); premi("No"); foto("isola_no") }
        XCUIDevice.shared.press(.home); Thread.sleep(forTimeInterval: 1.5)
        blocco(); Thread.sleep(forTimeInterval: 2.5); blocco(); Thread.sleep(forTimeInterval: 3); foto("blocco"); scrivi("blocco", sb.debugDescription)
        for t in ["Allow", "Consenti", "Always Allow", "Consenti sempre"] where sb.buttons[t].exists { dico("iOS chiede il permesso"); sb.buttons[t].tap(); Thread.sleep(forTimeInterval: 1.5); foto("blocco"); break }
        if premi("Termina la diretta") { foto("blocco_conferma"); if !premi("Sì") { premi("Yes") }; foto("blocco_dopo") }
        scrivi("fine_dita", sb.debugDescription) }
}
