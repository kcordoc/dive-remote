import SwiftUI

@main
struct DiveRemoteApp: App {
    @State private var model: AppModel
    @State private var voice: Voice

    init() {
        let model = AppModel()
        _model = State(initialValue: model)
        _voice = State(initialValue: Voice(model))
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(model)
                .environment(voice)
                .onOpenURL { model.open($0) }
        }
    }
}
