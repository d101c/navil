import SwiftUI

struct BandHomeTabView: View {
    @EnvironmentObject private var navEngine: NavigationEngine
    @EnvironmentObject private var bleManager: MiBandBLEManager
    let onOpenTab: (NavilTab) -> Void

    @AppStorage(NavilPalette.darkModeKey) private var appDarkMode: Bool = false
    @AppStorage("hud_without_route") private var hudWithoutRoute: Bool = false
    @AppStorage("auto_screen_off") private var autoScreenOff: Bool = false
    @AppStorage(VoiceGuidanceService.enabledKey) private var voiceGuidanceEnabled: Bool = false
    @AppStorage("arrows_only") private var arrowsOnly: Bool = false
    @AppStorage("directional_vibration") private var directionalVibration: Bool = true
    @AppStorage("call_sync_enabled") private var callSyncEnabled: Bool = false
    @AppStorage("imperial_units") private var imperialUnits: Bool = false
    @AppStorage("band_map_zoom") private var bandMapZoom: Int = NavilConstants.bandMapZoomDefault
    @AppStorage("speed_limit_kmh") private var speedLimitKmh: Int = 0
    @AppStorage("band_orientation") private var bandOrientation: String = "portrait"
    @State private var showHowToConnect: Bool = false
    @State private var showActivityLog: Bool = false

    private var palette: NavilPalette { NavilPalette(isDark: appDarkMode) }
    private let bandBg = NavilPalette.bandBg
    private let bandCard = NavilPalette.bandCard
    private let bandMint = NavilPalette.bandMint

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                connectionHeaderCard

                bandPreviewSection

                VStack(alignment: .leading, spacing: 8) {
                    NavilSectionHeader(title: "Navigation", palette: palette)
                    navigationSettingsCard
                }

                VStack(alignment: .leading, spacing: 8) {
                    NavilSectionHeader(title: "Alerts & Calls", palette: palette)
                    alertsSettingsCard
                }

                VStack(alignment: .leading, spacing: 8) {
                    NavilSectionHeader(title: "Appearance", palette: palette)
                    appearanceCard
                }

                activityLogCard
            }
            .padding(16)
        }
        .background(palette.pageBg)
        .alert("How to use on iOS", isPresented: $showHowToConnect) {
            Button("Close", role: .cancel) {}
        } message: {
            Text(
                "1. Paste your 32-hex authKey in Settings once.\n" +
                    "2. Tap Connect here.\n" +
                    "3. Search a place or paste a Google Maps link in Navigate.\n" +
                    "4. Tap Install / Update RPK to install the bundled Navil RPK."
            )
        }
    }

    private var connectionHeaderCard: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 10) {
                Image(systemName: "location.north.fill")
                    .font(.system(size: 13, weight: .bold))
                    .foregroundStyle(palette.onInk)
                    .frame(width: 28, height: 28)
                    .background(palette.ink, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                    .accessibilityHidden(true)

                Text("Navil")
                    .font(.title3.bold())
                    .foregroundStyle(palette.ink)

                Spacer()

                HStack(spacing: 6) {
                    Circle()
                        .fill(bleManager.isAuthenticated ? palette.teal : palette.muted)
                        .frame(width: 7, height: 7)
                    Text(bleManager.isAuthenticated ? "Connected" : "Disconnected")
                        .font(.caption.weight(.medium))
                        .foregroundStyle(bleManager.isAuthenticated ? palette.teal : palette.muted)
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 5)
                .background(
                    bleManager.isAuthenticated ? palette.tealSoft : palette.surfaceMuted,
                    in: Capsule()
                )
            }

            HStack(alignment: .center, spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(bleManager.connectedDeviceName ?? bleManager.pairingInfo?.deviceName ?? "Xiaomi Smart Band 9")
                        .font(.headline)
                        .foregroundStyle(palette.ink)
                        .lineLimit(1)

                    Text(telemetryLine)
                        .font(.caption.monospacedDigit())
                        .foregroundStyle(palette.muted)
                        .lineLimit(1)
                }

                Spacer()

                if bleManager.isAuthenticated {
                    Button("Disconnect") {
                        bleManager.disconnect()
                    }
                    .buttonStyle(NavilSecondaryButtonStyle(palette: palette, compact: true))
                } else {
                    Button("Connect") {
                        if bleManager.pairingInfo != nil {
                            bleManager.connectDirectly()
                        } else {
                            onOpenTab(.settings)
                        }
                    }
                    .buttonStyle(NavilPrimaryButtonStyle(palette: palette, compact: true))
                }
            }
        }
        .padding(16)
        .navilCard(palette: palette)
    }

    private var bandPreviewSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            NavilSectionHeader(title: "Band Preview", palette: palette, trailing: "192x490")

            VStack(spacing: 14) {
                HStack(alignment: .top, spacing: 14) {
                    bandPreview
                        .frame(width: 126, height: 296)

                    VStack(spacing: 0) {
                        telemetryRow(
                            label: "Status",
                            value: bleManager.isAuthenticated ? "Active" : "Standby",
                            valueColor: bleManager.isAuthenticated ? palette.teal : palette.muted
                        )
                        telemetryRow(
                            label: "Battery",
                            value: bleManager.isAuthenticated
                                ? bleManager.batteryPercent.map { "\($0)%" } ?? "-"
                                : "-"
                        )
                        telemetryRow(
                            label: "Firmware",
                            value: bleManager.isAuthenticated
                                ? bleManager.firmwareVersion ?? "-"
                                : "-"
                        )
                        telemetryRow(
                            label: "Display",
                            value: bandOrientation == "landscape" ? "Landscape" : "Portrait"
                        )
                        telemetryRow(
                            label: "RPK",
                            value: rpkVersionText,
                            valueColor: rpkVersionColor,
                            showsDivider: false
                        )

                        Spacer(minLength: 8)

                        Button {
                            bleManager.launchBandApp()
                        } label: {
                            Text("Open on band")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(NavilSecondaryButtonStyle(palette: palette, compact: true))
                        .disabled(!bleManager.isAuthenticated)

                        Spacer().frame(height: 8)

                        Button {
                            if bleManager.isAuthenticated {
                                Task { await bleManager.installBundledRpk() }
                            } else {
                                onOpenTab(.settings)
                            }
                        } label: {
                            Text(rpkButtonLabel)
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(NavilPrimaryButtonStyle(palette: palette, compact: true))
                        .disabled(bleManager.isInstallingRpk)
                    }
                    .frame(height: 296)
                }

                if hasRpkUpdate {
                    HStack(spacing: 8) {
                        Image(systemName: "arrow.triangle.2.circlepath.circle.fill")
                            .font(.subheadline)
                            .foregroundStyle(palette.warning)
                        Text(rpkUpdateNoticeText)
                            .font(.caption.weight(.medium))
                            .foregroundStyle(palette.ink)
                        Spacer(minLength: 0)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                    .background(palette.surfaceMuted, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                }

                NavilHairline(palette: palette)

                HStack(spacing: 8) {
                    orientSegment(label: "Portrait", value: "portrait")
                    orientSegment(label: "Landscape", value: "landscape")
                }

                Button {
                    showHowToConnect = true
                } label: {
                    Label("How to connect", systemImage: "questionmark.circle")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(NavilSecondaryButtonStyle(palette: palette, compact: true))
            }
            .padding(14)
            .navilCard(palette: palette)
        }
    }

    private var isBandAppInstalled: Bool {
        bleManager.appFingerprints[NavilConstants.bandPackage] != nil
    }

    private var hasRpkUpdate: Bool {
        isBandAppInstalled && bleManager.installedRpkVersionCode < NavilConstants.bundledRpkVersionCode
    }

    private var rpkVersionText: String {
        if !isBandAppInstalled {
            return "v\(NavilConstants.bundledRpkVersionName) ready"
        }
        if bleManager.installedRpkVersionCode >= NavilConstants.bundledRpkVersionCode {
            return "v\(bleManager.installedRpkVersionName ?? NavilConstants.bundledRpkVersionName)"
        }
        if let installed = bleManager.installedRpkVersionName, !installed.isEmpty {
            return "v\(installed) → v\(NavilConstants.bundledRpkVersionName)"
        }
        return "Update → v\(NavilConstants.bundledRpkVersionName)"
    }

    private var rpkVersionColor: Color {
        if hasRpkUpdate { return palette.warning }
        return isBandAppInstalled ? palette.teal : palette.muted
    }

    private var rpkButtonLabel: String {
        if bleManager.isInstallingRpk { return "Installing..." }
        return hasRpkUpdate ? "Update RPK" : "Install RPK"
    }

    private var rpkUpdateNoticeText: String {
        if let installed = bleManager.installedRpkVersionName, !installed.isEmpty {
            return "New RPK v\(NavilConstants.bundledRpkVersionName) available (installed v\(installed))."
        }
        return "New RPK v\(NavilConstants.bundledRpkVersionName) available. Tap Update RPK."
    }

    private func telemetryRow(
        label: String,
        value: String,
        valueColor: Color? = nil,
        showsDivider: Bool = true
    ) -> some View {
        VStack(spacing: 0) {
            HStack {
                Text(label)
                    .font(.caption)
                    .foregroundStyle(palette.muted)
                Spacer()
                Text(value)
                    .font(.caption.weight(.semibold).monospacedDigit())
                    .foregroundStyle(valueColor ?? palette.ink)
                    .lineLimit(1)
            }
            .frame(minHeight: 34)
            if showsDivider {
                NavilHairline(palette: palette)
            }
        }
    }

    private var navigationSettingsCard: some View {
        VStack(spacing: 0) {
            settingToggleRow(
                title: "HUD without route",
                subtitle: "Speed & heading without active route",
                isOn: $hudWithoutRoute
            )
            settingToggleRow(
                title: "Auto screen-off",
                subtitle: "Sleep on straight roads, wake <= 120 m before turns",
                isOn: $autoScreenOff
            )
            settingToggleRow(
                title: "Voice guidance",
                subtitle: "Spoken turn and off-route alerts",
                isOn: $voiceGuidanceEnabled
            )
            settingToggleRow(
                title: "Arrows only",
                subtitle: "Skip band map uploads to save battery",
                isOn: $arrowsOnly
            )

            NavilRow(palette: palette) {
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Band map zoom")
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(palette.ink)
                        Text("Higher values show tighter street detail")
                            .font(.caption)
                            .foregroundStyle(palette.muted)
                    }
                    Spacer()
                    Picker("Zoom", selection: $bandMapZoom) {
                        Text("16").tag(16)
                        Text("17").tag(17)
                        Text("18").tag(18)
                    }
                    .pickerStyle(.segmented)
                    .frame(maxWidth: 132)
                }
            }

            NavilRow(palette: palette) {
                HStack(spacing: 12) {
                    Text("Speed units")
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(palette.ink)
                    Spacer()
                    Toggle("Use mph", isOn: $imperialUnits)
                        .labelsHidden()
                        .tint(palette.teal)
                    Text(imperialUnits ? "mph" : "km/h")
                        .font(.caption.weight(.semibold).monospacedDigit())
                        .foregroundStyle(palette.muted)
                        .frame(width: 38, alignment: .trailing)
                }
            }

            NavilRow(palette: palette, showsDivider: false) {
                HStack(spacing: 12) {
                    Text("Speed limit alert")
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(palette.ink)
                    Spacer()
                    Menu {
                        Button("Off") { speedLimitKmh = 0 }
                        Button("40 km/h") { speedLimitKmh = 40 }
                        Button("60 km/h") { speedLimitKmh = 60 }
                        Button("80 km/h") { speedLimitKmh = 80 }
                        Button("100 km/h") { speedLimitKmh = 100 }
                    } label: {
                        HStack(spacing: 6) {
                            Text(speedLimitKmh > 0 ? "\(speedLimitKmh) km/h" : "Off")
                                .font(.subheadline.weight(.medium).monospacedDigit())
                                .foregroundStyle(palette.ink)
                            Image(systemName: "chevron.up.chevron.down")
                                .font(.caption2)
                                .foregroundStyle(palette.muted)
                        }
                        .padding(.horizontal, 12)
                        .frame(minHeight: 36)
                        .background(
                            palette.surfaceMuted,
                            in: RoundedRectangle(cornerRadius: NavilRadius.control, style: .continuous)
                        )
                    }
                }
            }
        }
        .padding(.horizontal, 16)
        .navilCard(palette: palette)
    }

    private var alertsSettingsCard: some View {
        VStack(spacing: 0) {
            settingToggleRow(
                title: "Directional buzz",
                subtitle: "2x left, long right, 3x U-turn",
                isOn: $directionalVibration
            )

            NavilRow(palette: palette, showsDivider: false) {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Call alert sync")
                                .font(.subheadline.weight(.medium))
                                .foregroundStyle(palette.ink)
                            Text("iOS sandboxing blocks reading 3rd-party call notifications automatically.")
                                .font(.caption)
                                .foregroundStyle(palette.muted)
                        }
                        Spacer()
                        Toggle("Call alert sync", isOn: $callSyncEnabled)
                            .labelsHidden()
                            .tint(palette.teal)
                    }

                    Button {
                        bleManager.sendCallAlert(state: "ringing", caller: "Test Caller", app: "Phone")
                        Task { @MainActor in
                            try? await Task.sleep(nanoseconds: 2_500_000_000)
                            bleManager.sendCallAlert(state: "end", caller: "Test Caller", app: "Phone")
                        }
                    } label: {
                        Label("Test Call Alert", systemImage: "phone.arrow.down.left")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(NavilSecondaryButtonStyle(palette: palette, compact: true))
                    .disabled(!bleManager.isAuthenticated)
                }
            }
        }
        .padding(.horizontal, 16)
        .navilCard(palette: palette)
    }

    private var appearanceCard: some View {
        VStack(spacing: 0) {
            settingToggleRow(
                title: "Dark Mode",
                subtitle: "High-contrast dark interface for night rides",
                isOn: $appDarkMode,
                showsDivider: false
            )
        }
        .padding(.horizontal, 16)
        .navilCard(palette: palette)
    }

    private var activityLogCard: some View {
        DisclosureGroup(isExpanded: $showActivityLog) {
            VStack(alignment: .leading, spacing: 4) {
                if bleManager.logs.isEmpty {
                    Text("No activity yet.")
                        .font(.caption.monospaced())
                        .foregroundStyle(palette.muted)
                        .padding(.top, 8)
                } else {
                    ForEach(Array(bleManager.logs.prefix(60).enumerated()), id: \.offset) { _, line in
                        Text(line)
                            .font(.caption2.monospaced())
                            .foregroundStyle(palette.muted)
                            .lineLimit(2)
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.top, 4)
        } label: {
            HStack {
                Text("Recent activity")
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(palette.ink)
                Spacer()
                Text("\(bleManager.logs.count)")
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(palette.muted)
            }
            .frame(minHeight: 32)
        }
        .tint(palette.muted)
        .padding(16)
        .navilCard(palette: palette)
    }

    private func settingToggleRow(
        title: String,
        subtitle: String,
        isOn: Binding<Bool>,
        showsDivider: Bool = true
    ) -> some View {
        NavilRow(palette: palette, showsDivider: showsDivider) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(palette.ink)
                    Text(subtitle)
                        .font(.caption)
                        .foregroundStyle(palette.muted)
                }
                Spacer()
                Toggle(title, isOn: isOn)
                    .labelsHidden()
                    .tint(palette.teal)
            }
        }
    }

    private var bandPreview: some View {
        let isLandscape = bandOrientation == "landscape"
        let speed = navEngine.speedKmh
        let dist = navEngine.currentStep?.formattedDistance ?? "-- m"
        let arrowIcon = navEngine.currentStep?.maneuver.systemImageName ?? "arrow.up"
        let status = navEngine.isNavigating
            ? HudFormatter.formatStatus(
                etaSeconds: navEngine.etaSeconds,
                remainingMeters: navEngine.remainingDistanceMeters,
                isOffRoute: navEngine.isOffRoute,
                offRouteMeters: navEngine.offRouteMeters
            )
            : (bleManager.isAuthenticated ? "Connected" : "Standby")
        let statusLine = status.isEmpty ? "Live" : status
        let statusColor = (navEngine.isNavigating && navEngine.isOffRoute)
            ? Color(red: 0xF8 / 255, green: 0x71 / 255, blue: 0x71 / 255)
            : bandMint

        let isStandby = !navEngine.isNavigating && !(hudWithoutRoute && bleManager.isAuthenticated)

        return ZStack {
            RoundedRectangle(cornerRadius: 42, style: .continuous)
                .fill(bandBg)
                .overlay(
                    RoundedRectangle(cornerRadius: 42, style: .continuous)
                        .stroke(Color(white: 0.20), lineWidth: 2.5)
                )

            if isStandby {
                VStack(spacing: 8) {
                    Image(systemName: "location.north.fill")
                        .font(.system(size: 22, weight: .bold))
                        .foregroundStyle(.white)
                        .frame(width: 48, height: 48)
                        .background(bandCard, in: Circle())
                    Text(currentClock)
                        .font(.system(size: 32, weight: .bold).monospacedDigit())
                        .foregroundStyle(.white)
                    Text("Navil")
                        .font(.system(size: 12, weight: .bold))
                        .foregroundStyle(Color(white: 0.9))
                    Text("Ready to navigate")
                        .font(.system(size: 9))
                        .foregroundStyle(Color(white: 0.65))
                    Text(bleManager.isAuthenticated ? "Connected" : "Standby")
                        .font(.system(size: 9, weight: .medium))
                        .foregroundStyle(bandMint)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 4)
                        .background(bandCard, in: Capsule())
                }
            } else if !isLandscape {
                ZStack(alignment: .top) {
                    if let mapImg = bleManager.latestDarkMapImage {
                        Image(uiImage: mapImg)
                            .resizable()
                            .scaledToFill()
                            .frame(width: 116, height: 196)
                            .clipped()
                    }

                    VStack(spacing: 0) {
                        Text(currentClock)
                            .font(.system(size: 10, weight: .bold).monospacedDigit())
                            .foregroundStyle(Color(white: 0.9))
                            .padding(.horizontal, 10)
                            .padding(.vertical, 4)
                            .background(bandBg.opacity(0.84), in: Capsule())
                            .padding(.top, 12)

                        Spacer()

                        Image(systemName: arrowIcon)
                            .font(.system(size: 42, weight: .bold))
                            .foregroundStyle(.white)

                        Spacer()

                        HStack(alignment: .lastTextBaseline, spacing: 4) {
                            Text("\(speed)")
                                .font(.system(size: 18, weight: .bold).monospacedDigit())
                                .foregroundStyle(.white)
                            Text("km/h")
                                .font(.system(size: 10, weight: .bold))
                                .foregroundStyle(Color(red: 0xCC / 255, green: 0xFB / 255, blue: 0xF1 / 255))
                        }
                        .padding(.horizontal, 14)
                        .padding(.vertical, 6)
                        .background(NavilPalette(isDark: false).teal.opacity(0.95), in: Capsule())
                        .padding(.bottom, 10)

                        VStack(spacing: 5) {
                            if navEngine.isNavigating && navEngine.turnProgress >= 0 {
                                GeometryReader { bar in
                                    ZStack(alignment: .leading) {
                                        Capsule()
                                            .fill(Color(white: 0.16))
                                        Capsule()
                                            .fill(navEngine.isOffRoute ? palette.danger : NavilPalette(isDark: false).teal)
                                            .frame(width: max(6, bar.size.width * CGFloat(navEngine.turnProgress) / 100.0))
                                    }
                                }
                                .frame(height: 3)
                                .padding(.horizontal, 12)
                            }
                            Text(dist)
                                .font(.system(size: 22, weight: .bold).monospacedDigit())
                                .foregroundStyle(.white)
                            Text(statusLine)
                                .font(.system(size: 9).monospacedDigit())
                                .foregroundStyle(statusColor)
                                .lineLimit(1)
                        }
                        .frame(maxWidth: .infinity)
                        .frame(height: 96)
                        .background(bandCard, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
                    }
                }
                .padding(5)
                .clipShape(RoundedRectangle(cornerRadius: 38, style: .continuous))
            } else {
                ZStack(alignment: .top) {
                    if let mapImg = bleManager.latestDarkMapImage {
                        Image(uiImage: mapImg)
                            .resizable()
                            .scaledToFill()
                            .frame(width: 116, height: 124)
                            .clipped()
                    }

                    VStack(spacing: 8) {
                        Image(systemName: arrowIcon)
                            .font(.system(size: 38, weight: .bold))
                            .foregroundStyle(.white)
                            .rotationEffect(.degrees(90))
                            .frame(height: 104)

                        VStack(spacing: 5) {
                            Text(dist)
                                .font(.system(size: 18, weight: .bold).monospacedDigit())
                                .foregroundStyle(.white)
                            Text("\(speed) km/h")
                                .font(.system(size: 11, weight: .bold).monospacedDigit())
                                .foregroundStyle(bandMint)
                            Text(currentClock)
                                .font(.system(size: 10).monospacedDigit())
                                .foregroundStyle(Color(white: 0.65))
                        }
                        .rotationEffect(.degrees(90))
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background(bandCard, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
                    }
                }
                .padding(5)
                .clipShape(RoundedRectangle(cornerRadius: 38, style: .continuous))
            }
        }
    }

    private func orientSegment(label: String, value: String) -> some View {
        let active = bandOrientation == value
        return Button {
            bandOrientation = value
            if bleManager.isAuthenticated && (navEngine.isNavigating || hudWithoutRoute) {
                let statusText = navEngine.isNavigating
                    ? HudFormatter.formatStatus(
                        etaSeconds: navEngine.etaSeconds,
                        remainingMeters: navEngine.remainingDistanceMeters,
                        isOffRoute: navEngine.isOffRoute,
                        offRouteMeters: navEngine.offRouteMeters
                    )
                    : ""
                bleManager.sendNavVector(
                    speedKmh: navEngine.speedKmh,
                    distance: navEngine.currentStep?.formattedDistance ?? "-- m",
                    street: navEngine.currentStep?.streetName ?? "",
                    maneuver: navEngine.currentStep?.maneuver.velaKey ?? "STRAIGHT",
                    vibrate: false,
                    orientation: value,
                    statusText: statusText,
                    progress: navEngine.isNavigating ? navEngine.turnProgress : -1,
                    offRoute: navEngine.isOffRoute
                )
            }
        } label: {
            Text(label)
                .font(.caption.weight(.semibold))
                .foregroundStyle(active ? palette.onTeal : palette.ink)
                .frame(maxWidth: .infinity, minHeight: 44)
                .background(
                    active ? palette.teal : palette.surfaceMuted,
                    in: RoundedRectangle(cornerRadius: NavilRadius.control, style: .continuous)
                )
                .overlay(
                    RoundedRectangle(cornerRadius: NavilRadius.control, style: .continuous)
                        .stroke(active ? Color.clear : palette.border, lineWidth: 1)
                )
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(active ? .isSelected : [])
    }

    private static let clockFormatter: DateFormatter = {
        let df = DateFormatter()
        df.dateFormat = "HH:mm"
        return df
    }()

    private var currentClock: String {
        Self.clockFormatter.string(from: Date())
    }

    private var telemetryLine: String {
        if bleManager.isAuthenticated {
            var parts: [String] = []
            if let bat = bleManager.batteryPercent {
                parts.append("\(bat)%")
            }
            if let fw = bleManager.firmwareVersion, !fw.isEmpty {
                parts.append("FW \(fw)")
            }
            if !parts.isEmpty {
                return parts.joined(separator: " · ")
            }
            if let mac = bleManager.pairingInfo?.macAddress {
                return mac
            }
            return "Ready"
        }
        if let mac = bleManager.pairingInfo?.macAddress {
            return "Saved · \(mac)"
        }
        return bleManager.connectionStatus
    }
}
