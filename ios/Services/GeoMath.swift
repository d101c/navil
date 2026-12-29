import CoreLocation
import Foundation

/// Shared geographic math helpers (spherical/equirectangular distance, bearing, forward projection).
enum GeoMath {
    static let earthRadiusMeters = 6_371_000.0

    static func haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double) -> Double {
        let dLat = (lat2 - lat1) * .pi / 180.0
        let dLon = (lon2 - lon1) * .pi / 180.0
        let rLat1 = lat1 * .pi / 180.0
        let rLat2 = lat2 * .pi / 180.0
        let sinLat = sin(dLat / 2.0)
        let sinLon = sin(dLon / 2.0)
        let h = sinLat * sinLat + cos(rLat1) * cos(rLat2) * sinLon * sinLon
        return 2.0 * earthRadiusMeters * asin(sqrt(min(max(h, 0.0), 1.0)))
    }

    static func equirectangularDistanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double) -> Double {
        let avgLatRad = ((lat1 + lat2) * 0.5) * .pi / 180.0
        let dx = (lon2 - lon1) * (.pi / 180.0) * cos(avgLatRad) * earthRadiusMeters
        let dy = (lat2 - lat1) * (.pi / 180.0) * earthRadiusMeters
        return hypot(dx, dy)
    }

    static func bearingDegrees(from: CLLocationCoordinate2D, to: CLLocationCoordinate2D) -> CLLocationDirection {
        let lat1 = from.latitude * .pi / 180.0
        let lat2 = to.latitude * .pi / 180.0
        let dLon = (to.longitude - from.longitude) * .pi / 180.0
        let y = sin(dLon) * cos(lat2)
        let x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return (atan2(y, x) * 180.0 / .pi + 360.0).truncatingRemainder(dividingBy: 360.0)
    }

    static func projectForward(
        from origin: CLLocationCoordinate2D,
        headingDegrees: CLLocationDirection,
        distanceMeters: Double
    ) -> CLLocationCoordinate2D {
        guard distanceMeters > 0 else { return origin }
        let bearing = headingDegrees * .pi / 180.0
        let dLat = (distanceMeters * cos(bearing)) / earthRadiusMeters
        let cosLat = max(1e-6, cos(origin.latitude * .pi / 180.0))
        let dLon = (distanceMeters * sin(bearing)) / (earthRadiusMeters * cosLat)
        return CLLocationCoordinate2D(
            latitude: origin.latitude + dLat * 180.0 / .pi,
            longitude: origin.longitude + dLon * 180.0 / .pi
        )
    }
}
