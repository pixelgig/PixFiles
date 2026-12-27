# PixFiles 0.3 viewer checks

Run tests/viewer_samples.py with an output directory and openpyxl installed. Run tests/ViewerTest.java with Java assertions enabled, the compiled Kotlin classes and Kotlin stdlib on the classpath, passing sample.xlsx, bad.xlsx and shared.xlsx. Tests cover sheet selection, non-ASCII text, dates, percentages, formula fallback, sparse columns, shared strings, XML restrictions, path validation and size limits.

Android device checks still required

- Open the previous PixFiles APK, compare its label and package name, then cancel the system installer.
- Check ZIP member preview and extraction including a blocked path, password-protected member and oversized file.
- Verify XLSX scrolling, sheet switching and cell expansion with real spreadsheets.
- Check OGG audio, cover art, wide video, speed, seeking, rotation, full screen, PDF and image zoom and external providers.
- Compare folder open time, returning from previews and frame pacing on the same phone and dataset before drawing performance conclusions.

# PixFiles 0.2 local test build

- Built the Android 11+ ARM64 debug APK. Verified the package identifier, signature, ZIP integrity and 16 KiB alignment. No device or emulator tests were possible.
- The Java host checks in tests/FileRulesTest.java passed against the compiled Kotlin classes. They exercise folder resolution, custom pins, update version comparison, safe restore and link handling.
- Reran 11 native tests, including the two filesystem images, and repeated the seven transfer tests with pipelining enabled.
- Test the layout at 412 and 720+ dp, unfolded and folded, including rotation, large text, dark/light themes and Android system bars. Hinge-specific positioning remains untested.
- Test Android Open with, settings permissions, Shizuku, interrupted writes and restore on disposable files. Undo covers tracked renames, recycled items and simple same-volume moves with unchanged identity and a free original path. It cannot recover overwritten files or undo cross-volume transfers.
- The updater needs a newer stable GitHub release with a directly attached APK, matching application ID and signature, and a higher version code. Test this before distribution. Automatic checks remain pending.
- Search currently covers names and MediaStore categories. Content recognition, optional module installation, vault, root support, organization, advanced archive management, folder comparison, backups and the rest of the expanded roadmap are pending.
