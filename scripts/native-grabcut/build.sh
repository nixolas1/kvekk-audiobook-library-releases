#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to Android NDK29.0.14206865}"
: "${CMAKE:?Set CMAKE to SDK CMake3.22.1 executable}"
: "${NINJA:?Set NINJA to SDK Ninja executable}"
: "${GRABCUT_BUILD_DIR:?Set GRABCUT_BUILD_DIR to an external scratch directory}"
grep -Eq '^Pkg.Revision *= *29\.0\.14206865$' "$ANDROID_NDK_HOME/source.properties" || { echo "Use pinned NDK29.0.14206865" >&2; exit 1; }
"$CMAKE" --version | head -n 1 | grep -q '3.22.1' || { echo "Use pinned CMake3.22.1" >&2; exit 1; }
mkdir -p "$GRABCUT_BUILD_DIR"
cd "$GRABCUT_BUILD_DIR"
if [ ! -f opencv-4.12.0.tar.gz ]; then
 curl -fL -o opencv-4.12.0.tar.gz.part https://github.com/opencv/opencv/archive/refs/tags/4.12.0.tar.gz
 mv opencv-4.12.0.tar.gz.part opencv-4.12.0.tar.gz
fi
printf '%s\n' '44c106d5bb47efec04e531fd93008b3fcd1d27138985c5baf4eafac0e1ec9e9d  opencv-4.12.0.tar.gz' | shasum -a 256 -c -
[ -d opencv-4.12.0 ] || tar -xzf opencv-4.12.0.tar.gz
cp "$ROOT/scripts/native-grabcut/CMakeLists.txt" .
for TASK_ABI in arm64-v8a x86_64; do
 "$CMAKE" -S . -B "build-$TASK_ABI" -G Ninja -DCMAKE_MAKE_PROGRAM="$NINJA" \
  -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI="$TASK_ABI" -DANDROID_PLATFORM=android-26 -DANDROID_STL=c++_static \
  -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DCMAKE_BUILD_TYPE=Release \
  -DJNI_SOURCE="$ROOT/app/src/main/cpp/grabcut/grabcut_jni.cpp"
 "$CMAKE" --build "build-$TASK_ABI" --target kvekk_grabcut -j "${GRABCUT_JOBS:-4}"
 mkdir -p "$ROOT/app/src/main/jniLibs/$TASK_ABI"
 cp "build-$TASK_ABI/libkvekk_grabcut.so" "$ROOT/app/src/main/jniLibs/$TASK_ABI/"
done
