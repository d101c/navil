import AVFoundation
import Foundation

@MainActor
final class VoiceGuidanceService: NSObject {
    static let enabledKey = "voice_guidance_enabled"

    private let synthesizer = AVSpeechSynthesizer()
    private let defaults: UserDefaults
    private var audioSessionActive = false

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        super.init()
        synthesizer.delegate = self
    }

    var isEnabled: Bool {
        defaults.bool(forKey: Self.enabledKey)
    }

    func speak(_ text: String) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard isEnabled, !trimmed.isEmpty else { return }

        // Interrupt any stale cue so riders never hear queued turns after passing them.
        if synthesizer.isSpeaking || synthesizer.isPaused {
            synthesizer.stopSpeaking(at: .immediate)
        }

        activateAudioSession()

        let utterance = AVSpeechUtterance(string: trimmed)
        let bcp47 = Locale.current.identifier.replacingOccurrences(of: "_", with: "-")
        utterance.voice = AVSpeechSynthesisVoice(language: bcp47)
            ?? AVSpeechSynthesisVoice(language: "en-US")
        utterance.volume = 1.0
        synthesizer.speak(utterance)
    }

    func stop() {
        if synthesizer.isSpeaking || synthesizer.isPaused {
            synthesizer.stopSpeaking(at: .immediate)
        }
        deactivateAudioSession()
    }

    private func activateAudioSession() {
        let session = AVAudioSession.sharedInstance()
        do {
            try session.setCategory(
                .playback,
                mode: .voicePrompt,
                options: [.duckOthers, .interruptSpokenAudioAndMixWithOthers]
            )
            try session.setActive(true)
            audioSessionActive = true
        } catch {
            NSLog("NavilLog VoiceGuidance audio session error: %@", error.localizedDescription)
        }
    }

    private func deactivateAudioSessionIfIdle() {
        guard !synthesizer.isSpeaking && !synthesizer.isPaused else { return }
        deactivateAudioSession()
    }

    private func deactivateAudioSession() {
        guard audioSessionActive else { return }
        audioSessionActive = false
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
}

extension VoiceGuidanceService: AVSpeechSynthesizerDelegate {
    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) {
        Task { @MainActor [weak self] in
            self?.deactivateAudioSessionIfIdle()
        }
    }

    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didCancel utterance: AVSpeechUtterance) {
        Task { @MainActor [weak self] in
            self?.deactivateAudioSessionIfIdle()
        }
    }
}
