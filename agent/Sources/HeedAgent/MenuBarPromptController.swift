import AppKit
import Combine
import SwiftUI

/// The fallback prompt UI: a menu-bar badge that lights up while a prompt is
/// pending, and a popover that holds the prompt until it is answered (Focus
/// modes can silently swallow notifications). Thin AppKit glue — every
/// decision lives in `PromptCenter`.
@MainActor
public final class MenuBarPromptController {
    private let center: PromptCenter
    private let statusItem: NSStatusItem
    private let popover = NSPopover()
    private var pendingObservation: AnyCancellable?

    /// Creates the status item and popover for a prompt center.
    public init(center: PromptCenter) {
        self.center = center
        statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        popover.behavior = .transient
        popover.contentViewController = NSHostingController(rootView: PromptPopoverView(center: center))
        statusItem.button?.target = self
        statusItem.button?.action = #selector(togglePopover)
        pendingObservation = center.$pending.sink { [weak self] pending in
            // `$pending` emits before the property changes; read the value
            // it carries rather than the center.
            MainActor.assumeIsolated { self?.updateBadge(hasPending: pending != nil) }
        }
        updateBadge(hasPending: center.pending != nil)
    }

    /// Opens the popover next to the status item.
    public func showPopover() {
        guard let button = statusItem.button, !popover.isShown else { return }
        NSApp.activate(ignoringOtherApps: true)
        popover.show(relativeTo: button.bounds, of: button, preferredEdge: .minY)
    }

    @objc private func togglePopover() {
        if popover.isShown {
            popover.performClose(nil)
        } else {
            showPopover()
        }
    }

    private func updateBadge(hasPending: Bool) {
        guard let button = statusItem.button else { return }
        let symbol = hasPending ? "bell.badge.fill" : "bell"
        button.image = NSImage(systemSymbolName: symbol, accessibilityDescription: "Heed check-in")
        button.title = hasPending ? " 1" : ""
    }
}

/// The popover content: the pending prompt, a reply field, and one-tap
/// replies; or a short note when nothing is pending.
struct PromptPopoverView: View {
    @ObservedObject var center: PromptCenter
    @State private var notes = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            if let prompt = center.pending {
                Text(prompt.text).font(.headline)
                if let window = prompt.awayWindow {
                    Text("Away \(window.start.formatted(date: .omitted, time: .shortened)) – \(window.end.formatted(date: .omitted, time: .shortened))")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                TextField("What are you working on?", text: $notes)
                    .onSubmit(send)
                HStack {
                    Button("Send", action: send)
                        .keyboardShortcut(.defaultAction)
                    Button("Snooze 15") { answer(.snooze15) }
                    Menu("In a meeting") {
                        ForEach(PromptAnswer.meetingDurations, id: \.self) { minutes in
                            Button("\(minutes) min") { answer(.inMeeting(durationMinutes: minutes)) }
                        }
                    }
                }
                if let error = center.lastError {
                    Text(Self.message(for: error))
                        .font(.caption)
                        .foregroundStyle(.red)
                }
            } else {
                Text("No check-in pending.")
            }
        }
        .padding()
        .frame(width: 320)
    }

    private func send() {
        answer(.checkIn(notes: notes))
    }

    private func answer(_ answer: PromptAnswer) {
        Task {
            if await center.answer(answer) == .answered {
                notes = ""
            }
        }
    }

    private static func message(for error: PromptAnswerError) -> String {
        switch error {
        case .emptyNotes: "Type a quick note first."
        case .unsupportedMeetingDuration: "That meeting length is not supported."
        case .unauthorized: "The Studio rejected the API key."
        case .rejectedByService: "The Studio rejected that answer."
        case .apiKeyUnavailable: "The API key could not be read."
        case .unreachable: "The Studio is unreachable; try again."
        }
    }
}
