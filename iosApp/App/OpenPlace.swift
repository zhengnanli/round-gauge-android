import AppIntents

/// For the Shortcuts app: a shortcut with it in the share sheet takes places from other apps
struct OpenPlace: AppIntent {
    static let title: LocalizedStringResource = "Show a place"
    static let description = IntentDescription("Shows an address, coordinates, or a link of Google Maps or Apple Maps on the map of Round Gauge.")
    static let openAppWhenRun = true
    @Parameter(title: "Link or address") var text: String

    @MainActor func perform() async throws -> some IntentResult {
        AppDelegate.shared?.phone.ask(text: text)
        return .result()
    }
}
