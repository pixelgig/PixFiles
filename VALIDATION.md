# Validation record for 0.1

## Completed on Linux

- ARM64 Android native library built using Rust 1.88, NDK 28.2 and API 30. UniFFI 0.29.4 generated Kotlin bindings.
- Seven integration tests passed on both default and pipelined builds. They cover paginated scanning, inode-preserving moves, skip/replace/keep-both, nested and empty folders with Unicode names, cancellation before replacement publication, link rejection and recursive-destination rejection.
- Four USB reader tests passed. They exercised invalid seeks and short reads, a fresh 32 MiB volume formatted with exfatprogs 1.2.9, a synthetic exFAT file with a short initialized extent and checksum corruption, and the ntfs 0.4 fixture with a 512-subdirectory index and 1,000-byte extraction.
- Three copies per backend of a 32 MiB random file passed independent SHA-256 checks. The local filesystem and cache are unrelated to a phone and external USB drive.

| Host backend | MB/s per run, including flush | Median |
|---|---|---|
| Default | 160.70, 603.51, 1650.65 | 603.51 |
| Pipeline | 1305.42, 1453.43, 638.48 | 1305.42 |

High variance makes these unsuitable for selecting an Android backend. The pipeline is a Cargo feature, off by default.

## Required device validation

Use disposable files. Repeat on API 30, 33, 34, 35 and 36 and include a 16 KiB page device.

1. Install, deny and grant file access, rotate during browsing, reconnect storage and check large folders. Confirm package pin persistence and open/share grants.
2. Transfer 1, 10 and 30 GB files and a 10,000-file tree in both directions. Compare hashes, elapsed time through flush, CPU, memory, temperature and UI responsiveness. Repeat three times against a Kotlin baseline and Files by Google. Compare 1, 2 and 4 MiB buffers.
3. Check same-volume and cross-volume moves, insufficient space, FAT32 size limits, unplugging, revoked access, concurrent edits, cancellation, screen-off operation, timeouts and process death. Confirm source retention for unsuccessful copies. Inspect partial files and folder retries.
4. Test Shizuku unavailable, denied, connected and disconnected during export. Confirm that the shell can only open the intended restricted paths.
5. Verify hardware USB permission, interface ownership, partitions and bulk transfers. Compare extracted bytes independently. Test unplugging and read-only behavior on dirty volumes. Confirm system eject before unplugging mounted drives.

## Remaining work before the proposed releases

- Validate on real phones. Mounted storage scans publish partial batches before final sorting. UI state uses Compose and service flows. Transfer timing is per top-level item and batch progress weights items equally. Conflict choice appears at paste time even for new names.
- Improve interrupted-folder recovery with per-file journaling and stale temporary-file cleanup. There is no rollback of files already moved. The service stops on foreground timeout. Resume from Queue.
- Extend restricted-folder and raw-drive exports to the queued engine. Restricted browsing/export uses a read-only Shizuku descriptor. The app does not request root.
- Raw USB is an experimental read-only implementation using Android USB Host, a Rust exFAT reader and the ntfs crate. Test with trusted images only. It cannot write to raw filesystems. Before adding writes, qualify a writable library, check licensing, enforce exclusive ownership, validate dirty/hibernated states, test forced disconnects and run independent filesystem checks on disposable devices. Validate flush and eject on each hardware combination.

The Linux build uses the Gradle 8.11.1 wrapper configuration, AGP 8.10.1, JDK 21, Java/Kotlin bytecode target 17 and SDK 36. The sideloadable debug artifact is version 0.1, package dev.fast.files. Android build tools verify the APK v2 signature and 16 KiB ZIP alignment. The APK has not been launched on Android.
