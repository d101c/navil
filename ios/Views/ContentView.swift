import SwiftUI

enum NavilTab: Hashable {
    case home
    case navigation
    case settings
}

struct ContentView: View {
    @AppStorage(NavilPalette.darkModeKey) private var appDarkMode: Bool = false
    @EnvironmentObject private var navEngine: NavigationEngine
    @State private var selectedTab: NavilTab = .home

    private var palette: NavilPalette { NavilPalette(isDark: appDarkMode) }

    var body: some View {
        TabView(selection: $selectedTab) {
            BandHomeTabView { tab in
                selectedTab = tab
            }
            .tag(NavilTab.home)
            .toolbarBackground(palette.surface, for: .tabBar)
            .toolbarBackground(.visible, for: .tabBar)
            .tabItem {
                Label("Band", systemImage: "applewatch.radiowaves.left.and.right")
            }

            NavigationTabView()
                .tag(NavilTab.navigation)
                .toolbarBackground(palette.surface, for: .tabBar)
                .toolbarBackground(.visible, for: .tabBar)
                .tabItem {
                    Label("Navigate", systemImage: "map.fill")
                }

            BandSetupTabView()
                .tag(NavilTab.settings)
                .toolbarBackground(palette.surface, for: .tabBar)
                .toolbarBackground(.visible, for: .tabBar)
                .tabItem {
                    Label("Settings", systemImage: "gearshape.fill")
                }
        }
        .tint(palette.teal)
        .preferredColorScheme(appDarkMode ? .dark : .light)
        // Sent by the share extension: navil://share?text=...
        .onOpenURL { url in
            guard url.scheme == "navil", url.host == "share",
                  let text = URLComponents(url: url, resolvingAgainstBaseURL: false)?
                      .queryItems?.first(where: { $0.name == "text" })?.value
            else { return }
            selectedTab = .navigation
            Task { await navEngine.searchSharedPlace(text) }
        }
    }
}
