import AppKit
import SwiftUI

/// The Entry menu: copying the selected entry's fields, opening its URL, and auto-typing it,
/// with KeePassXC's Mac shortcuts. The entry list's right-click menu shows the same shortcuts.
///
/// ⌘C belongs to Edit › Copy, so Copy Password takes it only while the entry list has the
/// keyboard focus (the list itself has nothing to copy, so Edit › Copy is off then). Anywhere
/// else, in the search field, the editor, or text selected in the entry, ⌘C copies text as usual.
///
/// SwiftUI's focus state doesn't follow every click: selecting text in the entry (a selectable
/// `Text`) leaves it saying the list has the focus, and ⌘C then copied the password instead of
/// the selection. So the shortcut asks AppKit what has the keyboard focus when it's pressed, and
/// hands ⌘C to Edit › Copy unless that's the list itself.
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
                if Self.listHasKeyboardFocus { actions?.copyPassword() } else { Self.copySelectedText() }
            }
                .keyboardShortcut("c", modifiers: .command)
                .disabled(actions?.listFocused != true)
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

    /// Edit › Copy: whatever has the keyboard focus copies its own selection.
    @MainActor private static func copySelectedText() {
        NSApp.sendAction(#selector(NSText.copy(_:)), to: nil, from: nil)
    }
}
