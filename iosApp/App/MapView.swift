import Combine
import MapLibre
import Shared

/// The map on the screen. MapControl in Kotlin says what it shows; here are the clock of its pictures and the fingers
final class MapView: NSObject, MapOfPhone, MLNMapViewDelegate, UIGestureRecognizerDelegate {
    var view: UIView { page }
    private let page: Page, map: MLNMapView
    private var events: MapSurfaceEvents?
    private var style: MLNStyle?
    private var json = "{\"version\":8,\"sources\":{},\"layers\":[]}"
    private(set) var pictures: Int64 = 0

    init(hole: @escaping (Hole?) -> Void) {
        MapGate.install() // before all else of MapLibre
        map = MLNMapView(frame: CGRect(x: 0, y: 0, width: 400, height: 800), styleJSON: json)
        page = Page(map, hole)
        super.init()
        map.delegate = self
        map.automaticallyAdjustsContentInset = false
        map.logoView.isHidden = true
        map.compassView.isHidden = true
        map.attributionButton.isHidden = true // the page "About the map" names the sources
        map.isPitchEnabled = false
        map.maximumZoomLevel = 19
        page.resized = { [weak self] in self?.events?.resized() }
        listen()
        let center = NotificationCenter.default
        center.addObserver(self, selector: #selector(pause), name: UIApplication.didEnterBackgroundNotification, object: nil)
        center.addObserver(self, selector: #selector(run), name: UIApplication.willEnterForegroundNotification, object: nil)
    }

    func open(events: MapSurfaceEvents) {
        self.events = events
        run()
    }

    // What it draws

    func style(json: String) {
        style = nil
        self.json = json
        map.styleJSON = json
    }

    func mapView(_ m: MLNMapView, didFinishLoading s: MLNStyle) {
        guard s.source(withIdentifier: "car") != nil else { return } // the empty one from the start
        style = s
        events?.styled()
    }

    func mapViewDidFailLoadingMap(_ m: MLNMapView, withError error: Error) { log("Map: \(error.localizedDescription)") }

    func mapViewDidFinishRenderingFrame(_ m: MLNMapView, fullyRendered: Bool) { pictures += 1 }

    func picture(name: String, picture: Picture) {
        if let image = Main_iosKt.image(p: picture) { style?.setImage(image, forName: name) }
    }

    func put(source: String, json: String) {
        (style?.source(withIdentifier: source) as? MLNShapeSource)?.shape = try? MLNShape(data: Data(json.utf8), encoding: String.Encoding.utf8.rawValue)
    }

    func show(ending: String, yes: Bool) {
        for l in style?.layers ?? [] where l.identifier.hasSuffix(ending) { l.isVisible = yes }
    }

    func hits(x: Double, y: Double, reach: Double, layers: [String]) -> [MapSurfaceHit] {
        map.visibleFeatures(in: CGRect(x: x - reach, y: y - reach, width: 2 * reach, height: 2 * reach), styleLayerIdentifiers: Set(layers)).map { f in
            MapSurfaceHit(name: f.attribute(forKey: "name") as? String, kind: f.attribute(forKey: "subclass") as? String,
                          lat: f.coordinate.latitude, lon: f.coordinate.longitude, route: (f.attribute(forKey: "route") as? NSNumber)?.int32Value ?? -1)
        }
    }

    func screen(lat: Double, lon: Double) -> MapSurfaceDot {
        let p = map.convert(CLLocationCoordinate2D(latitude: lat, longitude: lon), toPointTo: map)
        return MapSurfaceDot(x: p.x, y: p.y)
    }

    func place(x: Double, y: Double) -> MapSurfaceSpot {
        let c = map.convert(CGPoint(x: x, y: y), toCoordinateFrom: map)
        return MapSurfaceSpot(lat: c.latitude, lon: c.longitude)
    }

    // The camera

    var width: Double { page.bounds.width }
    var height: Double { page.bounds.height }
    var zoom: Double { map.zoomLevel }
    var bearing: Double { map.direction }
    var middle: MapSurfaceSpot { MapSurfaceSpot(lat: map.centerCoordinate.latitude, lon: map.centerCoordinate.longitude) }
    var area: Squares { let b = map.visibleCoordinateBounds; return Squares(south: b.sw.latitude, west: b.sw.longitude, north: b.ne.latitude, east: b.ne.longitude) }

    func room(left: Double, top: Double, right: Double) {
        let inset = UIEdgeInsets(top: top, left: left, bottom: 0, right: right)
        if map.contentInset != inset { map.setContentInset(inset, animated: false, completionHandler: nil) }
    }

    func jump(lat: Double, lon: Double, zoom: Double, bearing: Double) { move(lat, lon, zoom, bearing, animated: false) }
    func fly(lat: Double, lon: Double, zoom: Double, bearing: Double) { move(lat, lon, zoom, bearing, animated: true) }

    private func move(_ lat: Double, _ lon: Double, _ zoom: Double, _ bearing: Double, animated: Bool) {
        map.setCenter(CLLocationCoordinate2D(latitude: lat, longitude: lon), zoomLevel: zoom, direction: bearing, animated: animated)
    }

    func fit(area: Squares, left: Double, top: Double, right: Double, bottom: Double) {
        map.setDirection(0, animated: false)
        // MapLibre adds these to the room that the panels leave
        let has = map.contentInset, edge = UIEdgeInsets(top: max(0, top - has.top), left: max(0, left - has.left), bottom: max(0, bottom - has.bottom), right: max(0, right - has.right))
        map.setVisibleCoordinateBounds(MLNCoordinateBounds(sw: CLLocationCoordinate2D(latitude: area.south, longitude: area.west), ne: CLLocationCoordinate2D(latitude: area.north, longitude: area.east)),
                                       edgePadding: edge, animated: true, completionHandler: nil)
    }

    // The fingers

    private var pans = [UIPanGestureRecognizer]()
    private var pinching = false

    private func listen() {
        for g in map.gestureRecognizers ?? [] {
            if let g = g as? UIPanGestureRecognizer, g.minimumNumberOfTouches == 1 { g.addTarget(self, action: #selector(dragged)); pans.append(g) }
        }
        // While the map follows the car, these zoom around the car. Those of the map zoom around the fingers
        let pinch = UIPinchGestureRecognizer(target: self, action: #selector(pinched)), closer = UITapGestureRecognizer(target: self, action: #selector(tappedTwice))
        let farther = UITapGestureRecognizer(target: self, action: #selector(tappedTwice)), tap = UITapGestureRecognizer(target: self, action: #selector(tapped))
        closer.numberOfTapsRequired = 2
        farther.numberOfTouchesRequired = 2
        for g in [pinch, closer, farther] { g.delegate = self; map.addGestureRecognizer(g) }
        tap.require(toFail: closer)
        farther.require(toFail: pinch) // a short pinch is no tap
        map.addGestureRecognizer(tap)
        map.addGestureRecognizer(UILongPressGestureRecognizer(target: self, action: #selector(held)))
    }

    func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }

    /// The map's own pinch and turn are off while the map follows the car: they would move it away from the car
    func fingers(all: Bool) {
        guard map.isZoomEnabled != all else { return }
        map.isZoomEnabled = all
        map.isRotateEnabled = all
        pans.forEach { $0.maximumNumberOfTouches = all ? .max : 1 }
    }

    @objc private func dragged(_ g: UIPanGestureRecognizer) { if g.state == .began { events?.dragged() } }

    @objc private func pinched(_ g: UIPinchGestureRecognizer) {
        switch g.state {
        case .began, .changed: pinching = true; events?.pinch(scale: g.scale)
        default: pinching = false; events?.pinched()
        }
    }

    @objc private func tappedTwice(_ g: UITapGestureRecognizer) { if g.state == .ended { events?.tappedTwice(fingers: Int32(g.numberOfTouchesRequired)) } }
    @objc private func tapped(_ g: UITapGestureRecognizer) { if g.state == .ended { let p = g.location(in: map); events?.tapped(x: p.x, y: p.y) } }
    @objc private func held(_ g: UILongPressGestureRecognizer) { if g.state == .began { let p = g.location(in: map); events?.held(x: p.x, y: p.y) } }

    // The clock

    private var link: CADisplayLink?, calm = false

    @objc private func run() {
        guard link == nil else { return }
        let l = CADisplayLink(target: Weak(self), selector: #selector(Weak.frame))
        l.add(to: .main, forMode: .common)
        link = l
        setRate()
    }

    @objc private func pause() {
        link?.invalidate()
        link = nil
    }

    /// A display link holds its target
    private final class Weak: NSObject {
        weak var map: MapView?
        init(_ m: MapView) { map = m }
        @objc func frame(_ l: CADisplayLink) { if let map { map.frame() } else { l.invalidate() } }
    }

    private func frame() {
        if !pinching, pans.contains(where: { $0.state == .changed && $0.numberOfTouches == 1 }) { events?.dragged() } // a finger that dragged() did not hear of
        events?.frame()
    }

    func still(yes: Bool) { calm = yes; setRate() }

    private func setRate() {
        let rate: Float = calm ? 10 : ProcessInfo.processInfo.isLowPowerModeEnabled ? 30 : 60
        if link?.preferredFrameRateRange.preferred != rate { link?.preferredFrameRateRange = CAFrameRateRange(minimum: min(rate, 30), maximum: rate, preferred: rate) }
    }
}

/// Holds the map, and tells where the camera of the iPhone is
private final class Page: UIView {
    var resized: () -> Void = {}
    private let hole: (Hole?) -> Void
    private var turns: AnyCancellable?

    init(_ map: UIView, _ hole: @escaping (Hole?) -> Void) {
        self.hole = hole
        super.init(frame: map.frame)
        map.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        addSubview(map)
    }

    required init?(coder: NSCoder) { fatalError("not from a storyboard") }

    override func layoutSubviews() {
        super.layoutSubviews()
        resized()
        tell()
    }

    override func safeAreaInsetsDidChange() { super.safeAreaInsetsDidChange(); tell() }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        // From one side to the other the size stays, and no layout follows
        turns = window?.windowScene?.publisher(for: \.effectiveGeometry, options: [.initial, .new]).map(\.interfaceOrientation).removeDuplicates()
            .receive(on: DispatchQueue.main).sink { [weak self] _ in self?.tell() }
    }

    /// iOS does not say where the camera is, only how wide the edge beside it is
    private func tell() {
        guard let window, let side = window.windowScene?.effectiveGeometry.interfaceOrientation, side.isLandscape else { return hole(nil) }
        let inset = max(window.safeAreaInsets.left, window.safeAreaInsets.right), size = window.bounds.size
        guard inset > 20 else { return hole(nil) } // an iPhone with a home button
        let half: CGFloat = inset > 55 ? 70 : 112, wide = inset - 4, right = side == .landscapeLeft
        hole(Hole(left: right ? size.width - wide : 0, top: size.height / 2 - half, right: right ? size.width : wide, bottom: size.height / 2 + half))
    }
}
