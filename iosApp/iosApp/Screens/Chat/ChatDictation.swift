import AVFoundation
import Speech
import SwiftUI

@available(iOS 26.0, *)
@MainActor
final class ChatDictation: ObservableObject {
    @Published private(set) var transcript = ""
    @Published private(set) var isStarting = false
    @Published private(set) var isRecording = false
    @Published var error: String?

    private let audioEngine = AVAudioEngine()
    private var recognizer: SFSpeechRecognizer?
    private var request: SFSpeechAudioBufferRecognitionRequest?
    private var recognitionTask: SFSpeechRecognitionTask?
    private var requestId = UUID()
    private var installedTap = false
    private var ownsAudioSession = false

    func start() async {
        guard !isStarting, !isRecording else { return }
        let identifier = UUID()
        requestId = identifier
        transcript = ""
        error = nil
        isStarting = true
        defer { if requestId == identifier { isStarting = false } }

        guard let recognizer = SFSpeechRecognizer(locale: .current),
              recognizer.isAvailable, recognizer.supportsOnDeviceRecognition else {
            error = String(localized: "On-device dictation is unavailable for this language. You can still type a message.")
            return
        }
        let speech = await withCheckedContinuation { continuation in
            SFSpeechRecognizer.requestAuthorization { continuation.resume(returning: $0) }
        }
        guard requestId == identifier else { return }
        guard speech == .authorized else {
            error = String(localized: "Allow speech recognition in Settings to use dictation.")
            return
        }
        let microphone = await AVAudioApplication.requestRecordPermission()
        guard requestId == identifier else { return }
        guard microphone else {
            error = String(localized: "Allow microphone access in Settings to use dictation.")
            return
        }

        do {
            let audio = AVAudioSession.sharedInstance()
            try audio.setCategory(.record, mode: .measurement)
            try audio.setActive(true)
            ownsAudioSession = true
            let input = audioEngine.inputNode
            let format = input.outputFormat(forBus: 0)
            guard format.channelCount > 0, format.sampleRate > 0 else {
                stop()
                error = String(localized: "The microphone is unavailable.")
                return
            }

            let request = SFSpeechAudioBufferRecognitionRequest()
            request.requiresOnDeviceRecognition = true
            request.shouldReportPartialResults = true
            input.installTap(onBus: 0, bufferSize: 1024, format: format) { buffer, _ in
                request.append(buffer)
            }
            installedTap = true
            self.recognizer = recognizer
            self.request = request
            recognitionTask = recognizer.recognitionTask(with: request) { [weak self] result, error in
                let text = result?.bestTranscription.formattedString
                let isFinal = result?.isFinal == true
                let didFail = error != nil
                Task { @MainActor in
                    guard let self, self.requestId == identifier else { return }
                    if let text, !text.isEmpty { self.transcript = text }
                    if didFail || isFinal {
                        self.stop()
                        if didFail && self.transcript.isEmpty {
                            self.error = String(localized: "Dictation didn’t hear a message. Try again or type it.")
                        }
                    }
                }
            }
            audioEngine.prepare()
            try audioEngine.start()
            isRecording = true
        } catch {
            stop()
            self.error = String(localized: "Couldn’t start the microphone. You can still type a message.")
        }
    }

    func stop() {
        requestId = UUID()
        isStarting = false
        isRecording = false
        if installedTap {
            audioEngine.inputNode.removeTap(onBus: 0)
            installedTap = false
        }
        audioEngine.stop()
        request?.endAudio()
        recognitionTask?.cancel()
        recognitionTask = nil
        request = nil
        recognizer = nil
        if ownsAudioSession {
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
            ownsAudioSession = false
        }
    }
}
