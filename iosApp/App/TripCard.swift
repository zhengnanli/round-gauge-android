import ActivityKit
import SwiftUI

/// The next turn as a card, which iOS shows on the lock screen, in the Dynamic Island and, since iOS 26, on the screen of a car with CarPlay.
/// The app and its widget (Widget/) both have this file.
struct TripAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        var arrow: Int
        var distance, street, exit, time, arrival: String
        var panel, ink, soft: String // the colors, #rrggbb
    }
    let goal: String
}

struct TripCard: View {
    let turn: TripAttributes.ContentState, old: Bool // old: the app has not told anything for a while
    let small: Bool // in the car

    private var ink: Color { Color(hash: turn.ink) }
    private var soft: Color { Color(hash: turn.soft) }

    var body: some View {
        HStack(spacing: small ? 8 : 14) {
            Image(uiImage: TurnArrow.image(turn.arrow, size: small ? 44 : 56)).opacity(old ? 0.4 : 1).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: small ? 0 : 2) {
                HStack(spacing: 8) {
                    Text(old ? "–" : turn.distance).font(small ? .title3.bold() : .title2.bold()).monospacedDigit()
                    if !turn.exit.isEmpty {
                        Text(small ? turn.exit : "EXIT \(turn.exit)").font(.caption.bold()).fixedSize().padding(.horizontal, 6).padding(.vertical, 2)
                            .background(Color.green.opacity(0.8), in: RoundedRectangle(cornerRadius: 5)).foregroundStyle(.black)
                    }
                }
                Text(turn.street).font(small ? .subheadline.bold() : .headline).lineLimit(small ? 1 : 2)
                Text("\(turn.time)  ·  \(turn.arrival)").font(small ? .caption : .footnote).foregroundStyle(soft).monospacedDigit()
            }
            .lineLimit(1)
            .minimumScaleFactor(0.7)
            Spacer(minLength: 0)
        }
        .foregroundStyle(ink)
        .padding(small ? 8 : 16)
    }
}

extension Color {
    /// #rrggbb
    init(hash: String) {
        let c = UInt32(hash.dropFirst(), radix: 16) ?? 0
        self.init(red: Double(c >> 16) / 255, green: Double(c >> 8 & 255) / 255, blue: Double(c & 255) / 255)
    }
}
