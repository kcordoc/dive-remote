import SwiftUI

struct AskView: View {
    @Environment(AppModel.self) private var model
    @Environment(Voice.self) private var voice
    @AppStorage("brain") private var brain = "main"
    @State private var text = ""
    @State private var sending = false
    @State private var path = NavigationPath()
    @FocusState private var typing: Bool

    private var isEmpty: Bool { text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    private var earlier: [FinishedTask] { model.finished.filter { $0.id != model.currentRun }.reversed() }
    private var isBlank: Bool { model.goal == nil && model.finished.isEmpty }

    var body: some View {
        NavigationStack(path: $path) {
            ScrollViewReader { scroller in
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        ForEach(earlier) { task in
                            Bubble(text: task.goal)
                            Outcome(success: task.success, summary: task.summary)
                        }
                        if let goal = model.goal {
                            Bubble(text: goal)
                            progress
                        }
                        ForEach(model.queue) { task in
                            Queued(task: task) { Task { await model.unqueue(task) } }
                        }
                        if isBlank { suggestions }
                        Color.clear.frame(height: 1).id("end")
                    }
                    .padding()
                }
                .onChange(of: [model.steps.count, model.queue.count, model.finished.count]) {
                    withAnimation { scroller.scrollTo("end", anchor: .bottom) }
                }
            }
            .background(Color.diveVoid)
            .overlay {
                if isBlank, model.recent.isEmpty {
                    ContentUnavailableView(
                        "Ask your computer", systemImage: "text.bubble",
                        description: Text("Type or say a task. The computer does the clicking."))
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .contentShape(.rect)
            .onTapGesture { typing = false }
            .safeAreaInset(edge: .top) { OfflineBanner() }
            .safeAreaInset(edge: .bottom) { composer }
            .navigationTitle("Ask")
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button(voice.on ? "End Hands-Free" : "Hands-Free", systemImage: voice.on ? "waveform.circle.fill" : "waveform") {
                        typing = false
                        Task { await voice.toggle() }
                    }
                    .tint(voice.on ? Color.diveBlue : nil)
                }
                ToolbarItem(placement: .topBarTrailing) {
                    if model.models.count > 1 {
                        Picker("Model", selection: Binding(get: { model.choice(brain) }, set: { brain = $0 })) {
                            ForEach(model.models) { Text($0.name).tag($0.id) }
                        }
                    }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    NavigationLink(value: Page.history) { Label("History", systemImage: "clock.arrow.circlepath") }
                }
            }
            .navigationDestination(for: Page.self) { _ in HistoryView() }
            .navigationDestination(for: PastTask.self) { task in
                PastTaskView(task: task) {
                    path = NavigationPath()
                    Task { await model.start(task.goal, brain: brain) }
                }
            }
        }
    }

    private enum Page { case history }

    @ViewBuilder private var progress: some View {
        ForEach(model.steps) { step in
            Label {
                Text(step.label).font(.subheadline).foregroundStyle(Color.diveMuted)
            } icon: {
                Image(systemName: step.kind == "error" ? "xmark" : "checkmark")
                    .font(.caption.bold())
                    .foregroundStyle(step.kind == "error" ? Color.diveWarning : Color.diveSuccess)
            }
        }
        if let result = model.result {
            Outcome(success: result.success, summary: result.summary)
                .accessibilityIdentifier("result")
        }
        if model.running {
            HStack(spacing: 10) {
                ProgressView()
                Text(model.steps.isEmpty ? "Thinking…" : "Working…").foregroundStyle(Color.diveDim)
            }
        }
    }

    @ViewBuilder private var suggestions: some View {
        if !model.recent.isEmpty {
            Text("Recent").font(.footnote).foregroundStyle(Color.diveDim)
            ForEach(model.recent, id: \.self) { task in
                Button { text = task } label: {
                    Text(task)
                        .lineLimit(2)
                        .multilineTextAlignment(.leading)
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .padding(.horizontal, 12)
                        .background(Color.diveSurface, in: .rect(cornerRadius: 12))
                }
                .foregroundStyle(.primary)
            }
        }
    }

    private var composer: some View {
        VStack(spacing: 8) {
            if voice.on {
                Label(voice.heard.isEmpty ? voice.phase : voice.heard, systemImage: "waveform")
                    .font(.subheadline)
                    .foregroundStyle(Color.diveMuted)
                    .lineLimit(3)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            HStack(alignment: .bottom, spacing: 10) {
                TextField(model.running ? "Queue the next task" : "What should the computer do?", text: $text, axis: .vertical)
                    .lineLimit(1...5)
                    .focused($typing)
                    .padding(12)
                    .background(Color.diveElevated, in: .rect(cornerRadius: 22))
                    .overlay(RoundedRectangle(cornerRadius: 22).stroke(Color.diveBorder))
                    .accessibilityIdentifier("task")
                if model.running {
                    Button(role: .destructive) { Task { await model.stop() } } label: {
                        Image(systemName: "stop.fill").frame(minWidth: 30, minHeight: 30)
                    }
                    .buttonStyle(.borderedProminent)
                    .buttonBorderShape(.circle)
                    .tint(.red)
                    .disabled(model.stopping)
                    .accessibilityLabel("Stop")
                }
                if !model.running || !isEmpty {
                    Button(action: start) {
                        Image(systemName: model.running ? "text.badge.plus" : "arrow.up")
                            .font(.title3.bold())
                            .foregroundStyle(isEmpty ? Color.diveDim : Color.diveOnAccent)
                            .frame(minWidth: 30, minHeight: 30)
                    }
                    .buttonStyle(.borderedProminent)
                    .buttonBorderShape(.circle)
                    .disabled(isEmpty || sending)
                    .accessibilityLabel(model.running ? "Queue" : "Start")
                }
            }
        }
        .padding(.horizontal)
        .padding(.vertical, 10)
        .background(Color.diveSidebar)
    }

    private func start() {
        typing = false
        sending = true
        Task {
            if await model.start(text, brain: brain) { text = "" }
            sending = false
        }
    }
}

/// What you asked for, drawn the way the Mac app draws it.
struct Bubble: View {
    let text: String

    var body: some View {
        Text(text)
            .foregroundStyle(.white)
            .padding(.horizontal, 15)
            .padding(.vertical, 10)
            .background(Color.diveBlue, in: .rect(cornerRadius: 18))
            .frame(maxWidth: .infinity, alignment: .trailing)
            .padding(.leading, 40)
    }
}

struct Outcome: View {
    let success: Bool
    let summary: String

    var body: some View {
        Label {
            Text(summary).textSelection(.enabled)
        } icon: {
            OutcomeIcon(success: success)
        }
    }
}

struct OutcomeIcon: View {
    let success: Bool

    var body: some View {
        Image(systemName: success ? "checkmark.circle.fill" : "xmark.circle.fill")
            .foregroundStyle(success ? Color.diveSuccess : Color.diveWarning)
            .accessibilityLabel(success ? "Done" : "Didn't work")
    }
}

private struct Queued: View {
    let task: QueuedTask
    let remove: () -> Void

    var body: some View {
        HStack(spacing: 4) {
            Button("Remove from Queue", systemImage: "xmark.circle", action: remove)
                .labelStyle(.iconOnly)
                .foregroundStyle(Color.diveDim)
                .frame(minWidth: 44, minHeight: 44)
            VStack(alignment: .trailing, spacing: 3) {
                Bubble(text: task.goal).opacity(0.55)
                Text("Queued").font(.caption).foregroundStyle(Color.diveDim)
            }
        }
    }
}
