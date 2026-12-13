import AppKit
import OSLog
import SwiftUI

/// The Entry menu: copying the selected entry's fields, opening its URL, and auto-typing it,
/// with KeePassXC's Mac shortcuts. The entry list's right-click menu shows the same shortcuts.
///
/// ⌘C belongs to Edit › Copy, so Copy Password takes it only while the entry list has the
/// keyboard focus (the list itself has nothing to copy, so Edit › Copy is off then). Anywhere
/// else, in the search field, the editor, or text selected in the entry, ⌘C copies text as usual.
///
/// SwiftUI gets this wrong for text selected in the entry: a selectable `Text` is an AppKit text
/// view underneath, but selecting in it doesn't give it the keyboard focus, so Edit › Copy never
/// reaches it (the system beeps) while its right-click Copy works. So ⌘C stays on while an entry
/// is shown and decides when it's pressed: the password if the entry list has the focus, else
/// whatever has the focus copies its own selection, else the text view holding a selection.
struct EntryActions {
    let copyUsername: @MainActor () -> Void
    let copyPassword: @MainActor () -> Void
    let copyURL: @MainActor () -> Void
    let openURL: @MainActor () -> Void
    let autoType: @MainActor () -> Void
    /// Whether the entry list has the keyboard focus, so ⌘C copies the password.
    let listFocused: Bool
}

extension FocusedValues {
    /// Set by the browser while an entry is selected; nil (and the menu's items off) otherwise.
    @Entry var entryActions: EntryActions?
}

struct EntryCommands: Commands {
    @FocusedValue(\.entryActions) private var actions

    var body: some Commands {
        CommandMenu("Entry") {
            Button("Copy Username") { actions?.copyUsername() }
                .keyboardShortcut("b", modifiers: .command)
                .disabled(actions == nil)
            Button("Copy Password") {
                if actions?.listFocused == true, Self.listHasKeyboardFocus {
                    actions?.copyPassword()
                } else {
                    Self.copySelectedText()
                }
            }
                .keyboardShortcut("c", modifiers: .command)
                .disabled(actions == nil)
            Button("Copy URL") { actions?.copyURL() }
                .keyboardShortcut("u", modifiers: [.command, .shift])
                .disabled(actions == nil)
            Button("Open URL") { actions?.openURL() }
                .keyboardShortcut("u", modifiers: .command)
                .disabled(actions == nil)
            Divider()
            Button("Perform Auto-Type") { actions?.autoType() }
                .keyboardShortcut("v", modifiers: [.command, .shift])
                .disabled(actions == nil)
        }
    }

    /// Whether AppKit's first responder is a list (SwiftUI's `List` is a table view underneath).
    @MainActor private static var listHasKeyboardFocus: Bool {
        NSApp.keyWindow?.firstResponder is NSTableView
    }

    /// The text view holding a selection, preferring the one with the keyboard focus (a field
    /// being typed in), else any in the window (selected but never focused, see above); failing
    /// both, Edit › Copy for whatever has the focus, which beeps if nothing takes it. The text
    /// views come first because SwiftUI's own views may answer Copy without copying anything.
    @MainActor private static func copySelectedText() {
        let window = NSApp.keyWindow
        if let text = window?.firstResponder as? NSTextView, hasSelection(text) {
            text.copy(nil)
        } else if let view = window?.contentView, let text = textViewWithSelection(in: view) {
            text.copy(nil)
        } else if !NSApp.sendAction(#selector(NSText.copy(_:)), to: nil, from: nil) {
            // Which kind of view had the focus (a class name, never any text), to see why.
            Logger(subsystem: "mn.lls.pocketkeepass", category: "copy")
                .notice("⌘C found nothing to copy; focus: \(String(describing: window?.firstResponder.map { type(of: $0) }), privacy: .public)")
            NSSound.beep()
        }
    }

    private static func hasSelection(_ text: NSTextView) -> Bool {
        text.selectedRanges.contains { $0.rangeValue.length > 0 }
    }

    private static func textViewWithSelection(in view: NSView) -> NSTextView? {
        if let text = view as? NSTextView, hasSelection(text) {
            return text
        }
        for subview in view.subviews {
            if let found = textViewWithSelection(in: subview) { return found }
        }
        return nil
    }
}
