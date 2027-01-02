// La finestrella con la tua faccia sopra il gioco. iOS tiene accesa la fotocamera dietro alle altre app solo così
// (è la stessa delle videochiamate); si sposta e si allarga col dito, e chi guarda la vede perché è sullo schermo.
import AVFoundation
import AVKit
import UIKit

private final class Foto: UIView {
    override class var layerClass: AnyClass { AVSampleBufferDisplayLayer.self }
    var strato: AVSampleBufferDisplayLayer { layer as! AVSampleBufferDisplayLayer }
}
private final class Posto: UIView {
    let foto = Foto(); var angolo: CGFloat = 0 { didSet { setNeedsLayout() } }
    override func layoutSubviews() { super.layoutSubviews(); let b = bounds, storto = abs(sin(angolo)) > 0.5
        foto.transform = .identity; foto.bounds = CGRect(x: 0, y: 0, width: storto ? b.height : b.width, height: storto ? b.width : b.height); foto.center = CGPoint(x: b.midX, y: b.midY); foto.transform = CGAffineTransform(rotationAngle: angolo) }
}
private final class Finestrella: NSObject, AVPictureInPictureControllerDelegate {
    nonisolated(unsafe) static var una: Finestrella?
    nonisolated(unsafe) static var strato: AVSampleBufferDisplayLayer?
    nonisolated(unsafe) static var verso = 1
    let posto = Posto(), dentro = AVPictureInPictureVideoCallViewController(), pip: AVPictureInPictureController
    init(_ vista: UIView) {
        pip = AVPictureInPictureController(contentSource: .init(activeVideoCallSourceView: vista, contentViewController: dentro))
        super.init()
        dentro.view.backgroundColor = .black; posto.frame = dentro.view.bounds; posto.autoresizingMask = [.flexibleWidth, .flexibleHeight]; posto.addSubview(posto.foto); dentro.view.addSubview(posto)
        posto.foto.strato.videoGravity = .resizeAspectFill; posto.clipsToBounds = true
        pip.delegate = self; pip.canStartPictureInPictureAutomaticallyFromInline = true; gira()
    }
    func gira() { let v = Self.verso; posto.angolo = v == 6 ? .pi / 2 : v == 8 ? -.pi / 2 : v == 3 ? .pi : 0; dentro.preferredContentSize = v == 6 || v == 8 ? CGSize(width: 160, height: 120) : CGSize(width: 120, height: 160) }
    func pictureInPictureController(_ c: AVPictureInPictureController, failedToStartPictureInPictureWithError e: Error) { NSLog("PB finestrella: \(e)") }
    func pictureInPictureControllerDidStartPictureInPicture(_ c: AVPictureInPictureController) { NSLog("PB finestrella aperta") }
    func pictureInPictureControllerDidStopPictureInPicture(_ c: AVPictureInPictureController) { NSLog("PB finestrella chiusa") }
}

// vista: la schermata dell'app; nulla = via. Torna 1 se su questo telefono si può
@_cdecl("pb_finestrella") public func pbFinestrella(_ vista: UnsafeMutableRawPointer?) -> Int32 {
    guard let vista else { Finestrella.una?.pip.stopPictureInPicture(); Finestrella.una = nil; Finestrella.strato = nil; return 0 }
    guard AVPictureInPictureController.isPictureInPictureSupported() else { return 0 }
    let f = Finestrella(Unmanaged<UIView>.fromOpaque(vista).takeUnretainedValue()); Finestrella.una = f; Finestrella.strato = f.posto.foto.strato; return 1
}
@_cdecl("pb_finestrella_dai") public func pbFinestrellaDai(_ b: UnsafeMutableRawPointer?) {
    guard let b, let s = Finestrella.strato else { return }; let sb = Unmanaged<CMSampleBuffer>.fromOpaque(b).takeUnretainedValue()
    if let a = CMSampleBufferGetSampleAttachmentsArray(sb, createIfNecessary: true), CFArrayGetCount(a) > 0 { let d = unsafeBitCast(CFArrayGetValueAtIndex(a, 0), to: CFMutableDictionary.self); CFDictionarySetValue(d, Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(), Unmanaged.passUnretained(kCFBooleanTrue).toOpaque()) }
    if s.status == .failed { s.flush() }; if s.isReadyForMoreMediaData { s.enqueue(sb) }
}
@_cdecl("pb_finestrella_gira") public func pbFinestrellaGira(_ verso: Int32) { DispatchQueue.main.async { Finestrella.verso = Int(verso); Finestrella.una?.gira() } }
// si torna nell'app: la finestrella non serve più. iOS la chiude solo quando l'app è davvero davanti, quindi si riprova per qualche secondo
@_cdecl("pb_finestrella_chiudi") public func pbFinestrellaChiudi() { DispatchQueue.main.async { chiudi(12) } }
@MainActor private func chiudi(_ volte: Int) {
    guard let f = Finestrella.una, volte > 0 else { return }
    if UIApplication.shared.applicationState == .active, f.pip.isPictureInPictureActive { f.pip.stopPictureInPicture() }
    DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { chiudi(volte - 1) }
}
