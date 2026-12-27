# My Fast Files 0.1

Experimental sideloadable file manager for ARM64 Android 11 and newer. Use copies of nonessential files until you have tested your phone and drive. A debug signing key is local to the build machine. Use a personal release key for long-term upgrades.

## Build on Linux x86-64

Install a full OpenJDK 21, Rust 1.88.0 via rustup, Android command-line tools and Bash. Set JAVA_HOME and ANDROID_HOME. Review the Android SDK license prompts during installation.

```sh
sdkmanager "platforms;android-36" "build-tools;35.0.0" "ndk;28.2.13676358" "platform-tools"
rustup toolchain install 1.88.0
rustup override set 1.88.0
rustup target add aarch64-linux-android
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Gradle invokes native.sh, which uses Cargo and the NDK Clang linker directly. It generates UniFFI Kotlin bindings from the ARM64 shared library. Set ANDROID_NDK_HOME for an alternate NDK path. The app uses JNA for the binding runtime. Android builds require dependency downloads, but the installed app requests no Internet access.

## Using the app

- Grant All Files Access in Android Settings. Long-press an entry to select it. Tap Copy or Move, navigate to a destination, then choose the batch conflict policy. Replace merges folders and replaces matching files. Delete is permanent.
- Enable content verification in Settings before starting a batch to compare bytes after a copy. Same-filesystem moves use rename. A cross-volume move can leave both copies if the destination directory cannot be flushed.
- Queue persists top-level item progress. Pause takes effect after the current selected item, which may be an entire folder. Check the results before retrying interrupted folders. Keep both can create duplicates. A process kill can leave hidden .fast-*.part files. Remove only known leftovers after the service stops.
- Apps lists launcher and non-launcher packages. Tap for public folder suggestions. Long-press to pin a folder, inspect package details or open Android/data and Android/obb. Shared download folders can contain other apps’ files.
- Optional Shizuku must already be installed and running. Connect in Settings. The shell service is limited to listing and single-file export into Download. Android and OEM restrictions still apply.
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
