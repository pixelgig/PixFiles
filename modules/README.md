# PixFiles modules

The Settings → Module Store catalog uses signed PIX1 files hosted on the modular-preview branch. The two supported IDs are storage and archives. Each file has a 384-byte RSA signature (SHA256withRSA), followed by the signed header (PIX1, id and integer version, each terminated by LF) and a single DEX payload. The Android host verifies the signature before reading metadata or loading code. These are trusted first-party extensions with full host permissions, intended for sideloaded builds.

To publish an update, increment the corresponding version file, set ANDROID_HOME and MODULE_KEY (path to the private 3072-bit RSA signing key outside this checkout), and run bash modules/build.sh followed by python3 modules/verify.py. Use JDK 21 and the Android 36 platform with build tools 35.0.0. Publish the signed files alongside their updated sources. Keep the signing key private. Changing the public key requires updating the host app.

To smoke test, download each tool from Settings → Module Store, open it offline, export the module, remove it and import the saved file. Verify that an altered copy is rejected and the installed version still opens.
