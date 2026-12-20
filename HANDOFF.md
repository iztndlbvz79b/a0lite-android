State: setup done. Milestone 0 Step 2 incomplete. Debug and spike Java compile tasks succeeded; emojiLint passed. Latest assembleSpike succeeded; signed APK app/build/outputs/apk/spike/app-spike.apk is 29,225,044 bytes. apksigner fingerprint equals the required release SHA-256. Existing test_terminal_ui.py passed 94 checks. No device test.
Current unpushed work: partial Terminal spike UI and process runner. Java TarGz now creates symlinks (mapping absolute guest targets into the rootfs) and applies executable bits. Host check tools/test_alpine_extract.py passed archive path/target validation; it does not execute the Java extractor. No Android 8 runtime execution has been performed. ABI native payload sizes: arm64-v8a 11,160,268 bytes; armeabi-v7a 234,020 bytes; x86_64 10,820,112 bytes. No comparative per-ABI increase available.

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
