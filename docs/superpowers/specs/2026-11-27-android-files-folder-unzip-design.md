# Files screen: import a folder, extract a zip (build 25)

Approved 2026-11-27. From a support ticket: a folder cannot be imported (the picker only opens it) and zips cannot be unpacked.

## Design
- **IMPORT FOLDER** next to "+ Import here": Android's folder picker; the chosen folder is copied, with everything in it,
  into the folder on screen.
- **Extract** on every `.zip` row: unpacks into a new folder next to it, named after the zip.
- Nothing is overwritten: a taken name becomes `name (2)`, `name (3)`, ...
- Work happens in a hidden temporary folder that is renamed when complete, so a server (also one woken meanwhile) never
  sees a half-copied folder. On any failure it is removed and the reason is shown.
- Refused: entries that would land outside the target (`..`, absolute, `\`, `:`), more than 50,000 entries, nesting
  deeper than 64, and anything that would leave less than 200 MB free (checked against bytes actually written, not
  what a zip claims).

## Approaches
New folder (chosen) vs unpacking straight into the current folder (rejected: silently overwrites worlds and configs).
No new library: `DocumentsContract` and `java.util.zip`.

## Limit
Android does not allow picking the storage root or the whole Download folder, only a folder inside.

## Plan (inline, test first)
1. `FileImport.kt` (pure) + `FileImportTest.kt`: `freeName`, `copyTree(Node, into)`, `unzip(zip, into)`.
2. `FileManager.kt`: the picker's `Node` over `DocumentsContract`, the two buttons, busy state and messages.
3. Unit tests, build, try both on the phone.
