import AVFoundation
import Speech
import SwiftUI

/// Hands-free: listens for a task, sends it after a pause, and reads the result back.
/// Approvals stay on the screen on purpose, so a misheard word can't say yes.
@MainActor @Observable
final class Voice {
    private(set) var on = false
    private(set) var heard = ""
    private(set) var phase = "Listening…"

    private let model: AppModel
    private let recognizer = SFSpeechRecognizer()
    private let speaker = AVSpeechSynthesizer()
    private var engine: AVAudioEngine?
    private var request: SFSpeechAudioBufferRecognitionRequest?
    private var recognition: SFSpeechRecognitionTask?
    private var pause: Task<Void, Never>?
    private var speaking: Task<Void, Never>?
    private var toSay: [String] = []
    private var told: Set<FinishedTask> = []
    /// Tells a late callback from an utterance already dealt with.
    private var turn = 0

    init(_ model: AppModel) {
        self.model = model
    }

    func toggle() async {
        if on { end() } else { await begin() }
    }

    private func begin() async {
        guard await Self.allowed() else {
            model.notice = "Hands-free needs the microphone and speech recognition. Turn both on in Settings."
            return
        }
        guard let recognizer, recognizer.isAvailable, recognizer.supportsOnDeviceRecognition else {
            model.notice = "This iPhone can't recognize speech on the device right now."
            return
        }
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playAndRecord, mode: .default, options: [.duckOthers, .defaultToSpeaker, .allowBluetoothHFP])
            try session.setActive(true)
            on = true
            told = Set(model.finished)
            UIApplication.shared.isIdleTimerDisabled = true
            try listen()
        } catch {
            end()
            model.notice = "The microphone didn't start."
        }
    }

    func end() {
        guard on else { return }
        on = false
        speaking?.cancel()
        speaking = nil
        toSay = []
        speaker.stopSpeaking(at: .immediate)
        deafen()
        heard = ""
        UIApplication.shared.isIdleTimerDisabled = false
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    func announce(_ finished: [FinishedTask]) {
        guard on else { return }
        for task in finished.reversed() where !told.contains(task) {
            told.insert(task)
            say(task.success ? task.summary : "That didn't work. \(task.summary)")
        }
    }

    /// Stops listening while talking, so the phone doesn't hear itself.
    func say(_ text: String) {
        guard on else { return }
        toSay.append(text)
        guard speaking == nil else { return }
        speaking = Task {
            deafen()
            phase = "Speaking…"
            while !toSay.isEmpty, !Task.isCancelled {
                speaker.speak(AVSpeechUtterance(string: toSay.removeFirst()))
                repeat { try? await Task.sleep(for: .milliseconds(200)) } while speaker.isSpeaking && !Task.isCancelled
            }
            guard !Task.isCancelled else { return }
            speaking = nil
            resume()
        }
    }

    private func listen() throws {
        deafen()
        guard on, let recognizer else { return }
        let engine = AVAudioEngine()
        let request = SFSpeechAudioBufferRecognitionRequest()
        request.shouldReportPartialResults = true
        request.requiresOnDeviceRecognition = true
        request.addsPunctuation = true
        try Self.feed(request, from: engine)
        engine.prepare()
        try engine.start()
        self.engine = engine
        self.request = request
        phase = "Listening…"
        let mine = turn
        recognition = Self.recognize(request, with: recognizer) { [weak self] text, ended in
            Task { @MainActor in self?.hear(text, ended: ended, turn: mine) }
        }
    }

    private func deafen() {
        turn += 1
        pause?.cancel()
        engine?.inputNode.removeTap(onBus: 0)
        engine?.stop()
        engine = nil
        request?.endAudio()
        request = nil
        recognition?.cancel()
        recognition = nil
    }

    private func resume() {
        heard = ""
        do { try listen() } catch {
            end()
            model.notice = "The microphone stopped."
        }
    }

    private func hear(_ text: String?, ended: Bool, turn: Int) {
        guard on, turn == self.turn else { return }
        if let text, !text.isEmpty, text != heard {
            heard = text
            pause?.cancel()
            pause = Task {
                try? await Task.sleep(for: .milliseconds(1600))
                if !Task.isCancelled { finish() }
            }
        }
        if ended {
            if heard.isEmpty {
                // The recognizer gives up after a long silence. Start over, gently.
                deafen()
                Task {
                    try? await Task.sleep(for: .seconds(1))
                    if on, speaking == nil, engine == nil { resume() }
                }
            } else {
                finish()
            }
        }
    }

    private func finish() {
        let text = heard.trimmingCharacters(in: .whitespacesAndNewlines)
        deafen()
        let command = text.lowercased().trimmingCharacters(in: .punctuationCharacters)
        Task {
            if ["stop", "stop the task", "cancel the task"].contains(command), model.running {
                await model.stop()
                say("Stopped.")
            } else if ["stop listening", "goodbye"].contains(command) {
                end()
            } else if !text.isEmpty {
                let brain = Brain(rawValue: UserDefaults.standard.string(forKey: "brain") ?? "") ?? .main
                let wasBusy = model.running
                if await model.start(text, brain: brain), wasBusy { say("Queued.") }
            }
            if on, speaking == nil, engine == nil { resume() }
        }
    }

    // These run off the main thread, so they are kept outside the main actor.

    private nonisolated static func allowed() async -> Bool {
        let speech = await withCheckedContinuation { done in
            SFSpeechRecognizer.requestAuthorization { done.resume(returning: $0 == .authorized) }
        }
        guard speech else { return false }
        return await AVAudioApplication.requestRecordPermission()
    }

    private nonisolated static func feed(_ request: SFSpeechAudioBufferRecognitionRequest, from engine: AVAudioEngine) throws {
        let input = engine.inputNode
        let format = input.outputFormat(forBus: 0)
        // Tapping an input with no format (no microphone, or a call has it) raises and kills the app.
        guard format.sampleRate > 0, format.channelCount > 0 else { throw CocoaError(.featureUnsupported) }
        input.installTap(onBus: 0, bufferSize: 1024, format: format) { buffer, _ in
            request.append(buffer)
        }
    }

    private nonisolated static func recognize(
        _ request: SFSpeechAudioBufferRecognitionRequest, with recognizer: SFSpeechRecognizer,
        heard: @escaping @Sendable (String?, Bool) -> Void
    ) -> SFSpeechRecognitionTask {
        recognizer.recognitionTask(with: request) { result, error in
            heard(result?.bestTranscription.formattedString, error != nil || result?.isFinal == true)
        }
    }
}
