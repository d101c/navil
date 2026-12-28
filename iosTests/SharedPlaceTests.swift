import XCTest
@testable import Navil

/// Same cases as android/app/src/test/.../data/SharedPlaceTest.kt.
final class SharedPlaceTests: XCTestCase {

    func testPrefersPinOverCamera() {
        let place = SharedPlaceParser.parseLink(
            "https://www.google.com/maps/place/Monumen+Nasional/@-6.2,106.9,17z/data=!3d-6.1753924!4d106.8271528"
        )
        XCTAssertEqual(place.name, "Monumen Nasional")
        XCTAssertEqual(place.coordinate?.latitude, -6.1753924)
        XCTAssertEqual(place.coordinate?.longitude, 106.8271528)
    }

    func testReadsCoordinateSearch() {
        let place = SharedPlaceParser.parseLink("https://www.google.com/maps/search/-6.1753924,+106.8271528")
        XCTAssertNil(place.name)
        XCTAssertEqual(place.coordinate?.latitude, -6.1753924)
    }

    func testFollowsShortLinkAndKeepsSharedTitle() async {
        let resolver = SharedPlaceResolver { _ in "https://maps.google.com/maps?q=Jl.+Medan+Merdeka&ftid=0x2e:0x3d" }
        let place = await resolver.resolve("Monas\nhttps://maps.app.goo.gl/abc")
        XCTAssertEqual(place.name, "Monas")
        XCTAssertNil(place.coordinate)
    }

    func testDoesNotRequestForeignHosts() async {
        let resolver = SharedPlaceResolver { link in
            XCTFail("requested \(link)")
            return nil
        }
        let place = await resolver.resolve("https://example.com/?q=-6.1,106.8")
        XCTAssertNil(place.name)
        XCTAssertNil(place.coordinate)
    }

    func testIsMapsLinkIgnoresCase() {
        XCTAssertTrue(SharedPlaceParser.isMapsLink("HTTPS://Maps.App.Goo.GL/9kEe3Q"))
        XCTAssertTrue(SharedPlaceParser.isMapsLink("https://WWW.Google.COM/maps/place/Monas"))
        XCTAssertFalse(SharedPlaceParser.isMapsLink("https://Example.COM/maps"))
    }

    func testFindLinkTrimsTrailingPunctuation() {
        XCTAssertEqual(
            SharedPlaceParser.findLink("Check this (https://maps.app.goo.gl/abc123)."),
            "https://maps.app.goo.gl/abc123"
        )
        XCTAssertEqual(
            SharedPlaceParser.findLink("HTTPS://maps.app.goo.gl/xyz789,"),
            "HTTPS://maps.app.goo.gl/xyz789"
        )
    }

    func testFollowsShortLinkToPinCoordinate() async {
        let resolver = SharedPlaceResolver { link in
            XCTAssertEqual(link, "https://maps.app.goo.gl/9kEe3Q")
            return "https://www.google.com/maps/place/Monumen+Nasional/@-6.2,106.9,17z/data=!3d-6.1753924!4d106.8271528"
        }
        let place = await resolver.resolve("https://maps.app.goo.gl/9kEe3Q")
        XCTAssertEqual(place.name, "Monumen Nasional")
        XCTAssertEqual(place.coordinate?.latitude, -6.1753924)
        XCTAssertEqual(place.coordinate?.longitude, 106.8271528)
    }

    func testParsesPercentEncodedPinAndPrefersOverCamera() {
        let place = SharedPlaceParser.parseLink(
            "https://www.google.com/maps/place/Hap+Hap+Sports/@-6.99,107.55,17z/data=%213d-6.9812345%214d107.5612345"
        )
        XCTAssertEqual(place.name, "Hap Hap Sports")
        XCTAssertEqual(place.coordinate?.latitude, -6.9812345)
        XCTAssertEqual(place.coordinate?.longitude, 107.5612345)
    }

    func testParsesCoordinateFromLLAndCenterParams() {
        let fromLL = SharedPlaceParser.parseLink("https://maps.google.com/?q=Hap+Hap+Sports&ll=-6.981,107.561")
        XCTAssertEqual(fromLL.name, "Hap Hap Sports")
        XCTAssertEqual(fromLL.coordinate?.latitude, -6.981)
        XCTAssertEqual(fromLL.coordinate?.longitude, 107.561)

        let fromCenter = SharedPlaceParser.parseLink("https://www.google.com/maps?center=-6.982,+107.562")
        XCTAssertNil(fromCenter.name)
        XCTAssertEqual(fromCenter.coordinate?.latitude, -6.982)
        XCTAssertEqual(fromCenter.coordinate?.longitude, 107.562)
    }

    func testFallsBackToCameraCoordinateWhenNoPin() {
        let place = SharedPlaceParser.parseLink(
            "https://www.google.com/maps/place/Hap+Hap+Sports/@-6.9812345,107.5612345,17z"
        )
        XCTAssertEqual(place.name, "Hap Hap Sports")
        XCTAssertEqual(place.coordinate?.latitude, -6.9812345)
        XCTAssertEqual(place.coordinate?.longitude, 107.5612345)
    }

    func testHTMLFallbackExtractsCenterCoordinate() async {
        let html = #"""
        <html><head>
        <meta property="og:image" content="https://maps.google.com/maps/api/staticmap?center=-6.98123%2C107.56123&amp;zoom=17" />
        </head></html>
        """#
        let resolver = SharedPlaceResolver(
            redirect: { _ in nil },
            fetchHTML: { _ in html }
        )
        let place = await resolver.resolve("https://maps.app.goo.gl/9kEe3Q")
        XCTAssertEqual(place.coordinate?.latitude, -6.98123)
        XCTAssertEqual(place.coordinate?.longitude, 107.56123)
    }

    func testFallbackQueriesSimplifiesIndonesianAddress() {
        let raw = "Hap Hap Sports, Jl.Gandasoli Cikambuy RT.01/05 Gandasri Katapang, Banyusari, Kec. Katapang, Kabupaten Bandung, Jawa Barat 40971"
        let queries = PhotonSearch.fallbackQueries(for: raw)
        XCTAssertEqual(queries.first, raw)
        XCTAssertTrue(queries.contains("Hap Hap Sports, Bandung"))
        XCTAssertTrue(queries.contains("Hap Hap Sports"))
        XCTAssertLessThanOrEqual(queries.count, 4)
    }
}
