import os
import UIKit
import UniformTypeIdentifiers

/// Hands the shared Maps link to the app through the navil:// scheme.
final class ShareViewController: UIViewController {
    private static let logger = Logger(subsystem: "com.navil.app.share", category: "ShareExtension")
    private static let loadTimeoutNanoseconds: UInt64 = 1_500_000_000
    private static let openTimeoutNanoseconds: UInt64 = 2_000_000_000
    private static let foregroundGraceNanoseconds: UInt64 = 700_000_000

    private var didHandle = false
    private var didComplete = false
    private var didEnterBackground = false
    private var pendingText = ""
    private var pendingURL: URL?

    private let cardView = UIView()
    private let spinner = UIActivityIndicatorView(style: .medium)
    private let titleLabel = UILabel()
    private let detailLabel = UILabel()
    private let buttonStack = UIStackView()
    private let openButton = UIButton(type: .system)
    private let copyButton = UIButton(type: .system)
    private let doneButton = UIButton(type: .system)

    override func viewDidLoad() {
        super.viewDidLoad()
        configureUI()
        observeHostLifecycle()
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        guard !didHandle else { return }
        didHandle = true
        Task { await handleShare() }
    }

    deinit {
        NotificationCenter.default.removeObserver(self)
    }

    private func observeHostLifecycle() {
        NotificationCenter.default.addObserver(
            forName: NSNotification.Name.NSExtensionHostDidEnterBackground,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                self?.didEnterBackground = true
                self?.completeOnce()
            }
        }
    }

    private func configureUI() {
        view.backgroundColor = UIColor.black.withAlphaComponent(0.35)

        cardView.translatesAutoresizingMaskIntoConstraints = false
        cardView.backgroundColor = .secondarySystemBackground
        cardView.layer.cornerRadius = 18
        cardView.layer.cornerCurve = .continuous
        cardView.layer.borderWidth = 1 / max(view.window?.screen.scale ?? 2, 1)
        cardView.layer.borderColor = UIColor.separator.withAlphaComponent(0.4).cgColor

        spinner.translatesAutoresizingMaskIntoConstraints = false
        spinner.startAnimating()

        titleLabel.translatesAutoresizingMaskIntoConstraints = false
        titleLabel.font = .preferredFont(forTextStyle: .headline)
        titleLabel.textColor = .label
        titleLabel.textAlignment = .center
        titleLabel.text = "Reading Maps link..."

        detailLabel.translatesAutoresizingMaskIntoConstraints = false
        detailLabel.font = .preferredFont(forTextStyle: .footnote)
        detailLabel.textColor = .secondaryLabel
        detailLabel.textAlignment = .center
        detailLabel.numberOfLines = 0
        detailLabel.isHidden = true

        var openConfig = UIButton.Configuration.filled()
        openConfig.title = "Open Navil"
        openConfig.cornerStyle = .medium
        openButton.configuration = openConfig
        openButton.addAction(UIAction { [weak self] _ in
            guard let self, let url = self.pendingURL else { return }
            Task { await self.attemptOpen(url) }
        }, for: .touchUpInside)

        var copyConfig = UIButton.Configuration.tinted()
        copyConfig.title = "Copy"
        copyConfig.cornerStyle = .medium
        copyButton.configuration = copyConfig
        copyButton.addAction(UIAction { [weak self] _ in
            guard let self, !self.pendingText.isEmpty else { return }
            UIPasteboard.general.string = self.pendingText
            var updated = self.copyButton.configuration ?? UIButton.Configuration.tinted()
            updated.title = "Copied"
            self.copyButton.configuration = updated
        }, for: .touchUpInside)

        var doneConfig = UIButton.Configuration.gray()
        doneConfig.title = "Done"
        doneConfig.cornerStyle = .medium
        doneButton.configuration = doneConfig
        doneButton.addAction(UIAction { [weak self] _ in
            self?.completeOnce()
        }, for: .touchUpInside)

        buttonStack.translatesAutoresizingMaskIntoConstraints = false
        buttonStack.axis = .vertical
        buttonStack.spacing = 8
        buttonStack.isHidden = true
        buttonStack.addArrangedSubview(openButton)
        buttonStack.addArrangedSubview(copyButton)
        buttonStack.addArrangedSubview(doneButton)

        let contentStack = UIStackView(arrangedSubviews: [spinner, titleLabel, detailLabel, buttonStack])
        contentStack.translatesAutoresizingMaskIntoConstraints = false
        contentStack.axis = .vertical
        contentStack.alignment = .fill
        contentStack.spacing = 12
        contentStack.setCustomSpacing(16, after: detailLabel)

        cardView.addSubview(contentStack)
        view.addSubview(cardView)

        NSLayoutConstraint.activate([
            cardView.centerYAnchor.constraint(equalTo: view.safeAreaLayoutGuide.centerYAnchor),
            cardView.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            cardView.leadingAnchor.constraint(greaterThanOrEqualTo: view.safeAreaLayoutGuide.leadingAnchor, constant: 24),
            cardView.trailingAnchor.constraint(lessThanOrEqualTo: view.safeAreaLayoutGuide.trailingAnchor, constant: -24),
            cardView.widthAnchor.constraint(lessThanOrEqualToConstant: 320),
            cardView.widthAnchor.constraint(greaterThanOrEqualToConstant: 240),

            contentStack.topAnchor.constraint(equalTo: cardView.topAnchor, constant: 22),
            contentStack.bottomAnchor.constraint(equalTo: cardView.bottomAnchor, constant: -20),
            contentStack.leadingAnchor.constraint(equalTo: cardView.leadingAnchor, constant: 20),
            contentStack.trailingAnchor.constraint(equalTo: cardView.trailingAnchor, constant: -20),
        ])
    }

    @MainActor
    private func handleShare() async {
        showLoading("Reading Maps link...")
        let text = await sharedText()
        pendingText = text
        pendingURL = Self.appURL(for: text)

        guard let url = pendingURL else {
            Self.logger.warning("No shareable text or URL found in extension input")
            showActionCard(
                title: "Could not open Navil",
                detail: "No shareable link or text found."
            )
            return
        }
        await attemptOpen(url)
    }

    @MainActor
    private func attemptOpen(_ url: URL) async {
        didEnterBackground = false
        showLoading("Opening Navil...")
        let result = await openContainingApp(url)
        let preview = Self.previewText(from: pendingText)
        if result.opened {
            titleLabel.text = "Switching to Navil..."
            try? await Task.sleep(nanoseconds: Self.foregroundGraceNanoseconds)
            guard !didEnterBackground, !didComplete else { return }
            let detail = preview.isEmpty
                ? "Opened via \(result.detail)"
                : "\(preview)\n(Opened via \(result.detail))"
            showActionCard(
                title: "Tap Open Navil to continue",
                detail: detail
            )
        } else {
            Self.logger.error("Failed to open containing app via navil:// URL: \(result.detail, privacy: .public)")
            let detail = preview.isEmpty ? result.detail : "\(result.detail)\n\(preview)"
            showActionCard(
                title: "Could not open Navil",
                detail: detail
            )
        }
    }

    @MainActor
    private func completeOnce() {
        guard !didComplete else { return }
        didComplete = true
        extensionContext?.completeRequest(returningItems: nil)
    }

    @MainActor
    private func showLoading(_ status: String) {
        spinner.isHidden = false
        spinner.startAnimating()
        titleLabel.text = status
        detailLabel.isHidden = true
        buttonStack.isHidden = true
    }

    @MainActor
    private func showActionCard(title: String, detail: String) {
        spinner.stopAnimating()
        spinner.isHidden = true
        titleLabel.text = title
        detailLabel.text = detail
        detailLabel.isHidden = detail.isEmpty
        openButton.isHidden = (pendingURL == nil)
        copyButton.isHidden = pendingText.isEmpty
        var copyConfig = copyButton.configuration ?? UIButton.Configuration.tinted()
        copyConfig.title = "Copy"
        copyButton.configuration = copyConfig
        buttonStack.isHidden = false
    }

    private func sharedText() async -> String {
        var parts: [String] = []
        for item in extensionContext?.inputItems as? [NSExtensionItem] ?? [] {
            if let title = item.attributedContentText?.string.trimmingCharacters(in: .whitespacesAndNewlines),
               !title.isEmpty {
                parts.append(title)
            }
            for provider in item.attachments ?? [] {
                var extracted: String?
                if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier) {
                    extracted = await Self.loadStringWithTimeout(from: provider, typeIdentifier: UTType.url.identifier)
                }
                if (extracted?.isEmpty ?? true),
                   provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier) {
                    extracted = await Self.loadStringWithTimeout(from: provider, typeIdentifier: UTType.plainText.identifier)
                }
                if let value = extracted, !value.isEmpty {
                    parts.append(value)
                }
            }
        }
        return parts.joined(separator: "\n")
    }

    private static func loadStringWithTimeout(from provider: NSItemProvider, typeIdentifier: String) async -> String? {
        await withCheckedContinuation { continuation in
            var resumed = false
            var timeoutTask: Task<Void, Never>?
            let resumeOnce: @MainActor (String?) -> Void = { value in
                guard !resumed else { return }
                resumed = true
                timeoutTask?.cancel()
                continuation.resume(returning: value)
            }
            provider.loadItem(forTypeIdentifier: typeIdentifier, options: nil) { item, error in
                if let error {
                    Self.logger.warning("loadItem(\(typeIdentifier, privacy: .public)) failed: \(error.localizedDescription, privacy: .public)")
                }
                let value = Self.extractString(from: item)?.trimmingCharacters(in: .whitespacesAndNewlines)
                Task { @MainActor in
                    resumeOnce(value)
                }
            }
            timeoutTask = Task { @MainActor in
                try? await Task.sleep(nanoseconds: Self.loadTimeoutNanoseconds)
                guard !Task.isCancelled else { return }
                Self.logger.warning("loadItem(\(typeIdentifier, privacy: .public)) timed out")
                resumeOnce(nil)
            }
        }
    }

    private nonisolated static func extractString(from item: Any?) -> String? {
        if let url = item as? URL {
            return url.absoluteString
        }
        if let url = item as? NSURL {
            return url.absoluteString
        }
        if let string = item as? String {
            return string
        }
        if let attributed = item as? NSAttributedString {
            return attributed.string
        }
        if let data = item as? Data {
            return String(data: data, encoding: .utf8)
        }
        return nil
    }

    private static func previewText(from text: String) -> String {
        let singleLine = text
            .components(separatedBy: .newlines)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .first { !$0.isEmpty } ?? ""
        guard singleLine.count > 96 else { return singleLine }
        return String(singleLine.prefix(93)) + "..."
    }

    private static func appURL(for text: String) -> URL? {
        guard !text.isEmpty else { return nil }
        var components = URLComponents()
        components.scheme = "navil"
        components.host = "share"
        components.queryItems = [URLQueryItem(name: "text", value: text)]
        return components.url
    }

    // Extensions have no public API to open their app, and UIApplication.open is unavailable to
    // them at compile time. Try responder-chain UIApplication, then sharedApplication, then
    // extensionContext.open(_:), awaiting completion safely.
    @MainActor
    private func openContainingApp(_ url: URL) async -> (opened: Bool, detail: String) {
        let openSelector = NSSelectorFromString("openURL:options:completionHandler:")
        var attempts: [String] = []

        let responderApp = findOpenResponder(for: openSelector)
        if let responderApp {
            let outcome = await invokeOpenURL(on: responderApp, selector: openSelector, url: url)
            if outcome.opened {
                return (true, "responder")
            }
            attempts.append("responder: \(outcome.reason)")
        } else {
            attempts.append("responder: none")
        }

        if let sharedApp = lookupSharedApplication(respondingTo: openSelector) {
            if sharedApp === responderApp {
                attempts.append("sharedApp: same")
            } else {
                let outcome = await invokeOpenURL(on: sharedApp, selector: openSelector, url: url)
                if outcome.opened {
                    return (true, "sharedApplication")
                }
                attempts.append("sharedApp: \(outcome.reason)")
            }
        } else {
            attempts.append("sharedApp: unavailable")
        }

        if let context = extensionContext {
            let outcome = await openViaExtensionContext(context, url: url)
            if outcome.opened {
                return (true, "extensionContext")
            }
            attempts.append("context: \(outcome.reason)")
        } else {
            attempts.append("context: none")
        }

        return (false, "Open failed (\(attempts.joined(separator: "; ")))")
    }

    private func findOpenResponder(for selector: Selector) -> NSObject? {
        let appClass = NSClassFromString("UIApplication")
        var responder: UIResponder? = self
        while let current = responder {
            if let appClass, current.isKind(of: appClass),
               current.responds(to: selector),
               current.method(for: selector) != nil {
                return current
            }
            responder = current.next
        }
        return nil
    }

    private func lookupSharedApplication(respondingTo selector: Selector) -> NSObject? {
        let sharedSelector = NSSelectorFromString("sharedApplication")
        guard let appClass = NSClassFromString("UIApplication") as? NSObject.Type,
              appClass.responds(to: sharedSelector),
              let app = appClass.perform(sharedSelector)?.takeUnretainedValue() as? NSObject,
              app.isKind(of: appClass),
              app.responds(to: selector),
              app.method(for: selector) != nil
        else {
            return nil
        }
        return app
    }

    @MainActor
    private func invokeOpenURL(on target: NSObject, selector: Selector, url: URL) async -> (opened: Bool, reason: String) {
        typealias OpenCompletion = @convention(block) (Bool) -> Void
        typealias Open = @convention(c) (AnyObject, Selector, NSURL, NSDictionary, OpenCompletion?) -> Void
        guard let implementation = target.method(for: selector) else {
            return (false, "no IMP")
        }
        let open = unsafeBitCast(implementation, to: Open.self)
        return await withCheckedContinuation { continuation in
            var resumed = false
            var timeoutTask: Task<Void, Never>?
            let resumeOnce: @MainActor (Bool, String) -> Void = { success, reason in
                guard !resumed else { return }
                resumed = true
                timeoutTask?.cancel()
                continuation.resume(returning: (success, reason))
            }
            let completion: OpenCompletion = { success in
                Task { @MainActor in
                    resumeOnce(success, success ? "ok" : "returned false")
                }
            }
            withExtendedLifetime(completion) {
                open(target, selector, url as NSURL, NSDictionary(), completion)
            }
            timeoutTask = Task { @MainActor in
                try? await Task.sleep(nanoseconds: Self.openTimeoutNanoseconds)
                guard !Task.isCancelled else { return }
                resumeOnce(false, "timed out")
            }
        }
    }

    @MainActor
    private func openViaExtensionContext(_ context: NSExtensionContext, url: URL) async -> (opened: Bool, reason: String) {
        await withCheckedContinuation { continuation in
            var resumed = false
            var timeoutTask: Task<Void, Never>?
            let resumeOnce: @MainActor (Bool, String) -> Void = { success, reason in
                guard !resumed else { return }
                resumed = true
                timeoutTask?.cancel()
                continuation.resume(returning: (success, reason))
            }
            context.open(url) { success in
                Task { @MainActor in
                    resumeOnce(success, success ? "ok" : "returned false")
                }
            }
            timeoutTask = Task { @MainActor in
                try? await Task.sleep(nanoseconds: Self.openTimeoutNanoseconds)
                guard !Task.isCancelled else { return }
                resumeOnce(false, "timed out")
            }
        }
    }
}
