# Minimal GrabCut JNI

The checked-in native libraries compile the actual OpenCV 4.12.0 `grabCut` implementation, statically linking only reachable core/imgproc/C++ runtime sections. Their exact source archive, SHA-256, toolchain, flags and two ABI hashes are pinned in `build.sh`, `CMakeLists.txt` and `artifact-manifest.json`. Native sources live in `app/src/main/cpp/grabcut`; Java bridge lives beside the Kotlin data classes. No full OpenCV Java SDK or image codecs are bundled.

Use NDK 29.0.14206865 and SDK CMake 3.22.1. Set `ANDROID_NDK_HOME`, `CMAKE`, `NINJA` and `GRABCUT_BUILD_DIR` to their local paths, then run `scripts/native-grabcut/build.sh`. Scratch output must be outside the repository. The build verifies the upstream source archive, compiles both ABIs and copies stripped libraries into `app/src/main/jniLibs`. All PT_LOAD segments in both checked-in libraries have 16 KB alignment. Only Android system libraries are dynamic dependencies.

`NativeGrabCut.segment` takes original ARGB pixels and OpenCV labels: 0 background, 1 foreground, 2 probable background, 3 probable foreground. It returns refined labels and preserves input arrays. The Kotlin backend limits working resolution to 512 pixels and three iterations, checks cancellation before/after the synchronous native call, applies hard user strokes and preserves original image alpha. JNI separately guards image dimensions, lengths, labels, iteration count and foreground/background sample availability. It catches native processing failures as Java exceptions.

OpenCV's Apache 2.0 license is retained here and in application notices, including SoftFloat/fdlibm notices. The statically linked Android C++ runtime uses the LLVM license with LLVM Exceptions, already reproduced in the application's notices.
