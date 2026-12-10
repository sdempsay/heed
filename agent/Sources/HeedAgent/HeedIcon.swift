
import AppKit

/// The Heed mark: a watchful ember eye, deliberately simple enough for the menu bar.
public enum HeedIcon {
    public static func menuBarImage(hasPending: Bool, warning: String?) -> NSImage {
        let image = NSImage(size: NSSize(width: 18, height: 18))
        image.lockFocus()
        defer { image.unlockFocus() }

        let bounds = NSRect(x: 2, y: 4, width: 14, height: 10)
        let eye = NSBezierPath()
        eye.move(to: NSPoint(x: bounds.minX, y: bounds.midY))
        eye.curve(to: NSPoint(x: bounds.midX, y: bounds.maxY), controlPoint1: NSPoint(x: 5, y: 8), controlPoint2: NSPoint(x: 7, y: 14))
        eye.curve(to: NSPoint(x: bounds.maxX, y: bounds.midY), controlPoint1: NSPoint(x: 11, y: 14), controlPoint2: NSPoint(x: 13, y: 8))
        eye.curve(to: NSPoint(x: bounds.midX, y: bounds.minY), controlPoint1: NSPoint(x: 13, y: 10), controlPoint2: NSPoint(x: 11, y: 4))
        eye.curve(to: NSPoint(x: bounds.minX, y: bounds.midY), controlPoint1: NSPoint(x: 7, y: 4), controlPoint2: NSPoint(x: 5, y: 8))
        eye.close()

        (warning == nil ? NSColor(calibratedRed: 0.95, green: 0.28, blue: 0.08, alpha: 1) : .systemOrange).setFill()
        eye.fill()
        NSColor(calibratedRed: 0.08, green: 0.04, blue: 0.03, alpha: 1).setFill()
        NSBezierPath(ovalIn: NSRect(x: 7.5, y: 5.5, width: 3, height: 7)).fill()
        if hasPending {
            NSColor.white.withAlphaComponent(0.9).setFill()
            NSBezierPath(ovalIn: NSRect(x: 8.5, y: 10, width: 1, height: 1)).fill()
        }
        return image
    }
}
