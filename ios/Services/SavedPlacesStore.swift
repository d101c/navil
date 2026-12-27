import Combine
import CoreLocation
import Foundation
import MapKit

struct SavedPlaceEntry: Codable, Equatable, Identifiable {
    let name: String
    let subtitle: String
    let latitude: Double
    let longitude: Double

    var id: String {
        "\(name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased())|\(String(format: "%.5f", latitude))|\(String(format: "%.5f", longitude))"
    }

    var coordinate: CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: latitude, longitude: longitude)
    }

    /// Treats places with the same name (case-insensitive) within ~20 m as duplicates.
    func matches(_ other: SavedPlaceEntry) -> Bool {
        let lhsName = name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let rhsName = other.name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard lhsName == rhsName else { return false }
        return Self.distanceMeters(from: self, to: other) <= 20.0
    }

    func toMapItem() -> MKMapItem {
        let item = MKMapItem(placemark: MKPlacemark(coordinate: coordinate))
        item.name = name
        return item
    }

    static func fromMapItem(_ item: MKMapItem) -> SavedPlaceEntry {
        let coord = item.placemark.coordinate
        let name = item.name?.trimmingCharacters(in: .whitespacesAndNewlines)
        let title = item.placemark.title?.trimmingCharacters(in: .whitespacesAndNewlines)
        return SavedPlaceEntry(
            name: (name?.isEmpty == false ? name! : "Destination"),
            subtitle: title ?? "",
            latitude: coord.latitude,
            longitude: coord.longitude
        )
    }

    private static func distanceMeters(from a: SavedPlaceEntry, to b: SavedPlaceEntry) -> Double {
        let earthRadius = 6_371_000.0
        let avgLatRad = ((a.latitude + b.latitude) * 0.5) * .pi / 180.0
        let dx = (b.longitude - a.longitude) * (.pi / 180.0) * cos(avgLatRad) * earthRadius
        let dy = (b.latitude - a.latitude) * (.pi / 180.0) * earthRadius
        return hypot(dx, dy)
    }
}

struct SavedPlacesModel: Codable, Equatable {
    static let maxRecents = 8

    var home: SavedPlaceEntry?
    var work: SavedPlaceEntry?
    var favorites: [SavedPlaceEntry]
    var recents: [SavedPlaceEntry]

    init(
        home: SavedPlaceEntry? = nil,
        work: SavedPlaceEntry? = nil,
        favorites: [SavedPlaceEntry] = [],
        recents: [SavedPlaceEntry] = []
    ) {
        self.home = home
        self.work = work
        self.favorites = favorites
        self.recents = recents
    }

    func withHome(_ place: SavedPlaceEntry?) -> SavedPlacesModel {
        var copy = self
        copy.home = place
        return copy
    }

    func withWork(_ place: SavedPlaceEntry?) -> SavedPlacesModel {
        var copy = self
        copy.work = place
        return copy
    }

    func isFavorite(_ place: SavedPlaceEntry) -> Bool {
        favorites.contains { $0.matches(place) }
    }

    func toggleFavorite(_ place: SavedPlaceEntry) -> SavedPlacesModel {
        var copy = self
        if copy.favorites.contains(where: { $0.matches(place) }) {
            copy.favorites.removeAll { $0.matches(place) }
        } else {
            copy.favorites.insert(place, at: 0)
        }
        return copy
    }

    func withRecent(_ place: SavedPlaceEntry) -> SavedPlacesModel {
        var copy = self
        var next = [place]
        next.append(contentsOf: copy.recents.filter { !$0.matches(place) })
        if next.count > Self.maxRecents {
            next = Array(next.prefix(Self.maxRecents))
        }
        copy.recents = next
        return copy
    }
}

@MainActor
final class SavedPlacesStore: ObservableObject {
    static let storageKey = "navil_saved_places_json"

    @Published private(set) var model: SavedPlacesModel

    private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        if let raw = defaults.data(forKey: Self.storageKey),
           let decoded = try? JSONDecoder().decode(SavedPlacesModel.self, from: raw) {
            self.model = decoded
        } else {
            self.model = SavedPlacesModel()
        }
    }

    func setHome(_ place: SavedPlaceEntry?) {
        model = model.withHome(place)
        persist()
    }

    func setWork(_ place: SavedPlaceEntry?) {
        model = model.withWork(place)
        persist()
    }

    func isFavorite(_ place: SavedPlaceEntry) -> Bool {
        model.isFavorite(place)
    }

    func toggleFavorite(_ place: SavedPlaceEntry) {
        model = model.toggleFavorite(place)
        persist()
    }

    func recordRecent(_ place: SavedPlaceEntry) {
        model = model.withRecent(place)
        persist()
    }

    private func persist() {
        guard let encoded = try? JSONEncoder().encode(model) else { return }
        defaults.set(encoded, forKey: Self.storageKey)
    }
}
