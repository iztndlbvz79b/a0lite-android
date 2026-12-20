State: setup done. Milestone 0 implementation partial; Android 8 runtime unknown. Latest compileSpikeJavaWithJavac and assembleSpike succeeded; emojiLint passed. Latest APK size: 29,860,743 bytes. apksigner SHA-256: 98:4C:86:9C:0D:67:1B:D1:FB:2D:2A:04:7B:EF:16:6C:65:B3:8F:F5:54:9A:72:83:2D:D4:38:ED:DC:42:22:5C. Existing test_terminal_ui.py: 94 passed. tools/test_alpine_extract.py archive path check passed (does not run Java extraction).
Prerelease v0.0.1-spike published in private repo a0lite-spike-test for testing; delete after testing. Asset app-spike.apk refreshed with latest visible-crash build (29,860,743 bytes; SHA256 56197FD4AD70310D2AD34D3EFCB5897CF6FC9D7D85EED5C6B541A41305E97054).
Spike diagnostics update: spike-only uncaught handler now lives in A0Application.onCreate and launches standalone CrashActivity in :crash after synchronously writing crash text to internal and external files. CrashActivity adds selectable monospace Copy/Share/Close UI and pid-filtered logcat capture. MainActivity startup markers and last-run notice are recorded. spike-log.txt is flushed after each step. Replaced InputStream.readAllBytes and transferTo with API 26-safe 8192-byte loop helpers in SpikeIO. Spike lint now enforces NewApi as ERROR and passes; existing non-spike warnings remain (locale, ExifInterface, dependency/ChromeOS), while GestureBackNavigation is explicitly disabled for retained older code. Latest APK SHA256: 82D73BE463EE96601015297661DFF70113EF4659149CAEA716AB583C6E0DA649. Device test: not run.
Runner captures stdout/stderr separately, creates PROOT_TMP_DIR, and reports a first-command PROOT_NO_SECCOMP retry. Alpine links are staged and symlink targets map under the private rootfs. APK output was rebuilt and signature verified, but no phone runtime evidence; APK size is 29,860,743 bytes. Native payload: arm64-v8a 11,160,268 bytes; armeabi-v7a 234,020 bytes; x86_64 10,820,112 bytes. No baseline ABI delta calculated.

Official Termux stable/main package index metadata (downloaded .deb SHA256 verified):
- proot 5.1.107.105 aarch64; Depends: libandroid-shmem, libtalloc; SHA256 da329490a50b9708d3be17357013cb3cd1c20b84c1849b51d437cb19ea2b1439
- proot 5.1.107.105 arm; Depends: libandroid-shmem, libtalloc; SHA256 6f09d7c90c516b1d83a4260fa7cb6735d3b80bb672b2a7a94cecb2f72382d72e
- libtalloc 2.6.0 aarch64; SHA256 9e1a28ccd53d96cf3f45ee51275f006f642cada4ee551dc38a1a96d4978d753d
- libtalloc 2.6.0 arm; SHA256 4d158f3035a909f68ee3fe52533101b9437d3ee780382c54f5e4128ee66e96dc
- libandroid-shmem 0.7 aarch64; SHA256 0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6
- libandroid-shmem 0.7 arm; SHA256 5832fd11dca9be2a288dd8fbc2b2799b289c812c7a8764f1f8234c425aa64ce5

Staged native artifacts: Termux proot 5.1.107.105 and its loader(s), patched libtalloc 2.6.0, and libandroid-shmem 0.7 under app/src/main/jniLibs/{arm64-v8a,armeabi-v7a}. arm64 includes loader32; arm does not. ELF NEEDED/SONAME patched with Python LIEF; RUNPATH removed. APK build and device runtime remain unverified.

Alpine 3.25.1 pinned minirootfs, archives SHA256 verified from official checksum files:
- aarch64: 4,048,131 bytes, SHA256 ec3045bc27d4fdb0a6f4405f7f8a71058477832225c03f853f062e949d442964
- armv7: 3,198,979 bytes, SHA256 8613f913a130001b88e2477f6c032da5c170eb7854aff9a5f3e25c6225235469
