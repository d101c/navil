import SwiftUI
import MapKit

struct NavigationTabView: View {
    @EnvironmentObject private var navEngine: NavigationEngine
    @EnvironmentObject private var bleManager: MiBandBLEManager

    @AppStorage("band_orientation") private var bandOrientation: String = "portrait"
    @AppStorage(NavilPalette.darkModeKey) private var darkMode: Bool = false
    @State private var query: String = ""
    @State private var mapHeading: CLLocationDirection = 0
    @State private var cameraPosition: MapCameraPosition = .userLocation(
        followsHeading: !UserDefaults.standard.bool(forKey: "north_up_locked"),
        fallback: .automatic
    )
    @State private var bandFrameImage: UIImage?
    @State private var bandFrameData: Data?
    @State private var bandFrameBytes: Int = 0
    @State private var showBandPreview: Bool = false
    @State private var isRenderingFrame: Bool = false
    @State private var showFavoritesSheet: Bool = false
    @State private var showRecentsSheet: Bool = false
    @State private var showTripHistorySheet: Bool = false
    @State private var lastSavedTripMessage: String?
    @State private var placeHintMessage: String?

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Button {
                    bleManager.connectDirectly()
                } label: {
                    HStack(spacing: 6) {
                        Circle()
                            .fill(bleManager.isAuthenticated ? Color.green : Color.gray)
                            .frame(width: 8, height: 8)
                        Text(bleManager.isAuthenticated
                             ? bleManager.connectionStatus
                             : "\(bleManager.connectionStatus) (tap to connect)")
                            .font(.caption.bold())
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 6)
                    .background(bleManager.isAuthenticated ? Color.green.opacity(0.16) : Color.secondary.opacity(0.14))
                    .foregroundStyle(bleManager.isAuthenticated ? Color.green : Color.primary)
                }

                travelModeSelector
                routeOptionsBar

                HStack(spacing: 8) {
                    Image(systemName: "magnifyingglass")
                        .foregroundStyle(.secondary)
                    TextField("Search or paste Google Maps link...", text: $query)
                        .textInputAutocapitalization(.words)
                        .submitLabel(.search)
                        .onSubmit {
                            Task { await navEngine.searchPlaces(query: query) }
                        }
                    if !query.isEmpty {
                        Button {
                            query = ""
                            navEngine.searchResults = []
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .foregroundStyle(.secondary)
                        }
                    }
                }
                .padding(10)
                .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 12))
                .padding(.horizontal)
                .padding(.top, 8)

                if !navEngine.searchResults.isEmpty {
                    List(navEngine.searchResults, id: \.self) { item in
                        HStack(spacing: 8) {
                            Button {
                                Task {
                                    navEngine.searchResults = []
                                    query = item.name ?? ""
                                    await navEngine.calculateRoute(to: item)
                                    await refreshBandFrame()
                                }
                            } label: {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(item.name ?? "Unnamed")
                                        .font(.headline)
                                    if let addr = item.placemark.title {
                                        Text(addr)
                                            .font(.caption)
                                            .foregroundStyle(.secondary)
                                            .lineLimit(1)
                                    }
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            .buttonStyle(.plain)

                            if navEngine.isNavigating {
                                Button {
                                    Task {
                                        let stop = SavedPlaceEntry.fromMapItem(item)
                                        navEngine.searchResults = []
                                        query = ""
                                        await navEngine.addViaStop(stop)
                                        await refreshBandFrame()
                                    }
                                } label: {
                                    Label("Add as stop", systemImage: "plus.circle")
                                        .font(.caption2.bold())
                                        .padding(.horizontal, 8)
                                        .padding(.vertical, 5)
                                        .background(NavilPalette(isDark: darkMode).tealSoft, in: Capsule())
                                        .foregroundStyle(NavilPalette(isDark: darkMode).teal)
                                }
                                .buttonStyle(.borderless)
                            }
                        }
                    }
                    .listStyle(.plain)
                    .frame(maxHeight: 220)
                }

                SavedPlacesBar(
                    store: navEngine.savedPlaces,
                    darkMode: darkMode,
                    activeDestination: navEngine.activeDestinationPlace,
                    onSelectPlace: { place in
                        Task {
                            query = place.name
                            await navEngine.calculateRoute(to: place.toMapItem())
                            await refreshBandFrame()
                        }
                    },
                    onShowFavorites: { showFavoritesSheet = true },
                    onShowRecents: { showRecentsSheet = true },
                    onHint: { placeHintMessage = $0 }
                )

                if let hint = placeHintMessage {
                    Text(hint)
                        .font(.caption2)
                        .foregroundStyle(NavilPalette(isDark: darkMode).muted)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal)
                        .padding(.top, 2)
                }

                if !navEngine.viaPoints.isEmpty {
                    viaPointsBar
                }

                if let err = navEngine.errorMessage {
                    Text(err)
                        .font(.caption)
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(8)
                        .background(Color.red.opacity(0.85))
                }

                ZStack(alignment: .bottom) {
                    Map(position: $cameraPosition) {
                        // UserAnnotation follows the phone's GPS, so a simulated rider needs its own marker.
                        if navEngine.isSimulating, let rider = navEngine.userLocation?.coordinate {
                            Annotation("", coordinate: rider, anchor: .center) {
                                Image(systemName: "location.north.fill")
                                    .foregroundStyle(.white)
                                    .padding(8)
                                    .background(.blue, in: Circle())
                                    .rotationEffect(.degrees(navEngine.headingDegrees - mapHeading))
                                    .accessibilityLabel("Simulated position")
                            }
                        } else {
                            UserAnnotation()
                        }
                        if let route = navEngine.activeRoute {
                            MapPolyline(route.polyline)
                                .stroke(.blue, lineWidth: 6)
                            if let here = navEngine.userLocation?.coordinate {
                                ForEach(route.turnArrows(from: here)) { arrow in
                                    MapPolyline(coordinates: arrow.shaft)
                                        .stroke(.white, lineWidth: 5)
                                    Annotation("", coordinate: arrow.shaft[arrow.shaft.count - 1]) {
                                        Image(systemName: "arrowtriangle.up.fill")
                                            .foregroundStyle(.white)
                                            .shadow(color: .black, radius: 1)
                                            .rotationEffect(.degrees(arrow.bearing - mapHeading))
                                            .accessibilityHidden(true)
                                    }
                                }
                            }
                        }
                    }
                    .mapControls {
                        MapUserLocationButton()
                        MapCompass()
                    }
                    // Arrowheads are screen views, so they counter the map's rotation.
                    .onMapCameraChange(frequency: .continuous) { context in
                        mapHeading = context.camera.heading
                    }
                    .onChange(of: navEngine.userLocation) { _, location in
                        guard navEngine.isSimulating, let location else { return }
                        cameraPosition = .camera(MapCamera(
                            centerCoordinate: location.coordinate,
                            distance: 900,
                            heading: navEngine.northUpLocked ? 0 : navEngine.headingDegrees
                        ))
                    }
                    .onChange(of: navEngine.isSimulating) { _, simulating in
                        if !simulating {
                            cameraPosition = .userLocation(followsHeading: !navEngine.northUpLocked, fallback: .automatic)
                        }
                    }
                    .onChange(of: navEngine.northUpLocked) { _, locked in
                        if navEngine.isSimulating, let location = navEngine.userLocation {
                            cameraPosition = .camera(MapCamera(
                                centerCoordinate: location.coordinate,
                                distance: 900,
                                heading: locked ? 0 : navEngine.headingDegrees
                            ))
                        } else {
                            cameraPosition = .userLocation(followsHeading: !locked, fallback: .automatic)
                        }
                    }

                    VStack(spacing: 8) {
                        if let step = navEngine.currentStep {
                            let hudStatus = HudFormatter.formatStatus(
                                etaSeconds: navEngine.etaSeconds,
                                remainingMeters: navEngine.remainingDistanceMeters,
                                isOffRoute: navEngine.isOffRoute,
                                offRouteMeters: navEngine.offRouteMeters
                            )
                            VStack(alignment: .leading, spacing: 8) {
                                if navEngine.turnProgress >= 0 {
                                    GeometryReader { bar in
                                        ZStack(alignment: .leading) {
                                            Capsule()
                                                .fill(Color.white.opacity(0.18))
                                            Capsule()
                                                .fill(navEngine.isOffRoute ? Color.red : Color.teal)
                                                .frame(width: max(8, bar.size.width * CGFloat(navEngine.turnProgress) / 100.0))
                                        }
                                    }
                                    .frame(height: 4)
                                }

                                HStack(spacing: 12) {
                                    Image(systemName: step.maneuver.systemImageName)
                                        .font(.title2.bold())
                                        .foregroundStyle(.white)
                                    VStack(alignment: .leading, spacing: 2) {
                                        HStack(spacing: 6) {
                                            Text(step.formattedDistance)
                                                .font(.title3.bold())
                                                .foregroundStyle(.white)
                                            if step.roundaboutExit > 0 {
                                                Text("Exit \(step.roundaboutExit)")
                                                    .font(.caption2.bold())
                                                    .padding(.horizontal, 6)
                                                    .padding(.vertical, 2)
                                                    .background(Color.teal, in: Capsule())
                                                    .foregroundStyle(.white)
                                            }
                                            Text(hudStatus.isEmpty ? "" : "· \(hudStatus)")
                                                .font(.caption.bold())
                                                .foregroundStyle(navEngine.isOffRoute ? Color.red : Color.teal)
                                                .lineLimit(1)
                                        }
                                        Text("\(navEngine.isRerouting ? "Rerouting..." : step.maneuver.label) · \(step.streetName)")
                                            .font(.caption)
                                            .foregroundStyle(.white.opacity(0.9))
                                            .lineLimit(1)
                                        if let next = navEngine.nextStep {
                                            HStack(spacing: 4) {
                                                Text("Then")
                                                    .font(.caption2.bold())
                                                    .foregroundStyle(.white.opacity(0.7))
                                                Image(systemName: next.maneuver.systemImageName)
                                                    .font(.caption2.bold())
                                                    .foregroundStyle(.teal)
                                                Text("\(next.formattedDistance) · \(next.streetName)")
                                                    .font(.caption2)
                                                    .foregroundStyle(.white.opacity(0.8))
                                                    .lineLimit(1)
                                            }
                                        }
                                    }
                                    Spacer()
                                    if let activePlace = navEngine.activeDestinationPlace {
                                        FavoriteToggleButton(
                                            store: navEngine.savedPlaces,
                                            place: activePlace,
                                            activeTint: NavilPalette(isDark: darkMode).teal
                                        )
                                    }
                                    Text("\(navEngine.speedKmh) km/h")
                                        .font(.caption.bold())
                                        .padding(.horizontal, 10)
                                        .padding(.vertical, 6)
                                        .background(Color.blue, in: Capsule())
                                        .foregroundStyle(.white)
                                }
                            }
                            .padding(12)
                            .background(Color.black.opacity(0.82), in: RoundedRectangle(cornerRadius: 16))
                        }

                        if let msg = lastSavedTripMessage {
                            Text(msg)
                                .font(.caption2.bold())
                                .foregroundStyle(.white)
                                .padding(.horizontal, 10)
                                .padding(.vertical, 5)
                                .background(Color.teal.opacity(0.9), in: Capsule())
                        }

                        HStack(spacing: 8) {
                            Button {
                                showBandPreview = true
                                Task { await refreshBandFrame() }
                            } label: {
                                Label("Preview", systemImage: "rectangle.portrait.fill")
                                    .frame(maxWidth: .infinity)
                            }
                            .buttonStyle(.borderedProminent)

                            Button {
                                if navEngine.isRecordingTrip {
                                    if let saved = navEngine.stopTripRecording() {
                                        lastSavedTripMessage = String(format: "Saved %.2f km trip", saved.distanceMeters / 1000.0)
                                    } else {
                                        lastSavedTripMessage = "Trip too short to save"
                                    }
                                } else {
                                    lastSavedTripMessage = nil
                                    navEngine.startTripRecording()
                                }
                            } label: {
                                Label(
                                    navEngine.isRecordingTrip ? "Stop Rec" : "Record",
                                    systemImage: navEngine.isRecordingTrip ? "stop.circle.fill" : "record.circle"
                                )
                            }
                            .buttonStyle(.borderedProminent)
                            .tint(navEngine.isRecordingTrip ? .red : .orange)

                            Button {
                                showTripHistorySheet = true
                            } label: {
                                Image(systemName: "clock.arrow.circlepath")
                            }
                            .buttonStyle(.bordered)
                            .accessibilityLabel("Trip history")

                            Button(navEngine.isSimulating ? "Stop Sim" : "Sim") {
                                if navEngine.isSimulating {
                                    navEngine.stopSimulation()
                                } else {
                                    navEngine.startSimulation()
                                }
                            }
                            .buttonStyle(.borderedProminent)
                            .tint(.gray)

                            if navEngine.isNavigating {
                                Button(role: .destructive) {
                                    navEngine.stopNavigation()
                                } label: {
                                    Text("Stop")
                                }
                                .buttonStyle(.borderedProminent)
                            }
                        }
                    }
                    .padding()
                }
            }
            .navigationTitle("Navil")
            .navigationBarTitleDisplayMode(.inline)
            .sheet(isPresented: $showBandPreview) {
                BandPreviewSheet(
                    image: bandFrameImage,
                    byteCount: bandFrameBytes,
                    isRendering: isRenderingFrame,
                    onRefresh: { Task { await refreshBandFrame() } },
                    onSend: {
                        sendTestVector()
                    },
                    onSendMap: { Task { await sendMapToBand() } }
                )
            }
            .sheet(isPresented: $showFavoritesSheet) {
                SavedPlacesSheet(
                    title: "Favorites",
                    store: navEngine.savedPlaces,
                    mode: .favorites,
                    onSelect: { place in
                        showFavoritesSheet = false
                        Task {
                            query = place.name
                            await navEngine.calculateRoute(to: place.toMapItem())
                            await refreshBandFrame()
                        }
                    }
                )
            }
            .sheet(isPresented: $showRecentsSheet) {
                SavedPlacesSheet(
                    title: "Recents",
                    store: navEngine.savedPlaces,
                    mode: .recents,
                    onSelect: { place in
                        showRecentsSheet = false
                        Task {
                            query = place.name
                            await navEngine.calculateRoute(to: place.toMapItem())
                            await refreshBandFrame()
                        }
                    }
                )
            }
            .sheet(isPresented: $showTripHistorySheet) {
                TripHistoryView(store: navEngine.tripHistory)
            }
        }
    }

    /// Manual test send from the preview sheet; live streaming lives in BandStreamController.
    private func sendTestVector() {
        // Shows a sample speed when parked.
        bleManager.sendNavVector(
            speedKmh: navEngine.speedKmh > 0 ? navEngine.speedKmh : 42,
            distance: navEngine.currentStep?.formattedDistance ?? "50 m",
            street: navEngine.currentStep?.streetName ?? "Jl. Simpang Pahlawan 2",
            maneuver: navEngine.currentStep?.maneuver.velaKey ?? "TURN_RIGHT",
            vibrate: true,
            orientation: bandOrientation
        )
    }

    private func sendMapToBand() async {
        guard bleManager.isAuthenticated else {
            bleManager.connectDirectly()
            return
        }
        await refreshBandFrame()
        guard let jpeg = bandFrameData else { return }
        bleManager.launchBandApp()
        try? await Task.sleep(nanoseconds: 650_000_000)
        await bleManager.sendNavFrame(jpegData: jpeg)
        sendTestVector()
    }

    private var travelModeSelector: some View {
        let palette = NavilPalette(isDark: darkMode)
        return HStack(spacing: 6) {
            ForEach(TravelMode.allCases) { mode in
                let isSelected = navEngine.travelMode == mode
                Button {
                    Task {
                        await navEngine.setTravelMode(mode)
                        await refreshBandFrame()
                    }
                } label: {
                    VStack(spacing: 2) {
                        Image(systemName: mode.symbolName)
                        Text(mode.label)
                    }
                        .font(.caption.weight(isSelected ? .semibold : .medium))
                        .frame(maxWidth: .infinity, minHeight: 48)
                        .foregroundStyle(isSelected ? palette.onInk : palette.ink)
                        .background(isSelected ? palette.teal : palette.surface, in: RoundedRectangle(cornerRadius: 12))
                        .overlay(RoundedRectangle(cornerRadius: 12).stroke(isSelected ? palette.teal : palette.muted))
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(isSelected ? .isSelected : [])
            }
        }
        .padding(.horizontal)
        .padding(.top, 8)
    }

    private var routeOptionsBar: some View {
        let palette = NavilPalette(isDark: darkMode)
        return HStack(spacing: 8) {
            Button {
                navEngine.setNorthUpLocked(!navEngine.northUpLocked)
                Task { await refreshBandFrame() }
            } label: {
                Label(
                    navEngine.northUpLocked ? "North-up" : "Heading-up",
                    systemImage: navEngine.northUpLocked ? "safari" : "location.north.line.fill"
                )
                .font(.caption.weight(.semibold))
                .padding(.horizontal, 12)
                .frame(minHeight: 34)
                .foregroundStyle(navEngine.northUpLocked ? palette.onInk : palette.ink)
                .background(navEngine.northUpLocked ? palette.teal : palette.surface, in: Capsule())
                .overlay(Capsule().stroke(navEngine.northUpLocked ? palette.teal : palette.border))
            }
            .buttonStyle(.plain)

            if navEngine.travelMode == .car {
                Button {
                    Task {
                        await navEngine.setAvoidTolls(!navEngine.avoidTolls)
                        await refreshBandFrame()
                    }
                } label: {
                    Label(
                        navEngine.avoidTolls ? "Avoiding tolls" : "Tolls allowed",
                        systemImage: navEngine.avoidTolls ? "checkmark.circle.fill" : "circle"
                    )
                    .font(.caption.weight(.semibold))
                    .padding(.horizontal, 12)
                    .frame(minHeight: 34)
                    .foregroundStyle(navEngine.avoidTolls ? palette.onInk : palette.ink)
                    .background(navEngine.avoidTolls ? palette.teal : palette.surface, in: Capsule())
                    .overlay(Capsule().stroke(navEngine.avoidTolls ? palette.teal : palette.border))
                }
                .buttonStyle(.plain)
            }

            if navEngine.isNavigating, let other = navEngine.activeRoute?.alternatives.first {
                Button {
                    navEngine.useAlternativeRoute()
                    Task { await refreshBandFrame() }
                } label: {
                    Label(
                        "Other route: \(Int(other.totalDurationSeconds / 60)) min, "
                            + NavStepInfo(maneuver: .straight, distanceMeters: other.totalDistanceMeters, streetName: "").formattedDistance,
                        systemImage: "arrow.triangle.swap"
                    )
                    .font(.caption.weight(.semibold))
                    .lineLimit(1)
                    .padding(.horizontal, 12)
                    .frame(minHeight: 34)
                    .foregroundStyle(palette.ink)
                    .background(palette.surface, in: Capsule())
                    .overlay(Capsule().stroke(palette.border))
                }
                .buttonStyle(.plain)
            }

            Spacer()
        }
        .padding(.horizontal)
        .padding(.top, 6)
    }

    private var viaPointsBar: some View {
        let palette = NavilPalette(isDark: darkMode)
        return ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                ForEach(Array(navEngine.viaPoints.enumerated()), id: \.offset) { index, stop in
                    Button {
                        Task {
                            await navEngine.removeViaStop(at: index)
                            await refreshBandFrame()
                        }
                    } label: {
                        HStack(spacing: 4) {
                            Text("Stop \(index + 1) · \(stop.name)")
                                .lineLimit(1)
                            Image(systemName: "xmark.circle.fill")
                        }
                        .font(.caption2.weight(.semibold))
                        .padding(.horizontal, 10)
                        .frame(minHeight: 28)
                        .foregroundStyle(palette.teal)
                        .background(palette.tealSoft, in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Remove stop \(stop.name)")
                }
            }
            .padding(.horizontal)
        }
        .padding(.top, 6)
    }

    private func refreshBandFrame() async {
        guard let loc = navEngine.userLocation?.coordinate else { return }
        isRenderingFrame = true
        defer { isRenderingFrame = false }

        let jpeg = await MapFrameRenderer.renderDarkSegmentMap(
            center: loc,
            headingDegrees: navEngine.headingDegrees,
            route: navEngine.activeRoute,
            landscape: bandOrientation == "landscape"
        )
        bandFrameData = jpeg
        bandFrameImage = jpeg.flatMap { UIImage(data: $0) }
        bandFrameBytes = jpeg?.count ?? 0
    }
}

private struct BandPreviewSheet: View {
    let image: UIImage?
    let byteCount: Int
    let isRendering: Bool
    let onRefresh: () -> Void
    let onSend: () -> Void
    let onSendMap: () -> Void

    var body: some View {
        NavigationStack {
            VStack(spacing: 18) {
                Text("Navil map preview")
                    .font(.headline)

                ZStack {
                    RoundedRectangle(cornerRadius: 28, style: .continuous)
                        .fill(Color.black)
                        .frame(width: 204, height: 357)
                        .shadow(radius: 12)

                    if let image {
                        Image(uiImage: image)
                            .resizable()
                            .scaledToFit()
                            .frame(width: 192, height: 345)
                            .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
                    } else if isRendering {
                        ProgressView("Rendering map...")
                            .tint(.white)
                            .foregroundStyle(.white)
                    } else {
                        Text("GPS unavailable")
                            .font(.caption)
                            .foregroundStyle(.white.opacity(0.7))
                    }
                }

                Text(byteCount > 0 ? String(format: "JPEG size: %.1f KB", Double(byteCount) / 1024.0) : "JPEG size: -")
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(.secondary)

                HStack(spacing: 12) {
                    Button("Refresh Frame", action: onRefresh)
                        .buttonStyle(.bordered)
                    Button("Send HUD", action: onSend)
                        .buttonStyle(.bordered)
                    Button("Send Map", action: onSendMap)
                        .buttonStyle(.borderedProminent)
                }
            }
            .padding()
        }
    }
}

private struct SavedPlacesBar: View {
    @ObservedObject var store: SavedPlacesStore
    let darkMode: Bool
    let activeDestination: SavedPlaceEntry?
    let onSelectPlace: (SavedPlaceEntry) -> Void
    let onShowFavorites: () -> Void
    let onShowRecents: () -> Void
    let onHint: (String?) -> Void

    var body: some View {
        let palette = NavilPalette(isDark: darkMode)
        return ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                slotChip(
                    title: "Home",
                    icon: "house.fill",
                    saved: store.model.home,
                    palette: palette,
                    save: { store.setHome($0) }
                )
                slotChip(
                    title: "Work",
                    icon: "briefcase.fill",
                    saved: store.model.work,
                    palette: palette,
                    save: { store.setWork($0) }
                )
                Button {
                    onHint(nil)
                    onShowFavorites()
                } label: {
                    Label(
                        store.model.favorites.isEmpty ? "Favorites" : "Favorites (\(store.model.favorites.count))",
                        systemImage: "star.fill"
                    )
                    .font(.caption2.weight(.semibold))
                    .padding(.horizontal, 10)
                    .frame(minHeight: 30)
                    .foregroundStyle(palette.ink)
                    .background(palette.surface, in: Capsule())
                    .overlay(Capsule().stroke(palette.border))
                }
                .buttonStyle(.plain)

                Button {
                    onHint(nil)
                    onShowRecents()
                } label: {
                    Label("Recents", systemImage: "clock.arrow.circlepath")
                        .font(.caption2.weight(.semibold))
                        .padding(.horizontal, 10)
                        .frame(minHeight: 30)
                        .foregroundStyle(palette.ink)
                        .background(palette.surface, in: Capsule())
                        .overlay(Capsule().stroke(palette.border))
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal)
        }
        .padding(.top, 6)
    }

    private func slotChip(
        title: String,
        icon: String,
        saved: SavedPlaceEntry?,
        palette: NavilPalette,
        save: @escaping (SavedPlaceEntry?) -> Void
    ) -> some View {
        Button {
            if let saved {
                onHint(nil)
                onSelectPlace(saved)
            } else if let activeDestination {
                save(activeDestination)
                onHint("Saved \(activeDestination.name) as \(title).")
            } else {
                onHint("Start a route first, then tap \(title) to save it.")
            }
        } label: {
            Label(title, systemImage: icon)
                .font(.caption2.weight(.semibold))
                .padding(.horizontal, 10)
                .frame(minHeight: 30)
                .foregroundStyle(saved != nil ? palette.teal : palette.ink)
                .background(saved != nil ? palette.tealSoft : palette.surface, in: Capsule())
                .overlay(Capsule().stroke(saved != nil ? palette.teal : palette.border))
        }
        .buttonStyle(.plain)
        .contextMenu {
            if let activeDestination {
                Button("Save \(activeDestination.name) as \(title)") {
                    save(activeDestination)
                    onHint("Saved \(activeDestination.name) as \(title).")
                }
            }
            if saved != nil {
                Button("Clear \(title)", role: .destructive) {
                    save(nil)
                    onHint(nil)
                }
            }
        }
    }
}

private struct FavoriteToggleButton: View {
    @ObservedObject var store: SavedPlacesStore
    let place: SavedPlaceEntry
    let activeTint: Color

    var body: some View {
        let saved = store.isFavorite(place)
        Button {
            store.toggleFavorite(place)
        } label: {
            Image(systemName: saved ? "star.fill" : "star")
                .font(.subheadline.bold())
                .foregroundStyle(saved ? activeTint : .white.opacity(0.85))
                .frame(width: 30, height: 30)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(saved ? "Remove favorite" : "Save favorite")
    }
}

private struct SavedPlacesSheet: View {
    enum Mode {
        case favorites
        case recents
    }

    let title: String
    @ObservedObject var store: SavedPlacesStore
    let mode: Mode
    let onSelect: (SavedPlaceEntry) -> Void
    @Environment(\.dismiss) private var dismiss

    private var entries: [SavedPlaceEntry] {
        mode == .favorites ? store.model.favorites : store.model.recents
    }

    var body: some View {
        NavigationStack {
            Group {
                if entries.isEmpty {
                    Text(mode == .favorites ? "No saved favorites yet." : "No recent searches yet.")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .padding()
                } else {
                    List(entries) { entry in
                        Button {
                            onSelect(entry)
                        } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(entry.name)
                                    .font(.headline)
                                    .foregroundStyle(.primary)
                                if !entry.subtitle.isEmpty {
                                    Text(entry.subtitle)
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                        .lineLimit(1)
                                }
                            }
                        }
                        .swipeActions(edge: .trailing) {
                            if mode == .favorites {
                                Button("Remove", role: .destructive) {
                                    store.toggleFavorite(entry)
                                }
                            }
                        }
                    }
                    .listStyle(.plain)
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }
                }
            }
        }
    }
}
