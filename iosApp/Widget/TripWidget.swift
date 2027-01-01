import ActivityKit
import SwiftUI
import WidgetKit

@main
struct RoundGaugeWidgets: WidgetBundle {
    var body: some Widget { TripWidget() }
}

struct TripWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: TripAttributes.self) { c in
            Card(turn: c.state, old: c.isStale)
        } dynamicIsland: { c in
            DynamicIsland {
                DynamicIslandExpandedRegion(.bottom) { TripCard(turn: c.state, old: c.isStale, small: false) }
            } compactLeading: {
                arrow(c.state, 22)
            } compactTrailing: {
                Text(c.isStale ? "–" : c.state.distance).font(.caption.bold()).monospacedDigit()
            } minimal: {
                arrow(c.state, 20)
            }
        }
        .supplementalActivityFamilies([.small]) // for the car, and a watch
    }

    private func arrow(_ turn: TripAttributes.ContentState, _ size: CGFloat) -> some View { Image(uiImage: TurnArrow.image(turn.arrow, size: size)).foregroundStyle(.white) }
}

private struct Card: View {
    @Environment(\.activityFamily) private var family
    let turn: TripAttributes.ContentState, old: Bool

    var body: some View {
        TripCard(turn: turn, old: old, small: family == .small)
            .activityBackgroundTint(Color(hash: turn.panel))
            .activitySystemActionForegroundColor(Color(hash: turn.ink))
    }
}
