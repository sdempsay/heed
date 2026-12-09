import Foundation

/// Evaluates the backend's working-hours windows (HTTP-CONTRACT.md
/// `config.workingHours`) against a moment in time, in the configured zone.
public enum WorkingHours {
    private static let dayNames = [
        "SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY",
    ]

    /// True when `date` falls in any window: its weekday is listed and the
    /// local time is at or after `start` and before `end`. Windows whose
    /// times cannot be parsed never match.
    public static func contains(_ date: Date, in config: AgentConfig) -> Bool {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: config.timeZone) ?? .current
        let parts = calendar.dateComponents([.weekday, .hour, .minute], from: date)
        guard let weekday = parts.weekday, let hour = parts.hour, let minute = parts.minute else {
            return false
        }
        let day = dayNames[weekday - 1]
        let minuteOfDay = hour * 60 + minute
        return config.workingHours.contains { window in
            guard window.days.contains(day),
                  let start = minutes(from: window.start),
                  let end = minutes(from: window.end) else { return false }
            return start <= minuteOfDay && minuteOfDay < end
        }
    }

    /// Parses `HH:mm` into minutes after midnight.
    private static func minutes(from text: String) -> Int? {
        let pieces = text.split(separator: ":")
        guard pieces.count == 2,
              let hour = Int(pieces[0]), let minute = Int(pieces[1]),
              (0...24).contains(hour), (0..<60).contains(minute) else { return nil }
        return hour * 60 + minute
    }
}
