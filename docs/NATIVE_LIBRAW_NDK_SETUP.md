# PH Studio 1.3 — Native LibRaw NDK Integration Guide

## 1. Current Build Environment Status

The cloud Android container used to build PH Studio 1.3 ships with Android SDK build tools and Gradle, **without** Android NDK (`ndk/`), CMake, Ninja, or `clang++` installed under `/opt/android/sdk`.

Because PH Studio **never simulates RAW development from embedded JPEG previews**, PH Studio 1.3 splits RAW decoding into two clean backends behind `RawDecoderBackend`:

1. **`DngBinaryDecoderBackend` (Active in-process, zero native dependencies)**
   - Decodes genuine TIFF-EP / Adobe DNG files (Bayer CFA & Linear DNG) directly from raw sensor sample bytes.
   - Supports Uncompressed (`Compression = 1`), Lossless JPEG SOF3 (`Compression = 7`), and Deflate (`Compression = 8` / `32946`), single-strip, multi-strip, and tiled DNG layouts, 8/10/12/14/16-bit depths, `BlackLevel`, `WhiteLevel`, `ActiveArea`, `ColorMatrix1/2`, `ForwardMatrix1/2`, `AsShotNeutral`, and EXIF camera metadata.
   - Explicitly rejects Lossy JPEG DNG (`Compression = 34892`) and corrupted/truncated files with clear Portuguese error messages.

2. **`NativeLibRawBackend` (JNI bridge ready for NDK compilation)**
   - Designed for proprietary camera RAW formats: Canon (`CR2`, `CR3`), Nikon (`NEF`), Sony (`ARW`), Fujifilm (`RAF`), Olympus/OM System (`ORF`), Panasonic (`RW2`), and Pentax (`PEF`).
   - At runtime, `NativeLibRawBackend.isNativeLibraryLoaded` checks `System.loadLibrary("phstudio_raw")`.
   - When `libphstudio_raw.so` is absent (such as in the non-NDK build container), `RawImageDecoder` reports an explicit, honest `UnsupportedRawFormatException` in Brazilian Portuguese explaining that proprietary RAW requires the native LibRaw module — it **never** falls back to embedded JPEG previews.

---

## 2. How to Enable Native LibRaw in an NDK-Enabled Build Environment

### Prerequisites
- Android NDK r26+ (e.g., `26.3.11579264`)
- CMake `3.22.1+`
- LibRaw `0.21.2+` source tree placed at `app/src/main/cpp/third_party/LibRaw`

### Step 1: Add `externalNativeBuild` to `app/build.gradle.kts`
```kotlin
android {
    ndkVersion = "26.3.11579264"
    defaultConfig {
        externalNativeBuild {
            cmake {
                cppFlags("-std=c++17", "-O3", "-fexceptions")
                abiFilters("arm64-v8a", "armeabi-v7a", "x86_64")
            }
        }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
}
```

### Step 2: Create `app/src/main/cpp/CMakeLists.txt`
```cmake
cmake_minimum_required(VERSION 3.22.1)
project(phstudio_raw LANGUAGES C CXX)

set(LIBRAW_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/LibRaw)
file(GLOB_RECURSE LIBRAW_SOURCES
    ${LIBRAW_DIR}/src/*.cpp
)
# Exclude sample/thread-unsafe wrappers if needed
list(FILTER LIBRAW_SOURCES EXCLUDE REGEX ".*libraw_c_api\\.cpp$")

add_library(phstudio_raw SHARED
    phstudio_raw_jni.cpp
    ${LIBRAW_SOURCES}
)

target_include_directories(phstudio_raw PRIVATE
    ${LIBRAW_DIR}
    ${CMAKE_CURRENT_SOURCE_DIR}
)

target_compile_definitions(phstudio_raw PRIVATE
    LIBRAW_NOTHREADS=0
    USE_ZLIB=1
)

find_library(log-lib log)
find_library(z-lib z)
target_link_libraries(phstudio_raw ${log-lib} ${z-lib})
```

### Step 3: JNI Contract Expected by `com.example.raw.NativeLibRawBackend`
Implement `app/src/main/cpp/phstudio_raw_jni.cpp` exporting:

- `Java_com_example_raw_NativeLibRawBackend_nativeProbeMetadata(JNIEnv*, jobject, jstring filePath) -> jstring`
  - Calls `LibRaw::open_file()`, extracts `imgdata.sizes`, `imgdata.idata`, `imgdata.color` (`black`, `cblack`, `maximum`, `cam_mul`, `rgb_cam`, `cmatrix`), `imgdata.other` (`iso_speed`, `shutter`, `aperture`, `focal_len`), and returns JSON metadata without decoding pixels.
- `Java_com_example_raw_NativeLibRawBackend_nativeDecodeRawPixels(JNIEnv*, jobject, jstring filePath, jintArray outHeader) -> jshortArray`
  - Calls `LibRaw::open_file()` + `LibRaw::unpack()` (raw sensor mosaic WITHOUT `dcraw_process()` 8-bit JPEG rendering), writes `[width, height, samplesPerPixel, bitsPerSample, bayerPatternOrdinal, whiteLevel]` to `outHeader`, and returns raw unsigned 16-bit sensor samples (`imgdata.rawdata.raw_image` or `color3_image`) so PH Studio's own 32-bit float scene-linear pipeline (`RawProcessingEngine` + `RawDemosaicing`) handles demosaicing, WB, highlight reconstruction, color matrices, and 16-bit export identically for both DNG and proprietary RAW files.

### Step 4: Verify
1. Build APK: `./gradlew :app:assembleDebug`
2. Verify `libphstudio_raw.so` is packaged under `lib/arm64-v8a/` inside the APK.
3. At runtime, `NativeLibRawBackend.isNativeLibraryLoaded` will automatically become `true` and `SettingsScreen` will report LibRaw as active.
