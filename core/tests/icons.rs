//! Group and entry icons, on `icons.kdbx` (see `fixtures/README.md`).

mod common;

use common::{PASSWORD, assert_matches_keepassxc_export, open};
use pocketkeepass_core::{CompositeKey, DEFAULT_ENTRY_ICON, Database, EntryEdit, Icon};

fn database() -> Database {
    open("icons.kdbx", Some(PASSWORD), None).unwrap()
}

fn entry_icon(db: &Database, uuid: u8) -> Icon {
    db.find_entry(&[uuid; 16]).unwrap().entry.icon()
}

fn group_icon(db: &Database, name: &str) -> Icon {
    db.root().group(name).unwrap().icon()
}

/// The PNG's signature, which every icon in the fixture starts with.
const PNG: &[u8] = b"\x89PNG\r\n\x1a\n";

#[test]
fn the_fixture_matches_keepassxc() {
    assert_matches_keepassxc_export(&database(), "icons.export.xml");
}

#[test]
fn standard_icons_are_read() {
    let db = database();
    assert_eq!(
        db.root().icon(),
        Icon {
            standard: 48,
            custom: None
        }
    );
    assert_eq!(
        entry_icon(&db, 0x41),
        Icon {
            standard: 37,
            custom: None
        }
    );
    assert_eq!(
        entry_icon(&db, 0x44),
        Icon {
            standard: 68,
            custom: None
        }
    );
    assert_eq!(
        group_icon(&db, "Mail"),
        Icon {
            standard: 19,
            custom: None
        }
    );
    assert_eq!(group_icon(&db, "Recycle Bin").standard, 43);
}

#[test]
fn custom_icons_are_found_by_uuid() {
    let db = database();
    let icon = entry_icon(&db, 0x42);
    assert_eq!(icon.custom, Some([0x51; 16]));
    assert!(db.custom_icon(&[0x51; 16]).unwrap().starts_with(PNG));

    let icon = group_icon(&db, "Games");
    assert_eq!(icon.custom, Some([0x53; 16]));
    assert!(db.custom_icon(&[0x53; 16]).unwrap().starts_with(PNG));
}

#[test]
fn a_custom_icon_missing_from_the_file_has_no_image() {
    let db = database();
    let icon = entry_icon(&db, 0x43);
    assert_eq!(icon.custom, Some([0x52; 16]));
    assert_eq!(icon.standard, DEFAULT_ENTRY_ICON);
    assert_eq!(db.custom_icon(&[0x52; 16]), None);
}

/// Adds an entry to a group, saves, and returns the entry's icon in the reopened file.
fn new_entry_icon(group: Option<&str>) -> Icon {
    let mut db = database();
    db.upgrade_to_kdbx4().unwrap();
    let group = match group {
        Some(name) => db.root().group(name).unwrap().uuid().unwrap(),
        None => db.root().uuid().unwrap(),
    };
    let edit = EntryEdit {
        fields: vec![],
        tags: vec![],
    };
    let id = db.create_entry(&group, &edit).unwrap();
    let key = CompositeKey::new(Some(PASSWORD), None).unwrap();
    let db = Database::open(&db.save().unwrap(), &key).unwrap();
    db.find_entry(&id).unwrap().entry.icon()
}

#[test]
fn a_new_entry_takes_its_groups_icon() {
    let standard = new_entry_icon(Some("Mail"));
    assert_eq!((standard.standard, standard.custom), (19, None));
    assert_eq!(new_entry_icon(Some("Games")).custom, Some([0x53; 16]));
}

#[test]
fn a_new_entry_in_a_plain_folder_gets_a_key() {
    let icon = new_entry_icon(None);
    assert_eq!((icon.standard, icon.custom), (DEFAULT_ENTRY_ICON, None));
}

#[test]
fn listings_carry_icons() {
    let db = database();
    let listing = db.listing(None).unwrap();
    let standard: Vec<u32> = listing.entries.iter().map(|e| e.icon().standard).collect();
    assert_eq!(standard, [37, 0, 0, 68]);
    let groups: Vec<u32> = listing.groups.iter().map(|g| g.icon().standard).collect();
    assert_eq!(groups, [0, 19, 43]);
}
