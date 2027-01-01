import SwiftUI

struct TrackpadPanel: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        VStack(spacing: 8) {
            TrackpadSurface(model: model)
                .frame(height: 190)
                .overlay {
                    Text("Drag to move. Tap to click.\nTwo fingers scroll. Hold, then drag.")
                        .font(.footnote)
                        .foregroundStyle(Color.diveDim)
                        .multilineTextAlignment(.center)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
                .background(Color.diveElevated, in: .rect(cornerRadius: 16))
                .overlay(RoundedRectangle(cornerRadius: 16).stroke(Color.diveBorder))
            HStack(spacing: 8) {
                button("Click", [:])
                button("Double-Click", ["double": true])
                button("Right-Click", ["right": true])
            }
        }
        .padding(.horizontal)
        .padding(.vertical, 8)
        .background(Color.diveSidebar)
    }

    private func button(_ title: String, _ extra: JSONBody) -> some View {
        Button { Task { await model.clickAtPointer(extra) } } label: {
            Text(title).font(.subheadline).frame(maxWidth: .infinity, minHeight: 30)
        }
        .buttonStyle(.bordered)
    }
}

/// One finger moves, a tap clicks, two fingers scroll or right-click, and press-and-hold drags.
private struct TrackpadSurface: UIViewRepresentable {
    let model: AppModel

    func makeCoordinator() -> Coordinator { Coordinator(model) }

    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        let coordinator = context.coordinator

        let move = UIPanGestureRecognizer(target: coordinator, action: #selector(Coordinator.move))
        move.maximumNumberOfTouches = 1
        let scroll = UIPanGestureRecognizer(target: coordinator, action: #selector(Coordinator.scroll))
        scroll.minimumNumberOfTouches = 2
        let click = UITapGestureRecognizer(target: coordinator, action: #selector(Coordinator.click))
        let double = UITapGestureRecognizer(target: coordinator, action: #selector(Coordinator.doubleClick))
        double.numberOfTapsRequired = 2
        click.require(toFail: double)
        let right = UITapGestureRecognizer(target: coordinator, action: #selector(Coordinator.rightClick))
        right.numberOfTouchesRequired = 2
        let hold = UILongPressGestureRecognizer(target: coordinator, action: #selector(Coordinator.hold))

        for gesture in [move, scroll, click, double, right, hold] { view.addGestureRecognizer(gesture) }
        view.isAccessibilityElement = true
        view.accessibilityIdentifier = "trackpad"
        view.accessibilityLabel = "Trackpad"
        view.accessibilityHint = "Drag to move the computer's pointer."
        view.accessibilityTraits = .allowsDirectInteraction
        return view
    }

    func updateUIView(_ view: UIView, context: Context) {}

    @MainActor
    final class Coordinator: NSObject {
        private let model: AppModel
        private var held = CGPoint.zero
        private var dragStart: Task<CGPoint?, Never>?

        init(_ model: AppModel) { self.model = model }

        /// Slow strokes stay precise and quick ones cross the screen.
        private func gain(_ velocity: CGPoint) -> CGFloat {
            min(1 + hypot(velocity.x, velocity.y) / 450, 4)
        }

        @objc func move(_ gesture: UIPanGestureRecognizer) {
            let delta = gesture.translation(in: gesture.view)
            gesture.setTranslation(.zero, in: gesture.view)
            let gain = gain(gesture.velocity(in: gesture.view))
            model.movePointer(by: CGSize(width: delta.x * gain, height: delta.y * gain))
        }

        @objc func scroll(_ gesture: UIPanGestureRecognizer) {
            let delta = gesture.translation(in: gesture.view)
            gesture.setTranslation(.zero, in: gesture.view)
            model.scrollPointer(by: delta.y)
        }

        @objc func click() { Task { await model.clickAtPointer() } }
        @objc func doubleClick() { Task { await model.clickAtPointer(["double": true]) } }
        @objc func rightClick() { Task { await model.clickAtPointer(["right": true]) } }

        @objc func hold(_ gesture: UILongPressGestureRecognizer) {
            let spot = gesture.location(in: gesture.view)
            switch gesture.state {
            case .began:
                UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                held = spot
                dragStart = Task { await model.settledPointer() }
            case .changed:
                let delta = CGSize(width: (spot.x - held.x) * 2, height: (spot.y - held.y) * 2)
                held = spot
                model.movePointer(by: delta)
            case .ended:
                guard let dragStart else { return }
                Task {
                    if let start = await dragStart.value { await model.drag(from: start) }
                }
                self.dragStart = nil
            default:
                dragStart = nil
            }
        }
    }
}
