import SwiftUI

struct TripHistoryView: View {
    @ObservedObject var store: TripHistoryStore
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Group {
                if store.trips.isEmpty {
                    ContentUnavailableView(
                        "No Trips Recorded",
                        systemImage: "map",
                        description: Text("Tap Record on the Navigate screen to track distance, speed, climb, and export GPX 1.1.")
                    )
                } else {
                    List {
                        ForEach(store.trips) { trip in
                            NavigationLink {
                                TripDetailView(trip: trip, store: store)
                            } label: {
                                tripRow(trip)
                            }
                        }
                        .onDelete { offsets in
                            for index in offsets {
                                store.deleteTrip(tripId: store.trips[index].id)
                            }
                        }
                    }
                    .listStyle(.plain)
                }
            }
            .navigationTitle("Trip History")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }
                }
            }
        }
    }

    private func tripRow(_ trip: TripRecord) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(trip.title)
                    .font(.headline)
                    .lineLimit(1)
                Spacer()
                Text(trip.modeLabel)
                    .font(.caption2.bold())
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .background(Color.teal.opacity(0.15), in: Capsule())
                    .foregroundStyle(.teal)
            }
            HStack(spacing: 12) {
                Text(formatDistance(trip.distanceMeters))
                Text(TripHistoryStore.formatCompactDuration(trip.durationSeconds))
                Text(String(format: "%.1f km/h avg", trip.avgSpeedKmh))
                if trip.climbMeters > 0 {
                    Text("+\(trip.climbMeters) m")
                }
            }
            .font(.caption)
            .foregroundStyle(.secondary)
            Text(formatDate(trip.startTimeMs))
                .font(.caption2)
                .foregroundStyle(.tertiary)
        }
        .padding(.vertical, 4)
    }

    private func formatDistance(_ meters: Double) -> String {
        if meters >= 1000 {
            return String(format: "%.2f km", meters / 1000.0)
        }
        return "\(Int(meters.rounded())) m"
    }

    private func formatDate(_ ms: Int64) -> String {
        let df = DateFormatter()
        df.dateStyle = .medium
        df.timeStyle = .short
        return df.string(from: Date(timeIntervalSince1970: Double(ms) / 1000.0))
    }
}

private struct TripDetailView: View {
    let trip: TripRecord
    @ObservedObject var store: TripHistoryStore
    @State private var editedTitle: String
    @State private var showRenameAlert = false

    init(trip: TripRecord, store: TripHistoryStore) {
        self.trip = trip
        self.store = store
        _editedTitle = State(initialValue: trip.title)
    }

    private var gpxShareURL: URL? {
        guard let gpx = TripRecorder.exportPointsToGpx(trip.points, title: trip.title) else { return nil }
        let safeName = trip.id.replacingOccurrences(of: "/", with: "_")
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("\(safeName).gpx")
        do {
            try gpx.write(to: url, atomically: true, encoding: .utf8)
            return url
        } catch {
            return nil
        }
    }

    var body: some View {
        let splits = TripHistoryStore.computeKmSplits(for: trip)
        let badges = TripHistoryStore.computeBadges(for: trip)

        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                summaryGrid

                if !badges.isEmpty {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Highlights")
                            .font(.headline)
                        ForEach(badges) { badge in
                            HStack(spacing: 12) {
                                Text(badge.icon)
                                    .font(.title3)
                                    .frame(width: 32, height: 32)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(badge.title)
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                    Text(badge.value)
                                        .font(.subheadline.bold())
                                    Text(badge.subtitle)
                                        .font(.caption2)
                                        .foregroundStyle(.secondary)
                                }
                                Spacer()
                            }
                            .padding(10)
                            .background(Color.secondary.opacity(0.08), in: RoundedRectangle(cornerRadius: 12))
                        }
                    }
                }

                if !splits.isEmpty {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Kilometer Splits")
                            .font(.headline)
                        ForEach(splits) { split in
                            HStack {
                                Text("KM \(split.kmIndex)")
                                    .font(.caption.bold())
                                    .frame(width: 48, alignment: .leading)
                                Text(String(format: "%.2f km", split.distanceMeters / 1000.0))
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                Spacer()
                                Text(TripHistoryStore.formatCompactDuration(split.durationSeconds))
                                    .font(.caption.monospacedDigit())
                                Text(String(format: "%.1f km/h", split.avgSpeedKmh))
                                    .font(.caption.bold().monospacedDigit())
                                    .frame(width: 68, alignment: .trailing)
                                if split.climbMeters > 0 {
                                    Text("+\(split.climbMeters)m")
                                        .font(.caption2.monospacedDigit())
                                        .foregroundStyle(.orange)
                                        .frame(width: 44, alignment: .trailing)
                                }
                            }
                            .padding(.vertical, 4)
                            Divider()
                        }
                    }
                }

                if let url = gpxShareURL {
                    ShareLink(item: url) {
                        Label("Export GPX 1.1", systemImage: "square.and.arrow.up")
                            .font(.subheadline.bold())
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 10)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(.teal)
                }
            }
            .padding()
        }
        .navigationTitle(trip.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button("Rename") {
                    editedTitle = trip.title
                    showRenameAlert = true
                }
            }
        }
        .alert("Rename Trip", isPresented: $showRenameAlert) {
            TextField("Trip title", text: $editedTitle)
            Button("Save") {
                store.updateTitle(tripId: trip.id, newTitle: editedTitle)
            }
            Button("Cancel", role: .cancel) {}
        }
    }

    private var summaryGrid: some View {
        let cols = [GridItem(.flexible()), GridItem(.flexible())]
        return LazyVGrid(columns: cols, spacing: 10) {
            statCard(title: "Distance", value: String(format: "%.2f km", trip.distanceMeters / 1000.0))
            statCard(title: "Duration", value: TripHistoryStore.formatCompactDuration(trip.durationSeconds))
            statCard(title: "Avg Speed", value: String(format: "%.1f km/h", trip.avgSpeedKmh))
            statCard(title: "Max Speed", value: "\(trip.maxSpeedKmh) km/h")
            statCard(title: "Climb", value: "+\(trip.climbMeters) m")
            statCard(title: "Descent", value: "-\(trip.descentMeters) m")
        }
    }

    private func statCard(title: String, value: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title)
                .font(.caption)
                .foregroundStyle(.secondary)
            Text(value)
                .font(.headline.monospacedDigit())
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .background(Color.secondary.opacity(0.08), in: RoundedRectangle(cornerRadius: 12))
    }
}
