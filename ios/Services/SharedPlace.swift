import CoreLocation

/// A destination shared from another app: an exact point, or a query to search for.
struct SharedPlace {
    var name: String?
    var coordinate: CLLocationCoordinate2D?
}

/// Mirrors android/app/src/main/java/com/bandnav/android/data/SharedPlace.kt.
enum SharedPlaceParser {
    private static let number = #"-?\d+(?:\.\d+)?"#
    private static let nameQueryKeys = ["q", "query", "destination", "daddr"]
    private static let coordQueryKeys = ["q", "query", "destination", "daddr", "ll", "sll", "center"]

    static func findLink(_ text: String) -> String? {
        guard let range = text.range(of: #"https://\S+"#, options: [.regularExpression, .caseInsensitive]) else {
            return nil
        }
        var link = String(text[range])
        while let last = link.last, ".,;:!?)]}>\"'".contains(last) {
            link.removeLast()
        }
        return link.isEmpty ? nil : link
    }

    static func isMapsLink(_ link: String) -> Bool {
        guard let url = URL(string: link),
              url.scheme?.lowercased() == "https",
              let host = url.host?.lowercased()
        else { return false }
        return host == "maps.app.goo.gl" || host == "goo.gl" ||
            host.range(of: #"^(www\.|maps\.)?google(\.com?)?\.[a-z]{2,3}$"#, options: .regularExpression) != nil
    }

    static func coordinate(_ text: String) -> CLLocationCoordinate2D? {
        match(#"^\s*(\#(number)),\s*\+?(\#(number))\s*$"#, in: text)
    }

    static func parseLink(_ link: String) -> SharedPlace {
        guard let components = URLComponents(string: link) else { return SharedPlace() }
        let segments = components.percentEncodedPath.components(separatedBy: "/").map(decode)
        var query: [String: String] = [:]
        for item in components.percentEncodedQueryItems ?? [] {
            query[item.name] = decode(item.value ?? "")
        }
        let pathCandidates = ["place", "search"].compactMap { segment(after: $0, in: segments) }
        let nameCandidates = nameQueryKeys.compactMap { query[$0] } + pathCandidates
        let coordCandidates = coordQueryKeys.compactMap { query[$0] } + pathCandidates

        let decodedLink = link.removingPercentEncoding ?? link
        // "!3d…!4d…" is the pin itself; prefer it over explicit params and "@lat,lng" camera fallback.
        let pin = match(#"!3d(\#(number))!4d(\#(number))"#, in: decodedLink)
            ?? match(#"!3d(\#(number))!4d(\#(number))"#, in: link)
        let explicit = coordCandidates.lazy.compactMap(coordinate).first
        let camera = match(#"@(\#(number)),\s*\+?(\#(number))"#, in: decodedLink)
        return SharedPlace(
            name: nameCandidates.first { !$0.isEmpty && coordinate($0) == nil },
            coordinate: pin ?? explicit ?? camera
        )
    }

    static func parseHTML(_ html: String) -> (redirectURL: String?, place: SharedPlace) {
        let normalized = html
            .replacingOccurrences(of: "&amp;", with: "&")
            .replacingOccurrences(of: "\\u003d", with: "=", options: .caseInsensitive)
            .replacingOccurrences(of: "\\u0026", with: "&", options: .caseInsensitive)
        let decoded = normalized.removingPercentEncoding ?? normalized

        let redirectURL = firstCapture(
            pattern: #"http-equiv=["']?refresh["']?[^>]*content=["'][^"']*url=([^"'\s>]+)"#,
            in: normalized
        ) ?? firstCapture(
            pattern: #"property=["']og:url["'][^>]*content=["']([^"']+)["']"#,
            in: normalized
        ) ?? firstCapture(
            pattern: #"window\.location(?:\.href)?\s*=\s*["']([^"']+)["']"#,
            in: normalized
        )

        let coord = match(#"!3d(\#(number))!4d(\#(number))"#, in: decoded)
            ?? match(#"(?:center|markers|ll|sll)=(\#(number))(?:,|%2[Cc])\s*\+?(\#(number))"#, in: decoded)
            ?? match(#"@(\#(number)),\s*\+?(\#(number))"#, in: decoded)

        return (redirectURL.flatMap { isMapsLink($0) ? $0 : nil }, SharedPlace(name: nil, coordinate: coord))
    }

    private static func firstCapture(pattern: String, in text: String) -> String? {
        guard let regex = try? NSRegularExpression(pattern: pattern, options: .caseInsensitive),
              let found = regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)),
              let range = Range(found.range(at: 1), in: text)
        else { return nil }
        return String(text[range])
    }

    private static func segment(after marker: String, in segments: [String]) -> String? {
        guard let index = segments.firstIndex(of: marker), index + 1 < segments.count else { return nil }
        return segments[index + 1]
    }

    private static func decode(_ value: String) -> String {
        let spaced = value.replacingOccurrences(of: "+", with: " ")
        return (spaced.removingPercentEncoding ?? spaced).trimmingCharacters(in: .whitespaces)
    }

    private static func match(_ pattern: String, in text: String) -> CLLocationCoordinate2D? {
        guard let regex = try? NSRegularExpression(pattern: pattern),
              let found = regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)),
              let latRange = Range(found.range(at: 1), in: text),
              let lngRange = Range(found.range(at: 2), in: text),
              let lat = Double(text[latRange]),
              let lng = Double(text[lngRange]),
              (-90...90).contains(lat),
              (-180...180).contains(lng)
        else { return nil }
        return CLLocationCoordinate2D(latitude: lat, longitude: lng)
    }
}

struct SharedPlaceResolver {
    private static let maxRedirects = 5
    private static let maxHTMLBytes = 256 * 1024

    var redirect: (String) async -> String?
    private var fetchHTML: (String) async -> String?

    init() {
        self.redirect = Self.httpRedirect
        self.fetchHTML = Self.httpHTML
    }

    init(
        redirect: @escaping (String) async -> String?,
        fetchHTML: @escaping (String) async -> String? = { _ in nil }
    ) {
        self.redirect = redirect
        self.fetchHTML = fetchHTML
    }

    func resolve(_ sharedText: String) async -> SharedPlace {
        if let coordinate = SharedPlaceParser.coordinate(sharedText) {
            return SharedPlace(coordinate: coordinate)
        }
        // Google Maps puts the place name on the line above the link.
        let title = sharedText.components(separatedBy: .newlines)
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .first { !$0.isEmpty && !$0.lowercased().hasPrefix("https://") }
        var link = SharedPlaceParser.findLink(sharedText)
        var place = SharedPlace()
        var hops = 0
        while let current = link, SharedPlaceParser.isMapsLink(current) {
            let found = SharedPlaceParser.parseLink(current)
            place = SharedPlace(name: found.name ?? place.name, coordinate: found.coordinate)
            if place.coordinate != nil || hops == Self.maxRedirects { break }
            hops += 1
            if let next = await redirect(current) {
                link = next
                continue
            }
            if let html = await fetchHTML(current) {
                let extracted = SharedPlaceParser.parseHTML(html)
                if let coord = extracted.place.coordinate {
                    place.coordinate = coord
                    break
                }
                if let next = extracted.redirectURL, next != current {
                    link = next
                    continue
                }
            }
            link = nil
        }
        place.name = title ?? place.name
        return place
    }

    private static func httpRedirect(_ link: String) async -> String? {
        guard let url = URL(string: link) else { return nil }
        var request = URLRequest(url: url, timeoutInterval: 10)
        request.setValue(NavilConstants.httpUserAgent, forHTTPHeaderField: "User-Agent")
        guard let (_, response) = try? await URLSession.shared.data(for: request, delegate: RedirectBlocker()),
              let location = (response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Location")
        else { return nil }
        return URL(string: location, relativeTo: url)?.absoluteString
    }

    private static func httpHTML(_ link: String) async -> String? {
        guard let url = URL(string: link) else { return nil }
        var request = URLRequest(url: url, timeoutInterval: 10)
        request.setValue(NavilConstants.httpUserAgent, forHTTPHeaderField: "User-Agent")
        guard let (data, response) = try? await URLSession.shared.data(for: request, delegate: RedirectBlocker()),
              let http = response as? HTTPURLResponse,
              (200...299).contains(http.statusCode),
              !data.isEmpty
        else { return nil }
        let capped = data.prefix(Self.maxHTMLBytes)
        return String(data: capped, encoding: .utf8) ?? String(data: capped, encoding: .isoLatin1)
    }
}

/// Stops URLSession at each hop so only Google hosts are ever requested.
private final class RedirectBlocker: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest
    ) async -> URLRequest? {
        nil
    }
}
