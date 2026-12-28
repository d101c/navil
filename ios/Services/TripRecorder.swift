import CoreLocation
import Foundation

struct RecordedTrackPoint: Codable, Equatable {
    let lat: Double
    let lon: Double
    let eleM: Double
    let timestampMs: Int64
    let speedKmh: Float

    init(lat: Double, lon: Double, eleM: Double = .nan, timestampMs: Int64, speedKmh: Float = 0) {
        self.lat = lat
        self.lon = lon
        self.eleM = eleM
        self.timestampMs = timestampMs
        self.speedKmh = speedKmh
    }
}

struct TripSummary: Equatable {
    let pointCount: Int
    let distanceMeters: Double
    let durationSeconds: Int64
    let maxSpeedKmh: Int
    let climbMeters: Int
}

/// Thread-safe trip recorder matching Android's `TripRecorder` with GPX 1.1 export.
final class TripRecorder {
    static let shared = TripRecorder()

    static let minSegmentDistanceM = 8.0
    static let minClimbDeltaM = 2.0
    static let maxClimbDeltaM = 45.0
    static let minGradientDistM = 15.0
    static let maxGradientPct = 45.0
    static let minMovingSpeedKmh: Float = 1.5
    static let maxTickGapMs: Int64 = 15_000
    private static let earthRadiusM = 6_371_000.0

    private let lock = NSLock()
    private var points: [RecordedTrackPoint] = []
    private var _isRecording = false
    private var startTimeMs: Int64 = 0
    private var lastTickMs: Int64 = 0
    private var movingMs: Int64 = 0
    private var totalDistM: Double = 0
    private var maxSpeedKmh: Int = 0
    private var totalClimbM: Double = 0
    private var totalDescentM: Double = 0
    private var maxEleM: Double = .nan
    private var minEleM: Double = .nan
    private var maxGradientPct: Double = 0
    private var lastRefEleM: Double = .nan

    var isRecording: Bool {
        lock.lock()
        defer { lock.unlock() }
        return _isRecording
    }

    init() {}

    static func nowMs() -> Int64 {
        Int64((Date().timeIntervalSince1970 * 1000.0).rounded())
    }

    func start(nowMs: Int64 = TripRecorder.nowMs()) {
        lock.lock()
        defer { lock.unlock() }
        points.removeAll()
        totalDistM = 0
        maxSpeedKmh = 0
        totalClimbM = 0
        totalDescentM = 0
        maxEleM = .nan
        minEleM = .nan
        maxGradientPct = 0
        lastRefEleM = .nan
        startTimeMs = nowMs
        lastTickMs = nowMs
        movingMs = 0
        _isRecording = true
    }

    @discardableResult
    func stop(nowMs: Int64 = TripRecorder.nowMs()) -> TripSummary {
        lock.lock()
        defer { lock.unlock() }
        _isRecording = false
        return getSummaryLocked(nowMs: nowMs)
    }

    func onLocation(_ location: CLLocation, timestampMs: Int64 = TripRecorder.nowMs()) {
        guard isRecording else { return }
        let speedKmhF: Float = location.speed >= 0 ? Float(location.speed * 3.6) : 0
        let rawAlt = location.verticalAccuracy >= 0 ? location.altitude : Double.nan
        let ele = (rawAlt.isFinite && rawAlt != 0.0) ? rawAlt : Double.nan
        onPoint(
            lat: location.coordinate.latitude,
            lon: location.coordinate.longitude,
            eleM: ele,
            speedKmh: speedKmhF,
            timestampMs: timestampMs
        )
    }

    func onPoint(
        lat: Double,
        lon: Double,
        eleM: Double = .nan,
        speedKmh: Float = 0,
        timestampMs: Int64 = TripRecorder.nowMs()
    ) {
        guard lat.isFinite, lon.isFinite else { return }
        let speedKmhF: Float = speedKmh.isFinite ? max(0, speedKmh) : 0
        let speedInt = Int(speedKmhF.rounded())
        let ele = eleM.isFinite ? eleM : Double.nan

        lock.lock()
        defer { lock.unlock() }
        guard _isRecording else { return }

        if speedInt > maxSpeedKmh { maxSpeedKmh = speedInt }
        let dtMs = min(max(0, timestampMs - lastTickMs), Self.maxTickGapMs)
        lastTickMs = timestampMs
        if speedKmhF >= Self.minMovingSpeedKmh {
            movingMs += dtMs
        }

        let prev = points.last
        var segDist = 0.0
        if let prev {
            segDist = Self.haversineMeters(lat1: prev.lat, lon1: prev.lon, lat2: lat, lon2: lon)
            if segDist < Self.minSegmentDistanceM { return }
            totalDistM += segDist
            if speedKmhF < Self.minMovingSpeedKmh {
                let segDt = min(max(1_000, timestampMs - prev.timestampMs), Self.maxTickGapMs)
                movingMs += segDt
            }
        }

        if !ele.isNaN {
            if maxEleM.isNaN || ele > maxEleM { maxEleM = ele }
            if minEleM.isNaN || ele < minEleM { minEleM = ele }
            if lastRefEleM.isNaN {
                lastRefEleM = ele
            } else {
                let diff = ele - lastRefEleM
                if diff >= Self.minClimbDeltaM && diff <= Self.maxClimbDeltaM {
                    totalClimbM += diff
                    if segDist >= Self.minGradientDistM {
                        let grad = (diff / segDist) * 100.0
                        if grad >= 0 && grad <= Self.maxGradientPct && grad > maxGradientPct {
                            maxGradientPct = grad
                        }
                    }
                    lastRefEleM = ele
                } else if diff <= -Self.minClimbDeltaM && diff >= -Self.maxClimbDeltaM {
                    totalDescentM += -diff
                    lastRefEleM = ele
                } else if abs(diff) > Self.maxClimbDeltaM {
                    // Reset baseline on large altitude jump to avoid inflating climb totals.
                    lastRefEleM = ele
                }
            }
        }

        let effectiveSpeed: Float
        if speedKmhF > 0.2 {
            effectiveSpeed = speedKmhF
        } else if let prev, segDist > 0 {
            let segSec = max(1.0, Double(timestampMs - prev.timestampMs) / 1000.0)
            effectiveSpeed = min(max(0, Float((segDist / segSec) * 3.6)), 180)
        } else {
            effectiveSpeed = 0
        }

        points.append(
            RecordedTrackPoint(
                lat: lat,
                lon: lon,
                eleM: ele,
                timestampMs: timestampMs,
                speedKmh: effectiveSpeed
            )
        )
    }

    func getSummary(nowMs: Int64 = TripRecorder.nowMs()) -> TripSummary {
        lock.lock()
        defer { lock.unlock() }
        return getSummaryLocked(nowMs: nowMs)
    }

    func buildTripRecord(
        title: String,
        modeLabel: String,
        endTimeMs: Int64 = TripRecorder.nowMs()
    ) -> TripRecord? {
        lock.lock()
        defer { lock.unlock() }
        guard points.count >= 2 else { return nil }
        let startMs = startTimeMs > 0 ? startTimeMs : points[0].timestampMs
        let durSec = max(1, (endTimeMs - startMs) / 1000)
        let movSec = min(max(1, movingMs / 1000), durSec)
        let avgKmh = movSec > 0 ? (totalDistM / 1000.0) / (Double(movSec) / 3600.0) : 0.0
        let snapshot = TripHistoryStore.downsamplePoints(points, maxPoints: 360)
        let trimmedTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedMode = modeLabel.trimmingCharacters(in: .whitespacesAndNewlines)
        return TripRecord(
            id: "trip_\(startMs)",
            title: trimmedTitle.isEmpty ? "Navil Trip" : trimmedTitle,
            modeLabel: trimmedMode.isEmpty ? "Navigation" : trimmedMode,
            startTimeMs: startMs,
            endTimeMs: endTimeMs,
            distanceMeters: totalDistM,
            durationSeconds: durSec,
            movingSeconds: movSec,
            avgSpeedKmh: min(max(0.0, avgKmh), 220.0),
            maxSpeedKmh: max(maxSpeedKmh, Int(avgKmh.rounded())),
            climbMeters: Int(totalClimbM.rounded()),
            descentMeters: Int(totalDescentM.rounded()),
            maxElevationM: maxEleM.isNaN ? 0.0 : maxEleM,
            minElevationM: minEleM.isNaN ? 0.0 : minEleM,
            maxGradientPct: min(max(0, Int(maxGradientPct.rounded())), Int(Self.maxGradientPct)),
            points: snapshot
        )
    }

    func exportRecordedGpx(title: String) -> String? {
        lock.lock()
        let snapshot = points
        lock.unlock()
        return Self.exportPointsToGpx(snapshot, title: title)
    }

    static func exportPointsToGpx(_ snapshot: [RecordedTrackPoint], title: String) -> String? {
        guard snapshot.count >= 2 else { return nil }
        let iso = ISO8601DateFormatter()
        iso.formatOptions = [.withInternetDateTime]
        iso.timeZone = TimeZone(secondsFromGMT: 0)

        let rawTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let safeTitle = escapeXml(rawTitle.isEmpty ? "Trip Recording" : rawTitle)
        var lines: [String] = [
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>",
            "<gpx version=\"1.1\" creator=\"Navil iOS\" xmlns=\"http://www.topografix.com/GPX/1/1\">",
            "  <metadata><name>\(safeTitle)</name></metadata>",
            "  <trk>",
            "    <name>\(safeTitle)</name>",
            "    <trkseg>"
        ]
        for p in snapshot {
            var line = String(format: "      <trkpt lat=\"%.6f\" lon=\"%.6f\">", locale: Locale(identifier: "en_US_POSIX"), p.lat, p.lon)
            if p.eleM.isFinite {
                line += String(format: "<ele>%.1f</ele>", locale: Locale(identifier: "en_US_POSIX"), p.eleM)
            }
            let date = Date(timeIntervalSince1970: Double(p.timestampMs) / 1000.0)
            line += "<time>\(iso.string(from: date))</time></trkpt>"
            lines.append(line)
        }
        lines.append("    </trkseg>")
        lines.append("  </trk>")
        lines.append("</gpx>")
        return lines.joined(separator: "\n") + "\n"
    }

    private func getSummaryLocked(nowMs: Int64) -> TripSummary {
        let durSec: Int64 = startTimeMs > 0 ? max(0, (nowMs - startTimeMs) / 1000) : 0
        return TripSummary(
            pointCount: points.count,
            distanceMeters: totalDistM,
            durationSeconds: durSec,
            maxSpeedKmh: maxSpeedKmh,
            climbMeters: Int(totalClimbM.rounded())
        )
    }

    private static func escapeXml(_ value: String) -> String {
        value
            .replacingOccurrences(of: "&", with: "&amp;")
            .replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;")
            .replacingOccurrences(of: "\"", with: "&quot;")
            .replacingOccurrences(of: "'", with: "&apos;")
    }

    static func haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double) -> Double {
        let dLat = (lat2 - lat1) * .pi / 180.0
        let dLon = (lon2 - lon1) * .pi / 180.0
        let rLat1 = lat1 * .pi / 180.0
        let rLat2 = lat2 * .pi / 180.0
        let sinLat = sin(dLat / 2.0)
        let sinLon = sin(dLon / 2.0)
        let h = sinLat * sinLat + cos(rLat1) * cos(rLat2) * sinLon * sinLon
        return 2.0 * earthRadiusM * asin(sqrt(min(max(h, 0.0), 1.0)))
    }
}
