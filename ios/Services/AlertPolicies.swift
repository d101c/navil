import Foundation

/// Deduplicates spoken turn and off-route prompts per turn key.
struct VoiceGuidancePolicy {
    static let approachMeters = 200.0
    static let immediateMeters = 50.0
    static let arriveMeters = 35.0
    static let offRouteCooldownSeconds: TimeInterval = 25.0

    private var lastApproachKey: String?
    private var lastNowKey: String?
    private var lastArriveKey: String?
    private var lastOffRouteDate: Date?

    mutating func promptForStep(
        maneuver: TurnManeuver,
        distanceMeters: Double,
        streetName: String
    ) -> String? {
        let turnKey = "\(maneuver.velaKey)_\(streetName)"

        if maneuver == .arrive {
            guard distanceMeters <= Self.arriveMeters, lastArriveKey != turnKey else { return nil }
            lastArriveKey = turnKey
            return Self.formatTurnPrompt(maneuver: maneuver, distanceMeters: distanceMeters, streetName: streetName)
        }

        if distanceMeters <= Self.immediateMeters {
            guard lastNowKey != turnKey else { return nil }
            lastNowKey = turnKey
            lastApproachKey = turnKey
            return Self.formatTurnPrompt(maneuver: maneuver, distanceMeters: distanceMeters, streetName: streetName)
        }

        if maneuver != .straight, distanceMeters <= Self.approachMeters, lastApproachKey != turnKey {
            lastApproachKey = turnKey
            return Self.formatTurnPrompt(maneuver: maneuver, distanceMeters: distanceMeters, streetName: streetName)
        }

        return nil
    }

    mutating func shouldSpeakOffRoute(now: Date = Date()) -> Bool {
        if let last = lastOffRouteDate, now.timeIntervalSince(last) < Self.offRouteCooldownSeconds {
            return false
        }
        lastOffRouteDate = now
        return true
    }

    mutating func reset() {
        lastApproachKey = nil
        lastNowKey = nil
        lastArriveKey = nil
        lastOffRouteDate = nil
    }

    static func formatTurnPrompt(
        maneuver: TurnManeuver,
        distanceMeters: Double,
        streetName: String
    ) -> String {
        let street = streetName.trimmingCharacters(in: .whitespacesAndNewlines)

        if maneuver == .arrive {
            return street.isEmpty ? "You have arrived" : "You have arrived at \(street)"
        }

        if distanceMeters <= immediateMeters {
            switch maneuver {
            case .straight: return "Continue straight"
            case .turnLeft: return "Turn left now"
            case .turnRight: return "Turn right now"
            case .slightLeft, .keepLeft, .forkLeft: return "Keep slight left now"
            case .slightRight, .keepRight, .forkRight: return "Keep slight right now"
            case .sharpLeft: return "Turn sharp left now"
            case .sharpRight: return "Turn sharp right now"
            case .uTurn: return "Make a U-turn now"
            case .roundabout: return "Enter roundabout now"
            case .arrive: return "You have arrived"
            }
        }

        let rounded = max(10, Int((distanceMeters / 10.0).rounded() * 10))
        let action: String
        switch maneuver {
        case .straight: action = "continue straight"
        case .turnLeft: action = "turn left"
        case .turnRight: action = "turn right"
        case .slightLeft: action = "keep slight left"
        case .slightRight: action = "keep slight right"
        case .sharpLeft: action = "turn sharp left"
        case .sharpRight: action = "turn sharp right"
        case .keepLeft: action = "keep left"
        case .keepRight: action = "keep right"
        case .forkLeft: action = "take the left fork"
        case .forkRight: action = "take the right fork"
        case .uTurn: action = "make a U-turn"
        case .roundabout: action = "enter the roundabout"
        case .arrive: action = "arrive"
        }

        return street.isEmpty
            ? "In \(rounded) meters, \(action)"
            : "In \(rounded) meters, \(action) onto \(street)"
    }
}

/// Formats turn cards using strictly printable ASCII so legacy watches avoid missing-glyph boxes.
enum AsciiNotificationFormatter {
    static func toPureAscii(_ input: String) -> String {
        let replaced = input
            .replacingOccurrences(of: "\u{2018}", with: "'")
            .replacingOccurrences(of: "\u{2019}", with: "'")
            .replacingOccurrences(of: "\u{201C}", with: "\"")
            .replacingOccurrences(of: "\u{201D}", with: "\"")
            .replacingOccurrences(of: "\u{2013}", with: "-")
            .replacingOccurrences(of: "\u{2014}", with: "-")
            .replacingOccurrences(of: "\u{00B7}", with: "-")
            .replacingOccurrences(of: "\u{2022}", with: "-")
            .replacingOccurrences(of: "\u{2026}", with: "...")

        let folded = replaced.folding(
            options: [.diacriticInsensitive, .widthInsensitive],
            locale: Locale(identifier: "en_US_POSIX")
        )

        var output = String.UnicodeScalarView()
        output.reserveCapacity(folded.unicodeScalars.count)
        for scalar in folded.unicodeScalars {
            if (0x20...0x7E).contains(scalar.value) || scalar.value == 0x0A {
                output.append(scalar)
            }
        }

        return String(output)
            .split(separator: "\n", omittingEmptySubsequences: false)
            .map { line in
                line.split(whereSeparator: { $0 == " " || $0 == "\t" })
                    .joined(separator: " ")
            }
            .joined(separator: "\n")
    }

    static func formatTurnCard(
        maneuver: TurnManeuver,
        distanceText: String,
        streetName: String,
        hudStatus: String,
        isOffRoute: Bool,
        offRouteMeters: Int
    ) -> (title: String, body: String) {
        let rawTitle: String
        if isOffRoute {
            rawTitle = "[!] OFF ROUTE (\(max(0, offRouteMeters))m)"
        } else {
            let tag = directionTag(for: maneuver)
            let dist = distanceText.trimmingCharacters(in: .whitespacesAndNewlines)
            rawTitle = dist.isEmpty ? tag : "\(tag) - \(dist)"
        }

        let bodyParts = [streetName, hudStatus]
            .map { toPureAscii($0) }
            .filter { !$0.isEmpty }

        return (toPureAscii(rawTitle), bodyParts.joined(separator: " | "))
    }

    private static func directionTag(for maneuver: TurnManeuver) -> String {
        switch maneuver {
        case .turnLeft: return "<<< TURN LEFT"
        case .turnRight: return ">>> TURN RIGHT"
        case .slightLeft: return "<\\ SLIGHT LEFT"
        case .slightRight: return "//> SLIGHT RIGHT"
        case .sharpLeft: return "<<! SHARP LEFT"
        case .sharpRight: return "!>> SHARP RIGHT"
        case .keepLeft: return "<- KEEP LEFT"
        case .keepRight: return "-> KEEP RIGHT"
        case .forkLeft: return "<Y FORK LEFT"
        case .forkRight: return "Y> FORK RIGHT"
        case .uTurn: return "[U] U-TURN"
        case .roundabout: return "(O) ROUNDABOUT"
        case .arrive: return "[FIN] ARRIVE"
        case .straight: return "^^^ STRAIGHT"
        }
    }
}
