# Android: edit text files in the app

**Intent.** Owners can change server and plugin config on the phone instead of exporting files. Approved 2026-11-29, straight to release.

**Does.** Tapping a file in Files opens it in a full-screen editor with Save and Close.

**Does not.** Syntax colours, search, creating new files.

**Safety.** Only UTF-8 text up to 256 KB opens; jars, worlds and other binary files are refused with a reason. Saving keeps line endings and a byte order mark, replaces the file in one step, and asks before overwriting a file that changed after it was opened. Leaving with unsaved changes asks first.

**Approaches.** A built-in plain editor (chosen). Handing the file to another app (not "in the app"). A code editor library (bigger app, little gain).
