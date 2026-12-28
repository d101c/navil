import Foundation

/// Streams maneuver vectors and chunked JPEG frames to the band app.
@MainActor
final class MiBandNavStreamer {
    private unowned let link: MiBandBLEManager
    private var frameCounter: Int = 1
    private var lastVector = ""
    private var lastVectorDate = Date.distantPast
    private var lastStatusDate = Date.distantPast
    private static let statusKeepaliveInterval: TimeInterval = 20.0
    private var isSendingFrame: Bool = false

    func resetStatusKeepalive() {
        lastStatusDate = .distantPast
    }

    init(link: MiBandBLEManager) {
        self.link = link
    }

    private static let cmdActionRegex = try? NSRegularExpression(pattern: #""action"\s*:\s*"([a-z_]+)""#)

    static func buildVectorPayload(
        speedKmh: Int,
        distance: String,
        street: String,
        maneuver: String,
        vibrate: Bool,
        vibrateMode: String? = nil,
        orientation: String = "portrait",
        statusText: String = "",
        progress: Int = -1,
        sleep: Bool = false,
        offRoute: Bool = false,
        unit: String = "km/h",
        overspeed: Bool = false,
        arrowsOnly: Bool = false,
        roundaboutExit: Int = 0,
        nextManeuver: String = "",
        nextDistance: String = "",
        phoneBat: Int = -1,
        gpsOk: Bool = false,
        ttsMuted: Bool = false
    ) -> [String: Any] {
        let vibValue: Any = vibrateMode ?? (vibrate ? "short" : false)
        var obj: [String: Any] = [
            "type": "vec",
            "speed": speedKmh,
            "distance": distance,
            "street": street,
            "maneuver": maneuver,
            "vibrate": vibValue,
            "orientation": orientation,
            "sleep": sleep,
            "offRoute": offRoute,
            "unit": unit,
            "overspeed": overspeed,
            "arrowsOnly": arrowsOnly,
            "phoneBat": phoneBat,
            "gpsOk": gpsOk,
            "ttsMuted": ttsMuted
        ]
        if !statusText.isEmpty {
            obj["statusText"] = statusText
        }
        if progress >= 0 {
            obj["progress"] = progress
        }
        if roundaboutExit > 0 {
            obj["roundaboutExit"] = roundaboutExit
        }
        if !nextManeuver.isEmpty {
            obj["nextManeuver"] = nextManeuver
        }
        if !nextDistance.isEmpty {
            obj["nextDistance"] = nextDistance
        }
        return obj
    }

    static func buildIdlePayload(phoneBat: Int = -1, gpsOk: Bool = false) -> [String: Any] {
        [
            "type": "idle",
            "phoneBat": phoneBat,
            "gpsOk": gpsOk
        ]
    }

    static func buildCallPayload(state: String, caller: String, app: String) -> [String: Any] {
        [
            "type": "call",
            "state": state,
            "caller": caller,
            "app": app
        ]
    }

    static func extractBandCommandAction(from decodedData: Data) -> String? {
        guard let text = String(data: decodedData, encoding: .utf8),
              text.contains("\"cmd\""),
              let regex = cmdActionRegex else {
            return nil
        }
        let range = NSRange(text.startIndex..<text.endIndex, in: text)
        guard let match = regex.firstMatch(in: text, options: [], range: range),
              let actionRange = Range(match.range(at: 1), in: text) else {
            return nil
        }
        return String(text[actionRange])
    }

    static func dedupSignature(
        speedKmh: Int,
        distance: String,
        street: String,
        maneuver: String,
        orientation: String,
        statusText: String,
        progress: Int,
        sleep: Bool,
        offRoute: Bool,
        unit: String = "km/h",
        overspeed: Bool = false,
        arrowsOnly: Bool = false,
        roundaboutExit: Int = 0,
        nextManeuver: String = "",
        nextDistance: String = "",
        phoneBat: Int = -1,
        gpsOk: Bool = false,
        ttsMuted: Bool = false
    ) -> String {
        "\(speedKmh)|\(distance)|\(street)|\(maneuver)|\(orientation)|\(statusText)|\(progress)|\(sleep)|\(offRoute)|\(unit)|\(overspeed)|\(arrowsOnly)|\(roundaboutExit)|\(nextManeuver)|\(nextDistance)|\(phoneBat)|\(gpsOk)|\(ttsMuted)"
    }

    func sendNavVector(
        packageName: String = NavilConstants.bandPackage,
        speedKmh: Int,
        distance: String,
        street: String,
        maneuver: String,
        vibrate: Bool,
        vibrateMode: String? = nil,
        orientation: String = "portrait",
        statusText: String = "",
        progress: Int = -1,
        sleep: Bool = false,
        offRoute: Bool = false,
        unit: String = "km/h",
        overspeed: Bool = false,
        arrowsOnly: Bool = false,
        roundaboutExit: Int = 0,
        nextManeuver: String = "",
        nextDistance: String = "",
        phoneBat: Int = -1,
        gpsOk: Bool = false,
        ttsMuted: Bool = false
    ) {
        guard link.isAuthenticated, !link.isInstallingRpk else {
            if !link.isAuthenticated { link.connectDirectly() }
            return
        }
        guard let fp = link.appFingerprints[packageName] else {
            link.sendEncryptedCommand(MiWearProtocol.buildCommand(type: 20, subtype: 0))
            link.appendLog("Fetching fingerprint for \(packageName)...")
            return
        }

        // Unchanged HUDs are skipped to spare BLE airtime; periodic resend covers a reopened band app.
        let state = Self.dedupSignature(
            speedKmh: speedKmh,
            distance: distance,
            street: street,
            maneuver: maneuver,
            orientation: orientation,
            statusText: statusText,
            progress: progress,
            sleep: sleep,
            offRoute: offRoute,
            unit: unit,
            overspeed: overspeed,
            arrowsOnly: arrowsOnly,
            roundaboutExit: roundaboutExit,
            nextManeuver: nextManeuver,
            nextDistance: nextDistance,
            phoneBat: phoneBat,
            gpsOk: gpsOk,
            ttsMuted: ttsMuted
        )
        if !vibrate && state == lastVector && Date().timeIntervalSince(lastVectorDate) < 5 { return }
        lastVector = state
        lastVectorDate = Date()

        let now = Date()
        if now.timeIntervalSince(lastStatusDate) >= Self.statusKeepaliveInterval {
            let statusCmd = MiWearProtocol.buildThirdPartyAppStatus(packageName: packageName, fingerprint: fp, status: 1)
            link.sendEncryptedCommand(statusCmd, highPriority: true)
            lastStatusDate = now
        }

        let obj = Self.buildVectorPayload(
            speedKmh: speedKmh,
            distance: distance,
            street: street,
            maneuver: maneuver,
            vibrate: vibrate,
            vibrateMode: vibrateMode,
            orientation: orientation,
            statusText: statusText,
            progress: progress,
            sleep: sleep,
            offRoute: offRoute,
            unit: unit,
            overspeed: overspeed,
            arrowsOnly: arrowsOnly,
            roundaboutExit: roundaboutExit,
            nextManeuver: nextManeuver,
            nextDistance: nextDistance,
            phoneBat: phoneBat,
            gpsOk: gpsOk,
            ttsMuted: ttsMuted
        )
        guard let json = try? JSONSerialization.data(withJSONObject: obj) else { return }
        let msgCmd = MiWearProtocol.buildThirdPartyMessage(packageName: packageName, fingerprint: fp, content: json)
        link.sendEncryptedCommand(msgCmd, highPriority: true)
    }

    func sendNavIdle(packageName: String = NavilConstants.bandPackage, phoneBat: Int = -1, gpsOk: Bool = false) {
        link.latestDarkMapImage = nil
        lastVector = ""
        guard link.isAuthenticated, !link.isInstallingRpk, let fp = link.appFingerprints[packageName] else { return }
        let obj = Self.buildIdlePayload(phoneBat: phoneBat, gpsOk: gpsOk)
        guard let json = try? JSONSerialization.data(withJSONObject: obj) else { return }
        let msgCmd = MiWearProtocol.buildThirdPartyMessage(packageName: packageName, fingerprint: fp, content: json)
        link.sendEncryptedCommand(msgCmd, highPriority: true)
        link.appendLog("Band set to standby.")
    }

    func sendCallAlert(packageName: String = NavilConstants.bandPackage, state: String, caller: String, app: String) {
        guard link.isAuthenticated, !link.isInstallingRpk, let fp = link.appFingerprints[packageName] else { return }
        let obj = Self.buildCallPayload(state: state, caller: caller, app: app)
        guard let json = try? JSONSerialization.data(withJSONObject: obj) else { return }
        let msgCmd = MiWearProtocol.buildThirdPartyMessage(packageName: packageName, fingerprint: fp, content: json)
        link.sendEncryptedCommand(msgCmd, highPriority: true)
        link.appendLog("Call alert (\(state)): \(app) - \(caller)")
    }

    func launchBandApp(packageName: String = NavilConstants.bandPackage, uri: String = "/pages/index") {
        guard link.isAuthenticated, !link.isInstallingRpk, let fp = link.appFingerprints[packageName] else { return }
        lastStatusDate = .distantPast
        let cmd = MiWearProtocol.buildThirdPartyLaunchApp(packageName: packageName, fingerprint: fp, uri: uri)
        link.sendEncryptedCommand(cmd, highPriority: true)
        link.appendLog("Opening Navil on Mi Band 9 (\(uri))...")
    }

    func sendNavFrame(packageName: String = NavilConstants.bandPackage, jpegData: Data) async {
        guard link.isAuthenticated, !link.isInstallingRpk, !isSendingFrame, let fp = link.appFingerprints[packageName] else { return }
        isSendingFrame = true
        defer { isSendingFrame = false }
        let b64 = jpegData.base64EncodedString()
        let chunkSize = 480
        let total = (b64.count + chunkSize - 1) / chunkSize
        let id = frameCounter
        let started = Date()
        frameCounter += 1

        func sendJson(_ obj: [String: Any]) {
            guard let data = try? JSONSerialization.data(withJSONObject: obj) else { return }
            link.sendEncryptedCommand(MiWearProtocol.buildThirdPartyMessage(packageName: packageName, fingerprint: fp, content: data))
        }

        sendJson(["type": "jb", "id": id, "n": total])
        try? await Task.sleep(nanoseconds: link.hasPendingWrites ? 20_000_000 : 10_000_000)

        let chars = Array(b64)
        for i in 0..<total {
            guard link.isAuthenticated, !link.isInstallingRpk, !Task.isCancelled else { return }
            let start = i * chunkSize
            let end = min(start + chunkSize, chars.count)
            sendJson(["type": "jc", "id": id, "i": i, "d": String(chars[start..<end])])
            if link.hasPendingWrites {
                // Sleeping alone lets chunks pile up on a slow link and reach the band in a burst.
                while link.hasPendingWrites && link.isAuthenticated && !Task.isCancelled {
                    try? await Task.sleep(nanoseconds: 15_000_000)
                }
            } else {
                try? await Task.sleep(nanoseconds: 10_000_000)
            }
        }
        if !link.hasPendingWrites {
            try? await Task.sleep(nanoseconds: 20_000_000)
        }
        link.appendLog("Map #\(id): \(String(format: "%.1f", Date().timeIntervalSince(started))) s, \(jpegData.count)B, \(total) chunks")
    }
}
