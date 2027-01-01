import XCTest

/// Uses the app as a driver does, in the simulator, which drives on Market Street in San Francisco meanwhile.
/// The shared tests in Kotlin check what the screens say; here it is the map, the fingers, the camera, and what iOS does around the app
final class UITests: XCTestCase {
    private let app = XCUIApplication()

    override func setUp() {
        continueAfterFailure = false
        app.terminate() // that of the tests before
        XCUIDevice.shared.orientation = .portrait // also after a failure on its side
    }

    /// internet: what the settings allow
    private func start(_ internet: String) {
        mark(internet == "always" ? "on" : "off")
        app.launchArguments = ["-theme", "Vice", "-internet", internet]
        app.launch()
        see("My location")
        wait(8)
    }

    private func wait(_ seconds: Double) { Thread.sleep(forTimeInterval: seconds) }

    private func picture(_ name: String) {
        guard let folder = ProcessInfo.processInfo.environment["PICTURES"] else { return }
        try? XCUIScreen.main.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: folder).appendingPathComponent(name + ".png"))
    }

    /// The build watches the connections of the app meanwhile. "off": it must have none
    private func mark(_ what: String) {
        guard let folder = ProcessInfo.processInfo.environment["PICTURES"] else { return }
        try? Data(what.utf8).write(to: URL(fileURLWithPath: folder).appendingPathComponent("net-phase"))
    }

    private func at(_ x: Double, _ y: Double) -> XCUICoordinate { app.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y)) }

    /// By its words, or else by their beginning: a line can have its value behind its name
    private func find(_ name: String) -> XCUIElement {
        let all = app.descendants(matching: .any), same = all.matching(NSPredicate(format: "label == %@", name)).firstMatch
        return same.exists ? same : all.matching(NSPredicate(format: "label BEGINSWITH %@", name)).firstMatch
    }
    private func there(_ name: String) -> Bool { find(name).exists }

    private func see(_ name: String, _ seconds: Double = 30) {
        guard !find(name).waitForExistence(timeout: seconds) else { return }
        picture("missing \(name)")
        XCTFail("\(name) is not on the screen:\n\(app.debugDescription)")
    }

    private func tap(_ name: String) {
        see(name)
        find(name).tap()
    }

    /// A page of the menu
    private func open(_ page: String) {
        tap("Menu")
        see("Theme")
        for _ in 0..<5 where !(there(page) && find(page).isHittable) { at(0.5, 0.75).press(forDuration: 0.02, thenDragTo: at(0.5, 0.4)); wait(0.5) }
        tap(page)
        wait(1)
    }

    private func drag() { at(0.3, 0.6).press(forDuration: 0.02, thenDragTo: at(0.6, 0.45)); wait(1) }

    func testMap() {
        start("always")
        picture("map")
        XCTAssertFalse(there("Center"), "the map follows the car")
        drag()
        see("Center", 3)
        wait(4)
        XCTAssertTrue(there("Center"), "a free map stays free")
        picture("moved")
        app.pinch(withScale: 0.25, velocity: -1)
        wait(2)
        picture("free-far")
        tap("Center")
        wait(3)
        XCTAssertFalse(there("Center"))
        app.pinch(withScale: 0.2, velocity: -2)
        wait(2)
        XCTAssertFalse(there("Center"), "two fingers change the zoom only")
        picture("far")
        app.pinch(withScale: 4, velocity: 2)
        tap("Closer")
        tap("Farther")
        wait(2)
        picture("near")
        tap("Menu")
        tap("Your car")
        tap("Menu")
        wait(1)
        picture("mustang")
        drag()
        picture("mustang-free")
        tap("Center")
        tap("Menu")
        tap("Your car")
        tap("Menu")
        at(0.5, 0.45).press(forDuration: 1.2)
        see("Dropped pin", 5)
        picture("pin")
    }

    /// Both ways, with the camera on both sides
    func testOnItsSide() {
        start("always")
        see("GPS", 10)
        for (way, name) in [(UIDeviceOrientation.landscapeLeft, "camera-left"), (.landscapeRight, "camera-right")] {
            XCUIDevice.shared.orientation = way
            wait(4)
            picture(name)
            let screen = app.windows.firstMatch.frame
            XCTAssertGreaterThan(screen.width, screen.height)
            for b in ["Menu", "Closer", "Farther", "My location"] { XCTAssertTrue(find(b).isHittable && screen.contains(find(b).frame), "\(name): \(b) at \(find(b).frame) in \(screen)") }
            XCTAssertLessThan(screen.maxX - find("My location").frame.maxX, 70, name)
            tap("Menu")
            wait(1)
            picture(name + "-menu")
            tap("Menu")
        }
    }

    /// The name keeps it the first: later the iPhone has maps
    func testAskFirst() {
        start("ask")
        see("Load the map from the internet", 10)
        picture("offline")
        drag()
        tap("Center")
        tap("Where to?")
        app.typeText("ferry building")
        see("Search the internet", 10)
        wait(3)
        picture("offline-search")
        tap("Close the search")
        at(0.5, 0.45).press(forDuration: 1.2)
        tap("Directions")
        see("Ask it for this trip", 15)
        picture("offline-route")
        tap("No")
        wait(1)
        mark("on") // now the driver allows the map
        if there("Close") { tap("Close") }
        tap("Load the map from the internet")
        wait(8)
        picture("map-allowed")
        open("Internet and privacy")
        see("Map squares on the screen", 5)
        picture("sent")
        app.terminate()
        start("never")
        wait(4)
        XCTAssertFalse(there("Load the map from the internet"), "with the internet off there is not even a question")
        picture("never")
    }

    func testTrip() {
        start("always")
        tap("Where to?")
        app.typeText("ferry building")
        tap("Search the internet")
        let result = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Ferry Building'")).firstMatch
        for _ in 0..<3 where !result.waitForExistence(timeout: 15) { tap("Search the internet") } // the server is not ours, and sometimes busy
        picture("search")
        result.tap()
        see("Directions", 10)
        wait(2)
        picture("place")
        tap("Directions")
        see("Start", 60)
        wait(3)
        picture("routes")
        tap("Start")
        see("End", 10)
        wait(8)
        picture("drive")
        XCUIDevice.shared.orientation = .landscapeRight
        wait(4)
        picture("drive-wide")
        XCUIDevice.shared.orientation = .portrait
        wait(2)
        // The card with the next turn
        XCUIDevice.shared.press(.home)
        wait(4)
        picture("card-island")
        let lock = NSSelectorFromString("pressLockButton")
        if XCUIDevice.shared.responds(to: lock) {
            XCUIDevice.shared.perform(lock)
            wait(2)
            XCUIDevice.shared.press(.home) // wakes the screen
            wait(3)
            picture("card-lock")
            XCUIDevice.shared.press(.home)
            wait(2)
        }
        app.activate()
        tap("End")
        see("Where to?", 10)
    }

    func testPages() {
        start("always")
        for (page, word) in [("Theme", "Nord"), ("Offline maps", "Download a state"), ("GPS", "Latitude"), ("Drives", "Record my drives"), ("About the map", "MapLibre"), ("About the app", "Source code on GitHub")] {
            open(page)
            see(word, 10)
            picture("page-" + page.replacingOccurrences(of: " ", with: "-"))
            tap("Back")
            tap("Menu")
            wait(1)
        }
    }

    /// The car of the simulator has driven during the tests before
    func testReplay() {
        start("always")
        wait(20)
        open("Drives")
        let drive = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS 'top '")).firstMatch
        XCTAssertTrue(drive.waitForExistence(timeout: 20))
        drive.tap()
        wait(1)
        picture("drives")
        tap("Replay")
        wait(6)
        picture("replay")
        tap("Pause")
        see("Play", 5)
    }

    /// A small state, in the background of iOS, and then its map and search without the internet
    func testWholeState() {
        start("always")
        open("Offline maps")
        for _ in 0..<4 where !(there("Download a state") && find("Download a state").isHittable) { app.swipeUp() }
        tap("Download a state")
        tap("Find a state")
        app.typeText("virgin")
        wait(1)
        picture("states")
        tap("Virgin Islands")
        wait(3)
        picture("download")
        see("Virgin Islands is on the", 240)
        picture("downloaded")
    }
}
