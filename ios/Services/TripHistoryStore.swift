import Combine
import Foundation
import os

struct TripRecord: Codable, Identifiable, Equatable {
    let id: String
    var title: String
    let modeLabel: String
    let startTimeMs: Int64
    let endTimeMs: Int64
    let distanceMeters: Double
    let durationSeconds: Int64
    let movingSeconds: Int64
    let avgSpeedKmh: Double
    let maxSpeedKmh: Int
    let climbMeters: Int
    let descentMeters: Int
    let maxElevationM: Double
    let minElevationM: Double
    let maxGradientPct: Int
    let points: [RecordedTrackPoint]
}

struct KmSplit: Identifiable, Equatable {
    var id: Int { kmIndex }
    let kmIndex: Int
    let distanceMeters: Double
    let durationSeconds: Int64
    let avgSpeedKmh: Double
    let climbMeters: Int
}

struct TripBadge: Identifiable, Equatable {
    var id: String { title }
    let icon: String
    let title: String
    let value: String
    let subtitle: String
    let accentColorHex: String
}

/// Local JSON persistence for completed trips, per-km splits, and badges matching Android's `TripHistoryManager`.
final class TripHistoryStore: ObservableObject {
    static let fileName = "trip_history_v1.json"
    static let maxTrips = 30

    @Published private(set) var trips: [TripRecord] = []

    private static let logger = Logger(subsystem: "com.navil.app", category: "TripHistoryStore")

    private let fileURL: URL
    private let lock = NSLock()
    private var loadFailed = false

    init(fileURL: URL? = nil) {
        if let fileURL {
            self.fileURL = fileURL
        } else {
            let dir = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first
                ?? URL(fileURLWithPath: NSTemporaryDirectory(), isDirectory: true)
            self.fileURL = dir.appendingPathComponent(Self.fileName)
        }
        self.trips = loadTrips()
    }

    func saveTrip(_ record: TripRecord) {
        lock.lock()
        var list = loadTripsLocked()
        list.removeAll { $0.id == record.id }
        list.insert(record, at: 0)
        if list.count > Self.maxTrips {
            list = Array(list.prefix(Self.maxTrips))
        }
        persistLocked(list)
        lock.unlock()
        updatePublished(list)
    }

    func updateTitle(tripId: String, newTitle: String) {
        let clean = newTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        lock.lock()
        var list = loadTripsLocked()
        for i in list.indices where list[i].id == tripId {
            list[i].title = clean
        }
        persistLocked(list)
        lock.unlock()
        updatePublished(list)
    }

    func deleteTrip(tripId: String) {
        lock.lock()
        let list = loadTripsLocked().filter { $0.id != tripId }
        persistLocked(list)
        lock.unlock()
        updatePublished(list)
    }

    func loadTrips() -> [TripRecord] {
        lock.lock()
        defer { lock.unlock() }
        return loadTripsLocked()
    }

    func getTripById(_ tripId: String) -> TripRecord? {
        loadTrips().first { $0.id == tripId }
    }

    private func updatePublished(_ list: [TripRecord]) {
        if Thread.isMainThread {
            self.trips = list
        } else {
            DispatchQueue.main.async { [weak self] in
                self?.trips = list
            }
        }
    }

    private func loadTripsLocked() -> [TripRecord] {
        guard FileManager.default.fileExists(atPath: fileURL.path) else {
            loadFailed = false
            return []
        }
        do {
            let raw = try String(contentsOf: fileURL, encoding: .utf8)
            loadFailed = false
            return Self.parseTripsJson(raw)
        } catch {
            loadFailed = true
            Self.logger.error("Failed to read trip history: \(error.localizedDescription, privacy: .public)")
            return []
        }
    }

    private func persistLocked(_ list: [TripRecord]) {
        guard !loadFailed else {
            Self.logger.warning("Skipping trip history persist to avoid overwriting unreadable file")
            return
        }
        guard let payload = Self.encodeTripsJson(list) else {
            Self.logger.error("Failed to encode trip history JSON")
            return
        }
        let tmp = fileURL.appendingPathExtension("tmp")
        do {
            try payload.write(to: tmp, atomically: true, encoding: .utf8)
            if FileManager.default.fileExists(atPath: fileURL.path) {
                try FileManager.default.removeItem(at: fileURL)
            }
            try FileManager.default.moveItem(at: tmp, to: fileURL)
        } catch {
            Self.logger.error("Atomic trip history write failed: \(error.localizedDescription, privacy: .public)")
            do {
                try payload.write(to: fileURL, atomically: true, encoding: .utf8)
            } catch {
                Self.logger.error("Fallback trip history write failed: \(error.localizedDescription, privacy: .public)")
            }
            try? FileManager.default.removeItem(at: tmp)
        }
    }

    static func downsamplePoints(_ points: [RecordedTrackPoint], maxPoints: Int = 360) -> [RecordedTrackPoint] {
        guard maxPoints > 0, !points.isEmpty else { return [] }
        if points.count <= maxPoints { return points }
        if maxPoints == 1 { return [points[0]] }
        var out: [RecordedTrackPoint] = []
        out.reserveCapacity(maxPoints)
        let step = Double(points.count - 1) / Double(maxPoints - 1)
        for i in 0..<maxPoints {
            let idx = min(max(0, Int((Double(i) * step).rounded())), points.count - 1)
            out.append(points[idx])
        }
        return out
    }

    static func computeCumulativeMeters(_ points: [RecordedTrackPoint]) -> [Double] {
        guard !points.isEmpty else { return [] }
        var cum = Array(repeating: 0.0, count: points.count)
        var acc = 0.0
        for i in 1..<points.count {
            let prev = points[i - 1]
            let curr = points[i]
            acc += TripRecorder.haversineMeters(lat1: prev.lat, lon1: prev.lon, lat2: curr.lat, lon2: curr.lon)
            cum[i] = acc
        }
        return cum
    }

    static func computeKmSplits(for record: TripRecord) -> [KmSplit] {
        let pts = record.points
        guard pts.count >= 2 else { return [] }
        var splits: [KmSplit] = []
        var kmIdx = 1
        var segDist = 0.0
        var segClimb = 0.0
        var segStartTime = pts[0].timestampMs
        var lastEle = pts[0].eleM

        for i in 1..<pts.count {
            let d = TripRecorder.haversineMeters(
                lat1: pts[i - 1].lat,
                lon1: pts[i - 1].lon,
                lat2: pts[i].lat,
                lon2: pts[i].lon
            )
            segDist += d
            let ele = pts[i].eleM
            if ele.isFinite && lastEle.isFinite {
                let diff = ele - lastEle
                if diff >= 1.5 && diff <= 45.0 { segClimb += diff }
            }
            if ele.isFinite { lastEle = ele }

            if segDist >= 1000.0 || i == pts.count - 1 {
                if segDist >= 80.0 || splits.isEmpty {
                    let dtSec = max(1, (pts[i].timestampMs - segStartTime) / 1000)
                    let spd = min(max(0.0, (segDist / 1000.0) / (Double(dtSec) / 3600.0)), 220.0)
                    splits.append(
                        KmSplit(
                            kmIndex: kmIdx,
                            distanceMeters: segDist,
                            durationSeconds: dtSec,
                            avgSpeedKmh: spd,
                            climbMeters: Int(segClimb.rounded())
                        )
                    )
                    kmIdx += 1
                }
                segDist = 0.0
                segClimb = 0.0
                segStartTime = pts[i].timestampMs
            }
        }
        return splits
    }

    static func computeBadges(for record: TripRecord) -> [TripBadge] {
        var badges: [TripBadge] = []
        if record.maxElevationM > 50.0 {
            badges.append(
                TripBadge(
                    icon: "⛰",
                    title: "Highest Peak",
                    value: "\(Int(record.maxElevationM.rounded())) m",
                    subtitle: "Range \(Int(record.minElevationM.rounded()))–\(Int(record.maxElevationM.rounded())) m",
                    accentColorHex: "#FF7043"
                )
            )
        }
        badges.append(
            TripBadge(
                icon: "⚡",
                title: "Top Speed",
                value: "\(record.maxSpeedKmh) km/h",
                subtitle: String(format: "Avg %.1f km/h", locale: Locale(identifier: "en_US_POSIX"), record.avgSpeedKmh),
                accentColorHex: "#00E5FF"
            )
        )
        if record.climbMeters > 10 || record.maxGradientPct > 2 {
            let gradLabel = record.maxGradientPct > 0 ? "\(record.maxGradientPct)% max" : "+\(record.climbMeters) m"
            badges.append(
                TripBadge(
                    icon: "↗",
                    title: "Steepest Climb",
                    value: gradLabel,
                    subtitle: "Climb +\(record.climbMeters) m • Descent -\(record.descentMeters) m",
                    accentColorHex: "#FFB300"
                )
            )
        }
        let efficiencyPct: Int64 = record.durationSeconds > 0
            ? min(max(1, (record.movingSeconds * 100) / record.durationSeconds), 100)
            : 100
        badges.append(
            TripBadge(
                icon: "⏱",
                title: "Moving Efficiency",
                value: "\(efficiencyPct)%",
                subtitle: "Moving \(formatCompactDuration(record.movingSeconds)) of \(formatCompactDuration(record.durationSeconds))",
                accentColorHex: "#00E676"
            )
        )
        return badges
    }

    static func formatCompactDuration(_ seconds: Int64) -> String {
        let s = max(0, seconds)
        let h = s / 3600
        let m = (s % 3600) / 60
        let sec = s % 60
        if h > 0 {
            return String(format: "%lldh %02lldm", locale: Locale(identifier: "en_US_POSIX"), h, m)
        }
        if m > 0 {
            return String(format: "%lldm %02llds", locale: Locale(identifier: "en_US_POSIX"), m, sec)
        }
        return "\(sec)s"
    }

    /// Encodes trips using Android's exact compact JSON keys (`distM`, `durSec`, `points: [{a,o,e,t,s}]`).
    static func encodeTripsJson(_ list: [TripRecord]) -> String? {
        let arr: [[String: Any]] = list.map { rec in
            let pts: [[String: Any]] = rec.points.map { p in
                var po: [String: Any] = [
                    "a": p.lat,
                    "o": p.lon,
                    "t": p.timestampMs,
                    "s": Double(p.speedKmh)
                ]
                if p.eleM.isFinite {
                    po["e"] = p.eleM
                }
                return po
            }
            return [
                "id": rec.id,
                "title": rec.title,
                "mode": rec.modeLabel,
                "startMs": rec.startTimeMs,
                "endMs": rec.endTimeMs,
                "distM": rec.distanceMeters,
                "durSec": rec.durationSeconds,
                "movSec": rec.movingSeconds,
                "avgKmh": rec.avgSpeedKmh,
                "maxKmh": rec.maxSpeedKmh,
                "climbM": rec.climbMeters,
                "descentM": rec.descentMeters,
                "maxEle": rec.maxElevationM,
                "minEle": rec.minElevationM,
                "maxGrad": rec.maxGradientPct,
                "points": pts
            ]
        }
        guard let data = try? JSONSerialization.data(withJSONObject: arr) else { return nil }
        return String(data: data, encoding: .utf8)
    }

    static func parseTripsJson(_ raw: String) -> [TripRecord] {
        guard !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let data = raw.data(using: .utf8),
              let arr = (try? JSONSerialization.jsonObject(with: data)) as? [[String: Any]] else {
            return []
        }
        var out: [TripRecord] = []
        for (i, obj) in arr.enumerated() {
            let ptsArr = (obj["points"] as? [[String: Any]]) ?? []
            var pts: [RecordedTrackPoint] = []
            for p in ptsArr {
                guard let lat = numberDouble(p["a"]), let lon = numberDouble(p["o"]),
                      lat.isFinite, lon.isFinite else { continue }
                let ele = numberDouble(p["e"]) ?? .nan
                let t = numberInt64(p["t"]) ?? 0
                let s = Float(numberDouble(p["s"]) ?? 0)
                pts.append(RecordedTrackPoint(lat: lat, lon: lon, eleM: ele, timestampMs: t, speedKmh: s))
            }
            guard pts.count >= 2 else { continue }
            out.append(
                TripRecord(
                    id: (obj["id"] as? String) ?? "trip_\(i)",
                    title: (obj["title"] as? String) ?? "Trip",
                    modeLabel: (obj["mode"] as? String) ?? "Navigation",
                    startTimeMs: numberInt64(obj["startMs"]) ?? 0,
                    endTimeMs: numberInt64(obj["endMs"]) ?? 0,
                    distanceMeters: numberDouble(obj["distM"]) ?? 0,
                    durationSeconds: numberInt64(obj["durSec"]) ?? 0,
                    movingSeconds: numberInt64(obj["movSec"]) ?? 0,
                    avgSpeedKmh: numberDouble(obj["avgKmh"]) ?? 0,
                    maxSpeedKmh: numberInt(obj["maxKmh"]) ?? 0,
                    climbMeters: numberInt(obj["climbM"]) ?? 0,
                    descentMeters: numberInt(obj["descentM"]) ?? 0,
                    maxElevationM: numberDouble(obj["maxEle"]) ?? 0,
                    minElevationM: numberDouble(obj["minEle"]) ?? 0,
                    maxGradientPct: numberInt(obj["maxGrad"]) ?? 0,
                    points: pts
                )
            )
        }
        return out
    }

    private static func numberDouble(_ value: Any?) -> Double? {
        if let n = value as? NSNumber { return n.doubleValue }
        return value as? Double
    }

    private static func numberInt64(_ value: Any?) -> Int64? {
        if let n = value as? NSNumber { return n.int64Value }
        return value as? Int64
    }

    private static func numberInt(_ value: Any?) -> Int? {
        if let n = value as? NSNumber { return n.intValue }
        return value as? Int
    }
}
