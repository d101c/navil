import os
import UIKit
import UniformTypeIdentifiers

/// Hands the shared Maps link to the app through the navil:// scheme.
final class ShareViewController: UIViewController {
    private static let logger = Logger(subsystem: "com.navil.app.share", category: "ShareExtension")
    private static let openTimeoutNanoseconds: UInt64 = 2_000_000_000

    private var didHandle = false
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
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        guard !didHandle else { return }
        didHandle = true
        Task { await handleShare() }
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
        titleLabel.text = "Opening Navil..."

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
            self?.extensionContext?.completeRequest(returningItems: nil)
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
        let text = await sharedText()
        pendingText = text
        pendingURL = Self.appURL(for: text)

        guard let url = pendingURL else {
            Self.logger.warning("No shareable text or URL found in extension input")
            showFailure("No shareable link or text found.")
            return
        }
        await attemptOpen(url)
    }

    @MainActor
    private func attemptOpen(_ url: URL) async {
        showLoading()
        let result = await openContainingApp(url)
        if result.opened {
            extensionContext?.completeRequest(returningItems: nil)
        } else {
            Self.logger.error("Failed to open containing app via navil:// URL: \(result.detail, privacy: .public)")
            showFailure(result.detail)
        }
    }

    @MainActor
    private func showLoading() {
        spinner.isHidden = false
        spinner.startAnimating()
        titleLabel.text = "Opening Navil..."
        detailLabel.isHidden = true
        buttonStack.isHidden = true
    }

    @MainActor
    private func showFailure(_ reason: String) {
        spinner.stopAnimating()
        spinner.isHidden = true
        titleLabel.text = "Could not open Navil"
        detailLabel.text = reason
        detailLabel.isHidden = false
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
                if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier),
                   let raw = try? await provider.loadItem(forTypeIdentifier: UTType.url.identifier) {
                    extracted = Self.extractString(from: raw)?.trimmingCharacters(in: .whitespacesAndNewlines)
                }
                if (extracted?.isEmpty ?? true),
                   provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier),
                   let raw = try? await provider.loadItem(forTypeIdentifier: UTType.plainText.identifier) {
                    extracted = Self.extractString(from: raw)?.trimmingCharacters(in: .whitespacesAndNewlines)
                }
                if let value = extracted, !value.isEmpty {
                    parts.append(value)
                }
            }
        }
        return parts.joined(separator: "\n")
    }

    private static func extractString(from item: Any?) -> String? {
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
    // extensionContext.open(_:), awaiting completion before completeRequest() tears us down.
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
        var responder: UIResponder? = self
        while let current = responder {
            if current.responds(to: selector), current.method(for: selector) != nil {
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
              app.responds(to: selector),
              app.method(for: selector) != nil
        else {
            return nil
        }
        return app
    }

    @MainActor
    private func invokeOpenURL(on target: NSObject, selector: Selector, url: URL) async -> (opened: Bool, reason: String) {
        typealias Open = @convention(c) (AnyObject, Selector, NSURL, NSDictionary, AnyObject?) -> Void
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
            let completion: @convention(block) (Bool) -> Void = { success in
                Task { @MainActor in
                    resumeOnce(success, success ? "ok" : "returned false")
                }
            }
            open(target, selector, url as NSURL, NSDictionary(), completion as AnyObject)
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
