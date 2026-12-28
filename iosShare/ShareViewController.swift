import os
import UIKit
import UniformTypeIdentifiers

/// Hands the shared Maps link to the app through the navil:// scheme.
final class ShareViewController: UIViewController {
    private static let logger = Logger(subsystem: "com.navil.app.share", category: "ShareExtension")
    private static let openTimeoutNanoseconds: UInt64 = 2_000_000_000

    private var didHandle = false

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        guard !didHandle else { return }
        didHandle = true
        Task {
            let text = await sharedText()
            if let url = Self.appURL(for: text) {
                let opened = await openContainingApp(url)
                if !opened {
                    Self.logger.error("Failed to open containing app via navil:// URL")
                }
            } else {
                Self.logger.warning("No shareable text or URL found in extension input")
            }
            extensionContext?.completeRequest(returningItems: nil)
        }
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
                    extracted = Self.extractString(from: raw)
                }
                if extracted == nil,
                   provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier),
                   let raw = try? await provider.loadItem(forTypeIdentifier: UTType.plainText.identifier) {
                    extracted = Self.extractString(from: raw)
                }
                if let value = extracted?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty {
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
    // them at compile time, so find the application in the responder chain and call it at runtime.
    // Await the completion handler before completeRequest() so iOS does not tear down the extension
    // before LaunchServices opens the containing app.
    @MainActor
    private func openContainingApp(_ url: URL) async -> Bool {
        typealias Open = @convention(c) (AnyObject, Selector, NSURL, NSDictionary, AnyObject?) -> Void
        let selector = NSSelectorFromString("openURL:options:completionHandler:")
        var responder: UIResponder? = self
        while let current = responder {
            if current.responds(to: selector), let implementation = current.method(for: selector) {
                let open = unsafeBitCast(implementation, to: Open.self)
                return await withCheckedContinuation { continuation in
                    var resumed = false
                    var timeoutTask: Task<Void, Never>?
                    let resumeOnce: @MainActor (Bool) -> Void = { success in
                        guard !resumed else { return }
                        resumed = true
                        timeoutTask?.cancel()
                        continuation.resume(returning: success)
                    }
                    let completion: @convention(block) (Bool) -> Void = { success in
                        Task { @MainActor in
                            resumeOnce(success)
                        }
                    }
                    open(current, selector, url as NSURL, NSDictionary(), completion as AnyObject)
                    timeoutTask = Task { @MainActor in
                        try? await Task.sleep(nanoseconds: Self.openTimeoutNanoseconds)
                        guard !Task.isCancelled else { return }
                        resumeOnce(false)
                    }
                }
            }
            responder = current.next
        }
        return false
    }
}
