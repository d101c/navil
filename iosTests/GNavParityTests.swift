import CoreLocation
import XCTest
@testable import Navil

final class GNavParityTests: XCTestCase {

    func testAllTurnManeuverVelaKeysMatchContract() {
        let expected: [(TurnManeuver, String)] = [
            (.straight, "STRAIGHT"),
            (.turnLeft, "TURN_LEFT"),
            (.turnRight, "TURN_RIGHT"),
            (.slightLeft, "SLIGHT_LEFT"),
            (.slightRight, "SLIGHT_RIGHT"),
            (.sharpLeft, "SHARP_LEFT"),
            (.sharpRight, "SHARP_RIGHT"),
            (.keepLeft, "KEEP_LEFT"),
            (.keepRight, "KEEP_RIGHT"),
            (.forkLeft, "FORK_LEFT"),
            (.forkRight, "FORK_RIGHT"),
            (.uTurn, "U_TURN"),
            (.roundabout, "ROUNDABOUT"),
            (.arrive, "ARRIVE")
        ]
        XCTAssertEqual(TurnManeuver.allCases.count, expected.count)
        for (maneuver, key) in expected {
            XCTAssertEqual(maneuver.velaKey, key)
        }
    }

    func testValhallaAndOsrmExtendedManeuverMappingAndRoundaboutExit() throws {
        XCTAssertEqual(ValhallaRouter.turn(for: 10), .turnRight)
        XCTAssertEqual(ValhallaRouter.turn(for: 11), .sharpRight)
        XCTAssertEqual(ValhallaRouter.turn(for: 14), .sharpLeft)
        XCTAssertEqual(ValhallaRouter.turn(for: 15), .turnLeft)
        XCTAssertEqual(ValhallaRouter.turn(for: 18), .forkRight)
        XCTAssertEqual(ValhallaRouter.turn(for: 19), .forkLeft)
        XCTAssertEqual(ValhallaRouter.turn(for: 20), .forkRight)
        XCTAssertEqual(ValhallaRouter.turn(for: 21), .forkLeft)
        XCTAssertEqual(ValhallaRouter.turn(for: 23), .keepRight)
        XCTAssertEqual(ValhallaRouter.turn(for: 24), .keepLeft)
        XCTAssertEqual(ValhallaRouter.turn(for: 26), .roundabout)
        XCTAssertEqual(ValhallaRouter.turn(for: 27), .roundabout)

        XCTAssertEqual(OsrmRouter.turn(type: "roundabout", modifier: "right"), .roundabout)
        XCTAssertEqual(OsrmRouter.turn(type: "rotary", modifier: nil), .roundabout)
        XCTAssertEqual(OsrmRouter.turn(type: "fork", modifier: "left"), .forkLeft)
        XCTAssertEqual(OsrmRouter.turn(type: "fork", modifier: "right"), .forkRight)
        XCTAssertEqual(OsrmRouter.turn(type: "turn", modifier: "sharp left"), .sharpLeft)
        XCTAssertEqual(OsrmRouter.turn(type: "turn", modifier: "sharp right"), .sharpRight)
        XCTAssertEqual(OsrmRouter.turn(type: "merge", modifier: "left"), .keepLeft)
        XCTAssertEqual(OsrmRouter.turn(type: "off ramp", modifier: "right"), .keepRight)

        let osrmJson = Data("""
        {
          "routes": [
            {
              "distance": 500,
              "duration": 60,
              "geometry": { "coordinates": [[107.6191, -6.9175], [107.6220, -6.9150]] },
              "legs": [
                {
                  "steps": [
                    {
                      "name": "Jl. Braga",
                      "distance": 500,
                      "maneuver": {
                        "location": [107.6191, -6.9175],
                        "type": "roundabout",
                        "modifier": "right",
                        "exit": 2
                      }
                    }
                  ]
                }
              ]
            }
          ]
        }
        """.utf8)
        let osrmRoute = try OsrmRouter.parseResponse(osrmJson, destinationName: "Dest")
        XCTAssertEqual(osrmRoute.steps.first?.maneuver, .roundabout)
        XCTAssertEqual(osrmRoute.steps.first?.roundaboutExit, 2)

        let valhallaShape = encodePolyline6([
            CLLocationCoordinate2D(latitude: -6.917500, longitude: 107.619100),
            CLLocationCoordinate2D(latitude: -6.915000, longitude: 107.619100)
        ])
        let valhallaPayload: [String: Any] = [
            "trip": [
                "summary": ["length": 0.6, "time": 90.0],
                "legs": [
                    [
                        "shape": valhallaShape,
                        "maneuvers": [
                            [
                                "type": 26,
                                "length": 0.6,
                                "begin_shape_index": 0,
                                "street_names": ["Simpang Dago"],
                                "roundabout_exit_count": 3
                            ]
                        ]
                    ]
                ]
            ]
        ]
        let valhallaJson = try JSONSerialization.data(withJSONObject: valhallaPayload)
        let valhallaRoute = try ValhallaRouter.parseResponse(valhallaJson, destinationName: "Dest")
        XCTAssertEqual(valhallaRoute.steps.first?.maneuver, .roundabout)
        XCTAssertEqual(valhallaRoute.steps.first?.roundaboutExit, 3)
    }

    private func encodePolyline6(_ coords: [CLLocationCoordinate2D]) -> String {
        var out = ""
        var prevLat = 0
        var prevLon = 0
        func appendValue(_ delta: Int) {
            var v = delta < 0 ? ~(delta << 1) : (delta << 1)
            while v >= 0x20 {
                let charCode = (0x20 | (v & 0x1f)) + 63
                out.unicodeScalars.append(UnicodeScalar(charCode)!)
                v >>= 5
            }
            out.unicodeScalars.append(UnicodeScalar(v + 63)!)
        }
        for coord in coords {
            let lat = Int((coord.latitude * 1e6).rounded())
            let lon = Int((coord.longitude * 1e6).rounded())
            appendValue(lat - prevLat)
            appendValue(lon - prevLon)
            prevLat = lat
            prevLon = lon
        }
        return out
    }

    @MainActor
    func testStreamerExtendedPayloadsAndCommandExtraction() {
        let withExtras = MiBandNavStreamer.buildVectorPayload(
            speedKmh: 45,
            distance: "120 m",
            street: "Simpang Dago",
            maneuver: "ROUNDABOUT",
            vibrate: false,
            roundaboutExit: 2,
            nextManeuver: "FORK_LEFT",
            nextDistance: "350 m",
            phoneBat: 84,
            gpsOk: true,
            ttsMuted: true
        )
        XCTAssertEqual(withExtras["roundaboutExit"] as? Int, 2)
        XCTAssertEqual(withExtras["nextManeuver"] as? String, "FORK_LEFT")
        XCTAssertEqual(withExtras["nextDistance"] as? String, "350 m")
        XCTAssertEqual(withExtras["phoneBat"] as? Int, 84)
        XCTAssertEqual(withExtras["gpsOk"] as? Bool, true)
        XCTAssertEqual(withExtras["ttsMuted"] as? Bool, true)

        let withoutRoundabout = MiBandNavStreamer.buildVectorPayload(
            speedKmh: 30,
            distance: "50 m",
            street: "Jl. Braga",
            maneuver: "TURN_LEFT",
            vibrate: false,
            roundaboutExit: 0,
            phoneBat: -1,
            gpsOk: false,
            ttsMuted: false
        )
        XCTAssertNil(withoutRoundabout["roundaboutExit"])
        XCTAssertNil(withoutRoundabout["nextManeuver"])
        XCTAssertNil(withoutRoundabout["nextDistance"])
        XCTAssertEqual(withoutRoundabout["phoneBat"] as? Int, -1)
        XCTAssertEqual(withoutRoundabout["gpsOk"] as? Bool, false)
        XCTAssertEqual(withoutRoundabout["ttsMuted"] as? Bool, false)

        let idle = MiBandNavStreamer.buildIdlePayload(phoneBat: 72, gpsOk: true)
        XCTAssertEqual(idle["type"] as? String, "idle")
        XCTAssertEqual(idle["phoneBat"] as? Int, 72)
        XCTAssertEqual(idle["gpsOk"] as? Bool, true)

        let call = MiBandNavStreamer.buildCallPayload(state: "ringing", caller: "Alice", app: "Phone")
        XCTAssertEqual(call["type"] as? String, "call")
        XCTAssertEqual(call["state"] as? String, "ringing")
        XCTAssertEqual(call["caller"] as? String, "Alice")
        XCTAssertEqual(call["app"] as? String, "Phone")

        let sigA = MiBandNavStreamer.dedupSignature(
            speedKmh: 40, distance: "100 m", street: "A", maneuver: "STRAIGHT",
            orientation: "portrait", statusText: "", progress: 10, sleep: false, offRoute: false,
            phoneBat: 80, gpsOk: true, ttsMuted: false
        )
        let sigB = MiBandNavStreamer.dedupSignature(
            speedKmh: 40, distance: "100 m", street: "A", maneuver: "STRAIGHT",
            orientation: "portrait", statusText: "", progress: 10, sleep: false, offRoute: false,
            phoneBat: 79, gpsOk: true, ttsMuted: false
        )
        XCTAssertNotEqual(sigA, sigB)

        let cmdData = Data(#"{"type":"cmd","action":"toggle_tts_mute"}"#.utf8)
        XCTAssertEqual(MiBandNavStreamer.extractBandCommandAction(from: cmdData), "toggle_tts_mute")
        XCTAssertNil(MiBandNavStreamer.extractBandCommandAction(from: Data(#"{"type":"ping"}"#.utf8)))
    }

    func testTripRecorderAndGpxExport() {
        let recorder = TripRecorder()
        let t0: Int64 = 1_700_000_000_000
        recorder.start(nowMs: t0)
        recorder.onPoint(lat: -6.91750, lon: 107.61910, eleM: 700, speedKmh: 36, timestampMs: t0)
        // Too close (< 8m), should be ignored.
        recorder.onPoint(lat: -6.91751, lon: 107.61910, eleM: 700, speedKmh: 36, timestampMs: t0 + 1_000)
        // ~1.1 km north, +30 m climb.
        recorder.onPoint(lat: -6.90750, lon: 107.61910, eleM: 730, speedKmh: 42, timestampMs: t0 + 100_000)
        let summary = recorder.stop(nowMs: t0 + 100_000)

        XCTAssertEqual(summary.pointCount, 2)
        XCTAssertGreaterThan(summary.distanceMeters, 1000)
        XCTAssertEqual(summary.maxSpeedKmh, 42)
        XCTAssertEqual(summary.climbMeters, 30)

        let record = recorder.buildTripRecord(title: "Morning & Ride", modeLabel: "Motor", endTimeMs: t0 + 100_000)
        XCTAssertNotNil(record)
        XCTAssertEqual(record?.title, "Morning & Ride")
        XCTAssertEqual(record?.modeLabel, "Motor")

        let gpx = recorder.exportRecordedGpx(title: "Morning & Ride") ?? ""
        XCTAssertTrue(gpx.contains("<gpx version=\"1.1\" creator=\"Navil iOS\""))
        XCTAssertTrue(gpx.contains("<name>Morning &amp; Ride</name>"))
        XCTAssertTrue(gpx.contains("<ele>730.0</ele>"))
        XCTAssertTrue(gpx.contains("<trkpt lat=\"-6.917500\" lon=\"107.619100\">"))
    }

    func testTripHistoryStoreRoundTripSplitsAndBadges() {
        let tmpURL = FileManager.default.temporaryDirectory
            .appendingPathComponent("navil_test_trips_\(UUID().uuidString).json")
        defer { try? FileManager.default.removeItem(at: tmpURL) }

        let store = TripHistoryStore(fileURL: tmpURL)
        let t0: Int64 = 1_700_000_000_000
        let pts = [
            RecordedTrackPoint(lat: -6.9175, lon: 107.6191, eleM: 700, timestampMs: t0, speedKmh: 30),
            RecordedTrackPoint(lat: -6.9075, lon: 107.6191, eleM: 725, timestampMs: t0 + 120_000, speedKmh: 35),
            RecordedTrackPoint(lat: -6.8975, lon: 107.6191, eleM: 740, timestampMs: t0 + 240_000, speedKmh: 40)
        ]
        let record = TripRecord(
            id: "trip_\(t0)",
            title: "Bandung Loop",
            modeLabel: "Motor",
            startTimeMs: t0,
            endTimeMs: t0 + 240_000,
            distanceMeters: 2224,
            durationSeconds: 240,
            movingSeconds: 220,
            avgSpeedKmh: 36.4,
            maxSpeedKmh: 48,
            climbMeters: 40,
            descentMeters: 5,
            maxElevationM: 740,
            minElevationM: 700,
            maxGradientPct: 6,
            points: pts
        )

        store.saveTrip(record)
        let loaded = store.getTripById(record.id)
        XCTAssertEqual(loaded, record)

        store.updateTitle(tripId: record.id, newTitle: "Renamed Loop")
        XCTAssertEqual(store.getTripById(record.id)?.title, "Renamed Loop")

        let splits = TripHistoryStore.computeKmSplits(for: record)
        XCTAssertGreaterThanOrEqual(splits.count, 2)
        XCTAssertEqual(splits[0].kmIndex, 1)

        let badges = TripHistoryStore.computeBadges(for: record)
        XCTAssertTrue(badges.contains { $0.title == "Highest Peak" })
        XCTAssertTrue(badges.contains { $0.title == "Top Speed" })
        XCTAssertTrue(badges.contains { $0.title == "Steepest Climb" })
        XCTAssertTrue(badges.contains { $0.title == "Moving Efficiency" })

        XCTAssertEqual(TripHistoryStore.formatCompactDuration(45), "45s")
        XCTAssertEqual(TripHistoryStore.formatCompactDuration(125), "2m 05s")
        XCTAssertEqual(TripHistoryStore.formatCompactDuration(3665), "1h 01m")

        store.deleteTrip(tripId: record.id)
        XCTAssertNil(store.getTripById(record.id))
    }
}
