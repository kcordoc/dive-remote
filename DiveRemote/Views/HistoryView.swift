import SwiftUI

/// Every task this phone has seen finish.
struct HistoryView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        List(model.history) { task in
            NavigationLink(value: task) { PastTaskRow(task: task) }
                .listRowBackground(Color.diveElevated)
        }
        .diveScreen()
        .overlay {
            if model.history.isEmpty {
                ContentUnavailableView("No history yet", systemImage: "clock.arrow.circlepath", description: Text("Finished tasks show up here."))
            }
        }
        .navigationTitle("History")
        .navigationBarTitleDisplayMode(.inline)
    }
}

private struct PastTaskRow: View {
    let task: PastTask

    var body: some View {
        Label {
            VStack(alignment: .leading, spacing: 4) {
                Text(task.goal).lineLimit(2)
                if !task.summary.isEmpty { Text(task.summary).font(.subheadline).foregroundStyle(Color.diveMuted).lineLimit(2) }
                Text(task.time).font(.caption).foregroundStyle(Color.diveDim)
            }
        } icon: {
            OutcomeIcon(success: task.success)
        }
        .padding(.vertical, 4)
    }
}

struct PastTaskView: View {
    let task: PastTask
    let runAgain: () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Bubble(text: task.goal)
                Outcome(success: task.success, summary: task.summary)
                Text("\(task.time) on \(task.macName)").font(.footnote).foregroundStyle(Color.diveDim)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding()
        }
        .background(Color.diveVoid)
        .safeAreaInset(edge: .bottom) {
            Button(action: runAgain) {
                Text("Run again").font(.headline).foregroundStyle(Color.diveOnAccent).frame(maxWidth: .infinity, minHeight: 36)
            }
            .buttonStyle(.borderedProminent)
            .buttonBorderShape(.capsule)
            .padding()
        }
        .navigationTitle("Task")
        .navigationBarTitleDisplayMode(.inline)
    }
}

private extension PastTask {
    var time: String {
        let formatter = DateFormatter()
        formatter.dateStyle = .medium
        formatter.timeStyle = .short
        formatter.doesRelativeDateFormatting = true
        let text = formatter.string(from: seen)
        return watched ? text : "\(text) or earlier"
    }
}
