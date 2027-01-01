import UIKit

/// The arrow of the next turn on the card, which has no Kotlin. TurnArrow.kt draws the same for the screen and the gauge.
enum TurnArrow {
    /// For the screen; it takes the color of the text
    static func image(_ type: Int, size: CGFloat) -> UIImage {
        UIGraphicsImageRenderer(size: CGSize(width: size, height: size)).image { c in
            c.cgContext.scaleBy(x: size / 64, y: size / 64)
            draw(c.cgContext, type)
        }.withRenderingMode(.alwaysTemplate)
    }

    /// Degrees to the right, for the types of Valhalla
    private static func angle(_ type: Int) -> Double {
        switch type {
        case 9, 18, 20, 23, 37: return 45
        case 16, 19, 21, 24, 38: return -45
        case 10: return 90
        case 15: return -90
        case 11: return 135
        case 14: return -135
        case 12: return 180
        case 13: return -180
        default: return 0
        }
    }

    private static func draw(_ c: CGContext, _ type: Int) { // in a square of 64
        func line(_ width: CGFloat, _ alpha: CGFloat = 1, _ path: (CGMutablePath) -> Void) {
            let p = CGMutablePath()
            path(p)
            c.setLineWidth(width)
            c.setStrokeColor(red: 1, green: 1, blue: 1, alpha: alpha)
            c.addPath(p)
            c.strokePath()
        }
        func fill(_ points: [(CGFloat, CGFloat)]) {
            c.addLines(between: points.map { CGPoint(x: $0.0, y: $0.1) })
            c.closePath()
            c.fillPath()
        }
        func head(_ x: CGFloat, _ y: CGFloat, _ degrees: Double) {
            c.saveGState()
            c.translateBy(x: x, y: y)
            c.rotate(by: degrees * .pi / 180)
            fill([(-15, 2), (0, -16), (15, 2)])
            c.restoreGState()
        }
        c.setFillColor(red: 1, green: 1, blue: 1, alpha: 1)
        c.setLineJoin(.round)
        if (4...6).contains(type) { // the destination: a pin
            c.fillEllipse(in: CGRect(x: 15, y: 7, width: 34, height: 34))
            fill([(17, 32), (32, 60), (47, 32)])
            c.setBlendMode(.clear)
            c.fillEllipse(in: CGRect(x: 25, y: 17, width: 14, height: 14))
            c.setBlendMode(.normal)
            return
        }
        if type == 26 || type == 27 { // roundabout
            line(9) { $0.addArc(center: CGPoint(x: 32, y: 28), radius: 16, startAngle: .pi / 2, endAngle: -.pi, clockwise: true) }
            line(9) { $0.move(to: CGPoint(x: 32, y: 44)); $0.addLine(to: CGPoint(x: 32, y: 62)) }
            head(20, 28, -90)
            return
        }
        if (18...21).contains(type) { // an exit: the road goes on, thin, and the way out is thick
            if type == 19 || type == 21 { c.translateBy(x: 64, y: 0); c.scaleBy(x: -1, y: 1) }
            line(8, 0.44) { $0.move(to: CGPoint(x: 15, y: 62)); $0.addLine(to: CGPoint(x: 15, y: 3)) }
            line(12) {
                $0.move(to: CGPoint(x: 15, y: 62))
                $0.addLine(to: CGPoint(x: 15, y: 50))
                $0.addQuadCurve(to: CGPoint(x: 24, y: 33), control: CGPoint(x: 16, y: 40))
                $0.addLine(to: CGPoint(x: 42, y: 18))
            }
            fill([(61, 3), (54, 34), (31, 7)])
            return
        }
        let a = angle(type)
        if abs(a) == 180 {
            if a > 0 { c.translateBy(x: 64, y: 0); c.scaleBy(x: -1, y: 1) }
            line(9) {
                $0.move(to: CGPoint(x: 46, y: 60))
                $0.addLine(to: CGPoint(x: 46, y: 24))
                $0.addArc(center: CGPoint(x: 32, y: 24), radius: 14, startAngle: 0, endAngle: -.pi, clockwise: true)
                $0.addLine(to: CGPoint(x: 18, y: 40))
            }
            head(18, 40, 180)
            return
        }
        let r = a * .pi / 180, x: Double = 32 - sin(r) * 10, y: Double = a == 0 ? 34 : 32
        let end = CGPoint(x: x + sin(r) * 20, y: y - cos(r) * 20)
        line(9) { $0.move(to: CGPoint(x: x, y: 60)); $0.addLine(to: CGPoint(x: x, y: y)); $0.addLine(to: end) }
        head(end.x, end.y, a)
    }
}
