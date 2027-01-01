import ActivityKit
import Shared
import UIKit

/// Shows and changes the card with the next turn (TripCard.swift) during a drive. On the main thread.
final class TurnCard {
    private var card: Activity<TripAttributes>?
    private var shown: TripAttributes.ContentState?, shownAt = Date.distantPast
    private var refused = false // iOS or the driver does not want it on this trip
    private var work: Task<Void, Never>? // one after the other

    init() { // those of an app that was stopped during a drive
        let left = Activity<TripAttributes>.activities
        work = Task { for a in left { await a.end(nil, dismissalPolicy: .immediate) } }
    }

    /// nil: no drive
    func show(_ turn: TripAttributes.ContentState?, goal: String) {
        guard let turn else {
            if let card { then { await card.end(nil, dismissalPolicy: .immediate) } }
            (card, shown, refused) = (nil, nil, false)
            return
        }
        if let state = card?.activityState, state != .active, state != .stale {
            card = nil
            if state == .dismissed { refused = true } // swiped away
        }
        let content = ActivityContent(state: turn, staleDate: Date().addingTimeInterval(90))
        guard let card else {
            // iOS lets only an app on the screen begin it
            guard !refused, UIApplication.shared.applicationState == .active else { return }
            guard ActivityAuthorizationInfo().areActivitiesEnabled else { refused = true; log("Turn card: Live Activities are off"); return }
            do {
                self.card = try Activity.request(attributes: TripAttributes(goal: goal), content: content)
                log("Turn card: on")
            } catch {
                refused = true
                log("Turn card: \(error)")
            }
            (shown, shownAt) = (turn, Date())
            return
        }
        // At most once a second for the distance alone. The same again keeps a long straight road from looking old
        let age = Date().timeIntervalSince(shownAt), next = turn.arrow != shown?.arrow || turn.street != shown?.street
        guard next || turn != shown && age >= 0.9 || age > 45 else { return }
        (shown, shownAt) = (turn, Date())
        then { await card.update(content) }
    }

    private func then(_ next: @escaping () async -> Void) {
        let before = work
        work = Task { await before?.value; await next() }
    }
}

func log(_ text: String) { Platform_iosKt.log(text: text) }
