import Shared
import SwiftUI
import Valhalla
import ValhallaConfigModels

/// All screens and all logic are in Kotlin, in shared/src. The Swift files have only what Kotlin cannot see: MapLibre, Valhalla, the card on the lock screen, and the Shortcuts app.
/// The delegate exists also when iOS starts the app in the background, where no screen is made.
final class AppDelegate: NSObject, UIApplicationDelegate {
    private(set) static var shared: AppDelegate?
    private(set) lazy var phone = Phone(swift: Parts())

    override init() {
        super.init()
        Self.shared = self
    }

    func application(_ a: UIApplication, didFinishLaunchingWithOptions o: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        _ = phone
        return true
    }

    func application(_ a: UIApplication, handleEventsForBackgroundURLSession id: String, completionHandler: @escaping () -> Void) {
        phone.finished(done: completionHandler)
    }
}

@main
struct RoundGaugeApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate

    var body: some Scene {
        WindowGroup {
            Screens(phone: delegate.phone).ignoresSafeArea().onOpenURL { delegate.phone.ask(text: $0.absoluteString) }
        }
    }
}

private struct Screens: UIViewControllerRepresentable {
    let phone: Phone
    func makeUIViewController(context: Context) -> UIViewController { phone.screens() }
    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}

/// What the Kotlin code asks for
private final class Parts: NSObject, SwiftParts {
    let roads: Roads = ValhallaRoads()
    private let lockScreen = TurnCard()

    func map(hole: @escaping (Hole?) -> Void) -> MapOfPhone { MapView(hole: hole) }

    func paste(take: @escaping (String) -> Void) -> UIView { PasteButton(take) }

    func card(turn: Turn?) {
        lockScreen.show(turn.map { .init(arrow: Int($0.arrow), distance: $0.distance, street: $0.street, exit: $0.exit, time: $0.time, arrival: $0.arrival, panel: $0.panel, ink: $0.ink, soft: $0.soft) }, goal: turn?.goal ?? "")
    }
}

/// Valhalla on the roads of the iPhone. Errors of Swift cannot pass into Kotlin: nil is the answer then
private final class ValhallaRoads: NSObject, Roads {
    private var engines = [String: Valhalla]()

    func route(file: String, question: String) -> String? { tried { try engine(file).route(rawRequest: question) } }
    func trace(file: String, question: String) -> String? { tried { try engine(file).traceAttributes(rawRequest: question) } }

    func close() {
        engines.values.forEach { $0.close() }
        engines = [:]
    }

    private func engine(_ file: String) throws -> Valhalla {
        let e = try engines[file] ?? Valhalla(ValhallaConfig(tileExtractTar: URL(fileURLWithPath: file)), configName: "valhalla-\(engines.count).json")
        engines[file] = e
        return e
    }

    private func tried(_ work: () throws -> String) -> String? {
        do { return try work() } catch { log("Valhalla: \(error.localizedDescription)"); return nil }
    }
}

/// iOS lets this button read the clipboard without a question
private final class PasteButton: UIView {
    private let take: (String) -> Void

    init(_ take: @escaping (String) -> Void) {
        self.take = take
        super.init(frame: .zero)
        pasteConfiguration = UIPasteConfiguration(acceptableTypeIdentifiers: ["public.url", "public.plain-text"])
        let look = UIPasteControl.Configuration()
        look.cornerStyle = .capsule
        let button = UIPasteControl(configuration: look)
        button.target = self
        button.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        addSubview(button)
    }

    required init?(coder: NSCoder) { fatalError("not from a storyboard") }

    override func paste(itemProviders: [NSItemProvider]) {
        for p in itemProviders {
            if p.canLoadObject(ofClass: URL.self) { _ = p.loadObject(ofClass: URL.self) { [weak self] u, _ in self?.give(u?.absoluteString) }; return }
            if p.canLoadObject(ofClass: String.self) { _ = p.loadObject(ofClass: String.self) { [weak self] s, _ in self?.give(s) }; return }
        }
    }

    private func give(_ text: String?) { DispatchQueue.main.async { if let text { self.take(text) } } }
}
