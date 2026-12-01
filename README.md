# Big Editor — refreshed Android project

This project keeps the original Big Editor editing and file-management engine while refreshing the Android interface with a compact, dark code-editor layout inspired by the workflow of Rhythm Software's Code Editor.

## Preserved features

- Open files through Android's document picker with read/write access.
- Large-file, random-access line indexing and editing (the file is not loaded wholly into RAM).
- Multiple open tabs, per-tab scroll position, unsaved-change markers and crash-recovery edits.
- Save, undo, redo, find, regex search, replace-all and go-to-line.
- Project folder browser using Android Storage Access Framework, including rename, delete, copy, cut and paste.
- ZIP browsing, single-file extraction, full extraction and project ZIP export.
- HTML live preview and JavaScript evaluation console.
- JSON formatting, XML formatting and JSON/XML syntax checks.
- Hex viewer.
- Ren'Py / pickle save-file editor with backup creation.
- Existing lightweight syntax highlighting and automatic indentation.

## Interface refresh

- Dark editor canvas with clearer line numbers and code text.
- Dedicated tab strip with active-tab styling and unsaved markers.
- Quick-access actions for Open, Save, Find, Preview and Files.
- Updated status area and compact editor rows for mobile screens.
- Additional highlighting rules for Rust, Go, Ruby, Dart, Swift, Perl and shell scripts.

## Important scope notes

This is a UI and usability refresh of the supplied project, not a copy of Rhythm Software's proprietary application. Existing editor architecture and tools are retained. The original project is a line-oriented large-file editor: tapping a line opens its edit dialog; it is not yet a full inline IDE with 110+ language grammars, code completion, code folding, Emmet, remote FTP/SFTP/WebDAV providers, Git integrations or a multi-language compiler.

## Build

Open this folder in Android Studio and sync Gradle, then build the `app` debug variant. The project uses Android Gradle Plugin 8.5.2, Kotlin 1.9.24 and Java 17.

A GitHub Actions workflow is included at `.github/workflows/build.yml` to build and upload the debug APK artifact on push or manual workflow dispatch.
