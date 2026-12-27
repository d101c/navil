import Foundation
import XCTest
@testable import Navil

final class AlertAndPlacesTests: XCTestCase {

    func testVoiceGuidancePolicyThresholdsAndDeduplication() {
        var policy = VoiceGuidancePolicy()

        XCTAssertNil(policy.promptForStep(maneuver: .turnLeft, distanceMeters: 250, streetName: "Jl. Braga"))

        let approach = policy.promptForStep(maneuver: .turnLeft, distanceMeters: 150, streetName: "Jl. Braga")
        XCTAssertEqual(approach, "In 150 meters, turn left onto Jl. Braga")
        XCTAssertNil(policy.promptForStep(maneuver: .turnLeft, distanceMeters: 120, streetName: "Jl. Braga"))

        let immediate = policy.promptForStep(maneuver: .turnLeft, distanceMeters: 45, streetName: "Jl. Braga")
        XCTAssertEqual(immediate, "Turn left now")
        XCTAssertNil(policy.promptForStep(maneuver: .turnLeft, distanceMeters: 20, streetName: "Jl. Braga"))

        XCTAssertNil(policy.promptForStep(maneuver: .straight, distanceMeters: 150, streetName: "Jl. Naripan"))

        XCTAssertNil(policy.promptForStep(maneuver: .arrive, distanceMeters: 80, streetName: "Home"))
        let arrive = policy.promptForStep(maneuver: .arrive, distanceMeters: 30, streetName: "Home")
        XCTAssertEqual(arrive, "You have arrived at Home")
        XCTAssertNil(policy.promptForStep(maneuver: .arrive, distanceMeters: 10, streetName: "Home"))

        policy.reset()
        XCTAssertNotNil(policy.promptForStep(maneuver: .turnLeft, distanceMeters: 180, streetName: "Jl. Braga"))
    }

    func testVoiceGuidancePolicyOffRouteCooldown() {
        var policy = VoiceGuidancePolicy()
        let start = Date(timeIntervalSince1970: 1_000)

        XCTAssertTrue(policy.shouldSpeakOffRoute(now: start))
        XCTAssertFalse(policy.shouldSpeakOffRoute(now: start.addingTimeInterval(24.9)))
        XCTAssertTrue(policy.shouldSpeakOffRoute(now: start.addingTimeInterval(25.0)))

        policy.reset()
        XCTAssertTrue(policy.shouldSpeakOffRoute(now: start.addingTimeInterval(26.0)))
    }

    func testAsciiNotificationFormatterStripsNonAsciiAndMatchesDirectionTags() {
        let cleaned = AsciiNotificationFormatter.toPureAscii("Café · “Braga” — 🚀 Jalan\nSüd")
        XCTAssertEqual(cleaned, "Cafe - \"Braga\" - Jalan\nSud")
        XCTAssertTrue(cleaned.unicodeScalars.allSatisfy { (0x20...0x7E).contains($0.value) || $0.value == 0x0A })

        let leftCard = AsciiNotificationFormatter.formatTurnCard(
            maneuver: .turnLeft,
            distanceText: "120 m",
            streetName: "Jl. Café",
            hudStatus: "12 min · 3.4 km",
            isOffRoute: false,
            offRouteMeters: 0
        )
        XCTAssertEqual(leftCard.title, "<<< TURN LEFT - 120 m")
        XCTAssertEqual(leftCard.body, "Jl. Cafe | 12 min - 3.4 km")

        let rightCard = AsciiNotificationFormatter.formatTurnCard(
            maneuver: .turnRight,
            distanceText: "80 m",
            streetName: "Braga",
            hudStatus: "",
            isOffRoute: false,
            offRouteMeters: 0
        )
        XCTAssertEqual(rightCard.title, ">>> TURN RIGHT - 80 m")

        let slightLeft = AsciiNotificationFormatter.formatTurnCard(
            maneuver: .slightLeft, distanceText: "", streetName: "", hudStatus: "", isOffRoute: false, offRouteMeters: 0
        )
        XCTAssertEqual(slightLeft.title, "<\\ SLIGHT LEFT")

        let slightRight = AsciiNotificationFormatter.formatTurnCard(
            maneuver: .slightRight, distanceText: "", streetName: "", hudStatus: "", isOffRoute: false, offRouteMeters: 0
        )
        XCTAssertEqual(slightRight.title, "//> SLIGHT RIGHT")

        let uTurn = AsciiNotificationFormatter.formatTurnCard(
            maneuver: .uTurn, distanceText: "", streetName: "", hudStatus: "", isOffRoute: false, offRouteMeters: 0
        )
        XCTAssertEqual(uTurn.title, "[U] U-TURN")

        let arrive = AsciiNotificationFormatter.formatTurnCard(
            maneuver: .arrive, distanceText: "", streetName: "", hudStatus: "", isOffRoute: false, offRouteMeters: 0
        )
        XCTAssertEqual(arrive.title, "[FIN] ARRIVE")

        let straight = AsciiNotificationFormatter.formatTurnCard(
            maneuver: .straight, distanceText: "", streetName: "", hudStatus: "", isOffRoute: false, offRouteMeters: 0
        )
        XCTAssertEqual(straight.title, "^^^ STRAIGHT")

        let offRoute = AsciiNotificationFormatter.formatTurnCard(
            maneuver: .turnLeft,
            distanceText: "100 m",
            streetName: "Jl. Asia Afrika",
            hudStatus: "Off route · 65 m",
            isOffRoute: true,
            offRouteMeters: 65
        )
        XCTAssertEqual(offRoute.title, "[!] OFF ROUTE (65m)")
    }

    func testSavedPlacesModelMutationsAndCodableRoundTrip() throws {
        let home = SavedPlaceEntry(name: "Home", subtitle: "Bandung", latitude: -6.9175, longitude: 107.6191)
        let work = SavedPlaceEntry(name: "Work", subtitle: "Dago", latitude: -6.8850, longitude: 107.6130)
        var model = SavedPlacesModel()
            .withHome(home)
            .withWork(work)
            .toggleFavorite(home)

        XCTAssertEqual(model.home, home)
        XCTAssertEqual(model.work, work)
        XCTAssertTrue(model.isFavorite(home))

        // Same name (case-insensitive) within ~10 m matches and removes existing favorite.
        let homeNearby = SavedPlaceEntry(name: "home", subtitle: "Updated", latitude: -6.91755, longitude: 107.61912)
        XCTAssertTrue(model.isFavorite(homeNearby))
        model = model.toggleFavorite(homeNearby)
        XCTAssertFalse(model.isFavorite(home))

        for i in 0..<10 {
            let entry = SavedPlaceEntry(
                name: "Place \(i)",
                subtitle: "Street \(i)",
                latitude: -6.9 + Double(i) * 0.01,
                longitude: 107.6 + Double(i) * 0.01
            )
            model = model.withRecent(entry)
        }
        XCTAssertEqual(model.recents.count, SavedPlacesModel.maxRecents)
        XCTAssertEqual(model.recents.first?.name, "Place 9")

        let duplicateLatest = SavedPlaceEntry(
            name: "place 9",
            subtitle: "Duplicate",
            latitude: -6.9 + 9.0 * 0.01 + 0.00005,
            longitude: 107.6 + 9.0 * 0.01
        )
        model = model.withRecent(duplicateLatest)
        XCTAssertEqual(model.recents.count, SavedPlacesModel.maxRecents)
        XCTAssertEqual(model.recents.first?.subtitle, "Duplicate")

        let encoded = try JSONEncoder().encode(model)
        let decoded = try JSONDecoder().decode(SavedPlacesModel.self, from: encoded)
        XCTAssertEqual(decoded, model)
    }
}
