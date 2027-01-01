import SwiftUI

enum ClickKind: String, CaseIterable, Identifiable {
    case click = "Click"
    case double = "Double-Click"
    case right = "Right-Click"

    var id: Self { self }
    var args: JSONBody {
        switch self {
        case .click: [:]
        case .double: ["double": true]
        case .right: ["right": true]
        }
    }
    var symbol: String {
        switch self {
        case .click: "cursorarrow.click"
        case .double: "cursorarrow.click.2"
        case .right: "contextualmenu.and.cursorarrow"
        }
    }
}

struct ScreenView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var scenePhase
    @State private var full: ScreenPicture?
    @State private var detail: ScreenPicture?
    @State private var visible: CGRect?
    @State private var problem: String?
    @State private var loading = false
    @State private var typing = false
    @State private var kind = ClickKind.click
    @State private var live = false
    @State private var trackpad = false

    var body: some View {
        NavigationStack {
            Group {
                if let full {
                    ZoomableScreen(full: full, detail: detail, pointer: model.pointer, tapped: tapped, moved: moved)
                        .ignoresSafeArea(edges: .horizontal)
                } else if let problem {
                    ContentUnavailableView {
                        Label("No picture", systemImage: "display.trianglebadge.exclamationmark")
                    } description: { Text(problem) } actions: {
                        Button { Task { await reload() } } label: { Text("Try Again").foregroundStyle(Color.diveOnAccent) }
                            .buttonStyle(.borderedProminent)
                    }
                } else {
                    ProgressView()
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Color.diveVoid)
            .safeAreaInset(edge: .top) { OfflineBanner() }
            .safeAreaInset(edge: .bottom) { if trackpad { TrackpadPanel() } }
            .navigationTitle("Screen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { toolbar }
            .background { LiveKeyboard(on: $typing, model: model).frame(width: 0, height: 0) }
        }
        .task(id: model.changes) { await reload() }
        .task(id: live && scenePhase == .active) {
            if live, scenePhase == .active { await watch() }
        }
        .onChange(of: trackpad) { if trackpad { live = true } }
        .onChange(of: typing) { if typing { live = true } }
        .onDisappear { typing = false }
    }

    @ToolbarContentBuilder private var toolbar: some ToolbarContent {
        ToolbarItemGroup(placement: .topBarLeading) {
            Button(live ? "Stop Live View" : "Live View", systemImage: live ? "dot.radiowaves.left.and.right" : "play.circle") {
                live.toggle()
            }
            .tint(live ? Color.diveBlue : nil)
            Button(trackpad ? "Hide Trackpad" : "Trackpad", systemImage: "rectangle.and.hand.point.up.left") {
                withAnimation { trackpad.toggle() }
            }
            .tint(trackpad ? Color.diveBlue : nil)
        }
        ToolbarItemGroup(placement: .topBarTrailing) {
            Menu("Tap Does", systemImage: kind.symbol) {
                Picker("Tap Does", selection: $kind) {
                    ForEach(ClickKind.allCases) { Label($0.rawValue, systemImage: $0.symbol).tag($0) }
                }
            }
            Button(typing ? "Hide Keyboard" : "Type", systemImage: typing ? "keyboard.chevron.compact.down" : "keyboard") {
                typing.toggle()
            }
            .tint(typing ? Color.diveBlue : nil)
            KeysMenu()
            if !live {
                Button("Refresh", systemImage: "arrow.clockwise") { Task { await reload() } }.disabled(loading)
            }
        }
    }

    private func tapped(_ point: CGPoint) {
        let args = kind.args
        kind = .click
        Task { await model.click(at: point, args) }
    }

    private func moved(_ area: CGRect) {
        visible = area
        Task { await sharpen(area) }
    }

    /// The part worth fetching sharp, if zoomed in far enough for it to matter.
    private var zoomed: CGRect? {
        guard let full, let visible, visible.width < full.rect.width * 0.7 else { return nil }
        return visible
    }

    /// Asks for the next picture as soon as the last one lands, so a slow link just means fewer frames.
    private func watch() async {
        var last: (area: CGRect?, id: String?) = (nil, nil)
        while !Task.isCancelled {
            let area = zoomed
            do {
                let frame = try await model.screen(area, since: area == last.area ? last.id : nil)
                last = (area, frame.id)
                problem = nil
                if let picture = frame.shot.flatMap(ScreenPicture.init) {
                    if area == nil { (full, detail) = (picture, nil) } else { detail = picture }
                }
                try? await Task.sleep(for: .milliseconds(frame.shot == nil ? 400 : 60))
            } catch {
                last = (nil, nil)
                if let error = error as? MacError {
                    full = nil
                    problem = error.message
                }
                try? await Task.sleep(for: .seconds(2))
            }
        }
    }

    private func reload() async {
        loading = true
        defer { loading = false }
        do {
            guard let picture = try await model.screen().shot.flatMap(ScreenPicture.init) else { return }
            full = picture
            detail = nil
            problem = nil
            if let visible { await sharpen(visible) }
        } catch is CancellationError {
        } catch {
            guard (error as? URLError)?.code != .cancelled else { return }
            full = nil
            problem = error.localizedDescription
        }
    }

    /// Fetches just the part on show, so small text gets sharp when zoomed in.
    private func sharpen(_ area: CGRect) async {
        guard zoomed != nil else {
            detail = nil
            return
        }
        try? await Task.sleep(for: .milliseconds(250))
        guard visible == area, let shot = try? await model.screen(area).shot, visible == area else { return }
        detail = ScreenPicture(shot)
    }
}

struct ScreenPicture: Equatable {
    let image: UIImage
    let rect: CGRect

    init?(_ shot: ScreenShot) {
        guard let image = UIImage(data: shot.jpeg) else { return nil }
        self.image = image
        rect = shot.rect
    }
}

/// A pinch-to-zoom picture of the Mac. One point of content equals one point on the Mac's screen.
private struct ZoomableScreen: UIViewRepresentable {
    let full: ScreenPicture
    let detail: ScreenPicture?
    let pointer: CGPoint?
    let tapped: (CGPoint) -> Void
    let moved: (CGRect) -> Void

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> ScreenScrollView {
        let view = ScreenScrollView()
        view.delegate = context.coordinator
        view.addGestureRecognizer(UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.tap)))
        context.coordinator.view = view
        return view
    }

    func updateUIView(_ view: ScreenScrollView, context: Context) {
        context.coordinator.parent = self
        view.show(full: full, detail: detail)
        view.point(at: pointer.map { CGPoint(x: $0.x - full.rect.minX, y: $0.y - full.rect.minY) })
    }

    @MainActor
    final class Coordinator: NSObject, UIScrollViewDelegate {
        var parent: ZoomableScreen?
        weak var view: ScreenScrollView?

        @objc func tap(_ gesture: UITapGestureRecognizer) {
            guard let view, let parent else { return }
            let spot = gesture.location(in: view.content)
            guard view.content.bounds.contains(spot) else { return }
            view.mark(spot)
            parent.tapped(CGPoint(x: spot.x + parent.full.rect.minX, y: spot.y + parent.full.rect.minY))
        }

        func viewForZooming(in scrollView: UIScrollView) -> UIView? { view?.content }
        func scrollViewDidZoom(_ scrollView: UIScrollView) {
            view?.centre()
            view?.sizePointer()
        }
        func scrollViewDidEndZooming(_ scrollView: UIScrollView, with _: UIView?, atScale _: CGFloat) { report() }
        func scrollViewDidEndDecelerating(_ scrollView: UIScrollView) { report() }
        func scrollViewDidEndDragging(_ scrollView: UIScrollView, willDecelerate: Bool) { if !willDecelerate { report() } }

        private func report() {
            guard let view, let parent else { return }
            let area = view.convert(view.bounds, to: view.content).intersection(view.content.bounds)
            guard !area.isEmpty else { return }
            parent.moved(area.offsetBy(dx: parent.full.rect.minX, dy: parent.full.rect.minY).integral)
        }
    }
}

private final class ScreenScrollView: UIScrollView {
    let content = UIView()
    private let fullView = UIImageView()
    private let detailView = UIImageView()
    private let pointerView = UIImageView(image: UIImage(systemName: "cursorarrow"))
    private var laidOutFor = CGSize.zero
    private var previousWidth = CGFloat.zero

    init() {
        super.init(frame: .zero)
        content.addSubview(fullView)
        content.addSubview(detailView)
        pointerView.tintColor = .white
        pointerView.contentMode = .scaleAspectFit
        pointerView.layer.shadowColor = UIColor.black.cgColor
        pointerView.layer.shadowOpacity = 1
        pointerView.layer.shadowRadius = 1.5
        pointerView.layer.shadowOffset = .zero
        pointerView.isHidden = true
        content.addSubview(pointerView)
        addSubview(content)
        showsHorizontalScrollIndicator = false
        showsVerticalScrollIndicator = false
        contentInsetAdjustmentBehavior = .never
        isAccessibilityElement = true
        accessibilityIdentifier = "screen"
        accessibilityLabel = "The Mac's screen"
    }

    @available(*, unavailable) required init?(coder: NSCoder) { fatalError() }

    func show(full: ScreenPicture, detail: ScreenPicture?) {
        fullView.image = full.image
        if content.bounds.size != full.rect.size {
            zoomScale = 1
            content.frame = CGRect(origin: .zero, size: full.rect.size)
            fullView.frame = content.bounds
            contentSize = full.rect.size
            laidOutFor = .zero
            setNeedsLayout()
        }
        detailView.image = detail?.image
        if let detail {
            detailView.frame = detail.rect.offsetBy(dx: -full.rect.minX, dy: -full.rect.minY)
        }
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        let size = content.bounds.size
        guard bounds.size != laidOutFor, size.width > 0, bounds.width > 0 else { return }
        laidOutFor = bounds.size
        let fit = min(bounds.width / size.width, bounds.height / size.height)
        // Only the height changes when the keyboard comes and goes, so keep the zoom and the spot.
        let sameWidth = laidOutFor.width == previousWidth
        previousWidth = bounds.width
        minimumZoomScale = min(fit, sameWidth ? zoomScale : fit)
        if sameWidth {
            centre()
            return
        }
        maximumZoomScale = 3
        // Fill the height to begin with: on a tall phone that makes everything over twice as big.
        zoomScale = min(max(fit, bounds.height / size.height), 1)
        contentOffset.x = max(0, (contentSize.width - bounds.width) / 2)
        centre()
        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            delegate?.scrollViewDidEndDecelerating?(self)
        }
    }

    func centre() {
        contentInset = UIEdgeInsets(
            top: max(0, (bounds.height - contentSize.height) / 2), left: max(0, (bounds.width - contentSize.width) / 2), bottom: 0, right: 0)
    }

    /// The arrow's tip sits on the Mac's pointer.
    func point(at spot: CGPoint?) {
        guard let spot, content.bounds.contains(spot) else {
            pointerView.isHidden = true
            return
        }
        pointerView.isHidden = false
        pointerView.frame.origin = spot
        sizePointer()
    }

    /// Stays the same size on the phone at any zoom.
    func sizePointer() {
        let size = 22 / max(zoomScale, 0.01)
        pointerView.frame.size = CGSize(width: size, height: size)
    }

    /// Shows where the tap landed until the new picture arrives.
    func mark(_ spot: CGPoint) {
        let size = 36 / zoomScale
        let ring = UIView(frame: CGRect(x: spot.x - size / 2, y: spot.y - size / 2, width: size, height: size))
        ring.layer.cornerRadius = size / 2
        ring.layer.borderWidth = 3 / zoomScale
        ring.layer.borderColor = tintColor.cgColor
        content.addSubview(ring)
        UIView.animate(withDuration: 0.5, delay: 0.5) { ring.alpha = 0 } completion: { _ in ring.removeFromSuperview() }
    }
}
