import Combine
import CoreLocation
import Foundation
import MapKit
import os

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
        let rawName = item.name?.trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedName = (rawName?.isEmpty == false ? rawName : nil) ?? "Destination"
        let title = item.placemark.title?.trimmingCharacters(in: .whitespacesAndNewlines)
        return SavedPlaceEntry(
            name: resolvedName,
            subtitle: title ?? "",
            latitude: coord.latitude,
            longitude: coord.longitude
        )
    }

    private static func distanceMeters(from a: SavedPlaceEntry, to b: SavedPlaceEntry) -> Double {
        GeoMath.equirectangularDistanceMeters(lat1: a.latitude, lon1: a.longitude, lat2: b.latitude, lon2: b.longitude)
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

    private static let logger = Logger(subsystem: "com.navil.app", category: "SavedPlacesStore")

    @Published private(set) var model: SavedPlacesModel

    private let defaults: UserDefaults
    private var loadFailed = false

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        if let raw = defaults.data(forKey: Self.storageKey) {
            do {
                self.model = try JSONDecoder().decode(SavedPlacesModel.self, from: raw)
            } catch {
                Self.logger.error("Failed to decode saved places: \(error.localizedDescription, privacy: .public)")
                self.model = SavedPlacesModel()
                self.loadFailed = true
            }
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
        guard !loadFailed else {
            Self.logger.warning("Skipping saved places persist to avoid overwriting unreadable data")
            return
        }
        do {
            let encoded = try JSONEncoder().encode(model)
            defaults.set(encoded, forKey: Self.storageKey)
        } catch {
            Self.logger.error("Failed to encode saved places: \(error.localizedDescription, privacy: .public)")
        }
    }
}
