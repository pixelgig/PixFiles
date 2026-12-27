# PixFiles 0.2 local test build

- Built the Android 11+ ARM64 debug APK. Verified the package identifier, signature, ZIP integrity and 16 KiB alignment. No device or emulator tests were possible.
- The Java host checks in tests/FileRulesTest.java passed against the compiled Kotlin classes. They exercise folder resolution, custom pins, update version comparison, safe restore and link handling.
- Reran 11 native tests, including the two filesystem images, and repeated the seven transfer tests with pipelining enabled.
- Test the layout at 412 and 720+ dp, unfolded and folded, including rotation, large text, dark/light themes and Android system bars. Hinge-specific positioning remains untested.
- Test Android Open with, settings permissions, Shizuku, interrupted writes and restore on disposable files. Undo covers tracked renames, recycled items and simple same-volume moves with unchanged identity and a free original path. It cannot recover overwritten files or undo cross-volume transfers.
- The updater needs a newer stable GitHub release with a directly attached APK, matching application ID and signature, and a higher version code. Test this before distribution. Automatic checks remain pending.
- Search currently covers names and MediaStore categories. Content recognition, optional module installation, vault, root support, organization, advanced archive management, folder comparison, backups and the rest of the expanded roadmap are pending.
