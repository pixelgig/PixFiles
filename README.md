# PixFiles 0.5 preview

[Download PixFiles v0.5 for ARM64 Android 11+](https://raw.githubusercontent.com/pixelgig/PixFiles/modular-preview/downloads/PixFiles-0.5-arm64-preview.apk)

Install the single APK, then open **Settings → Module Store** to download Storage Analyzer or Advanced archives. Each module runs inside PixFiles. Use Open, Update, Export or Remove to manage individual modules. Import a signed .pixmodule for offline setup. The earlier companion apps are no longer used. See [module packaging](modules/README.md).

Storage Analyzer shows mounted volume capacity and available space. Tap Analyze & clean to group accessible shared files. Hidden files, protected app data and system space remain in Other. Deletion permanently bypasses the recycle bin after confirmation. Use the folder picker for duplicate checks.
Experimental sideloadable file manager for ARM64 Android 11 and newer. Use copies of nonessential files until you have tested your phone and drive. A debug signing key is local to the build machine. Use a personal release key for long-term upgrades.

## Build on Linux x86-64

Install a full OpenJDK 21, Rust 1.88.0 via rustup, Android command-line tools and Bash. Set JAVA_HOME and ANDROID_HOME. Review the Android SDK license prompts during installation.

```sh
sdkmanager "platforms;android-36" "build-tools;35.0.0" "ndk;28.2.13676358" "platform-tools"
rustup toolchain install 1.88.0
rustup override set 1.88.0
rustup target add aarch64-linux-android
./gradlew assemblePreview
adb install -r app/build/outputs/apk/preview/app-preview.apk
```

Gradle invokes native.sh, which uses Cargo and the NDK Clang linker directly. It generates UniFFI Kotlin bindings from the ARM64 shared library. Set ANDROID_NDK_HOME for an alternate NDK path. The app uses JNA for the binding runtime. File management works offline. Manual updates use HTTPS to check GitHub for stable releases with APK attachments. Android asks before installing a newer package with a matching signer. A link in release notes alone is not an attached asset.

## Publish an APK from a version tag

Set the Actions repository secrets `PIXFILES_KEYSTORE_BASE64` (base64-encoded keystore), `PIXFILES_STORE_PASSWORD` and `PIXFILES_KEY_PASSWORD`. Set the Actions repository variables `PIXFILES_KEY_ALIAS` and `PIXFILES_SIGNER_SHA256`. Use the 64-character certificate SHA-256 digest printed by `apksigner verify --print-certs` for an APK signed with that keystore. Use the signing key from the previous release for in-place upgrades.

Update `versionName` and increment `versionCode` in `app/build.gradle.kts`. Push a tag such as `v0.4` that matches `versionName` on the release commit. GitHub Actions tests, builds and verifies the signed ARM64 APK. The release job attaches the APK and its SHA-256 checksum to a draft, verifies the uploaded files, then publishes it. Tags with a suffix such as `v0.4-beta.1` create prereleases. An existing draft keeps its prerelease setting.

## File previews

The preview build disables Android debugging and uses the local debug signing identity. Use the same keystore as your previous build to update in place.

- Tap an APK in PixFiles to inspect the package, requested permissions and versions. Installation always goes through Android's confirmation screen. A private copy is used for inspection. Split package bundles open as archives.
- Tap a ZIP to browse folders. Tap a member for a temporary preview or use its download icon to save a copy. Supports unencrypted members up to 32 MiB and ZIPs with at most 100,000 entries. Preview cache entries older than a day are removed on the next preview.
- XLSX supports sheet switching, scrolling and tapping cells for the full preview. Formula results use cached values when available. Formulas are never executed. Basic date, percentage and boolean formats are supported. Legacy XLS, encrypted workbooks, charts and exact Excel styling are outside this preview. Limits include 12 MiB per XML part, 5,000 populated rows, 256 columns and 100,000 cells per sheet.
- Tap an image or PDF to hide the header. Pinch or double-tap to zoom and drag to pan. Zoom out before swiping PDF pages. The slider jumps to another page.
- Audio and video playback use Android's device codecs. Playback pauses when leaving the activity. Audio shows embedded cover art if available. The video player offers full screen, a scrubber, ten-second skips and playback speeds.

## Installation

The new application ID com.pixelgig.pixfiles installs separately from dev.fast.files. Settings, favorites and running transfers do not migrate.

On screens at least 720 dp wide, the dock becomes a sidebar. Android can offer PixFiles for supported content URIs via Open with. There is no universal Android file manager default. Use the system's app settings to clear previous associations.

## Using the app

- Grant All Files Access in Android Settings. Long-press an entry to select it. Tap Copy or Move, navigate to a destination, then choose the batch conflict policy. Replace merges folders and replaces matching files. Delete moves files into a hidden .PixFilesTrash directory beside the original. Restore through Settings → Undo & recycle bin. Retention defaults to 30 days and runs on opening the app. Restore any files you need before uninstalling because uninstalling removes its recovery records.
- Enable content verification in Settings before starting a batch to compare bytes after a copy. Same-filesystem moves use rename. A cross-volume move can leave both copies if the destination directory cannot be flushed.
- Queue persists top-level item progress. Pause takes effect after the current selected item, which may be an entire folder. Check the results before retrying interrupted folders. Keep both can create duplicates. A process kill can leave hidden .fast-*.part files. Remove only known leftovers after the service stops.
- Apps starts empty. Use + to choose installed apps. Tap for the primary media location. Long-press to pin a folder, inspect package details or open Android/data and Android/obb. Shared download folders can contain other apps’ files.
- Optional Shizuku must already be installed and running. Connect in Settings → Storage & permissions. The shell service is limited to listing and single-file export into Download. Android and OEM restrictions still apply.
- Use mounted volumes for normal transfers. After the queue finishes, use Android Settings to eject. Wait for Android to confirm removal.
- For a trusted unmounted USB drive, refresh USB devices and tap the drive. Grant USB permission then tap again. Experimental read-only support covers SCSI Bulk-Only Transport, LUN 0, READ(10), first recognized exFAT or NTFS partition. Any mounted removable storage disables raw access. Tap files to extract to Download. Keep the app open for these exports. They do not use the queue. No drive writes, filesystem repair, UAS, or direct eject commands are included.

## Tests

```sh
cd rust_core
cargo test --locked
cargo test --locked --features pipeline --test io
# Optional image tests. Use a fresh empty exFAT filesystem image and the ntfs crate fixture.
export NTFS_IMAGE=$(echo ~/.cargo/registry/src/*/ntfs-0.4.0/testdata/testfs1)
export EXFAT_IMAGE=/path/to/empty-exfat.img
cargo test --locked --lib -- --include-ignored
cd ..
python3 benchmarks/run.py /path/to/test-file /path/to/test-volume
```

The benchmark requires Python 3.11+, runs each release strategy three times, includes flushing, and checks SHA-256 after each copy. It creates a temporary destination per run. The pipeline is opt-in for testing. The APK uses kernel copying where supported with reusable 2 MiB buffered fallback.

See VALIDATION.md for test coverage, limitations and remaining release work.
