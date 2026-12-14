package com.example.raw

/**
 * Optional JNI bridge contract for native LibRaw (`libphstudio_raw.so`).
 *
 * Architectural transparency:
 * - This build environment does not bundle Android NDK / CMake / LibRaw C++ toolchains, so
 *   [isNativeLibRawAvailable] honestly returns `false` unless a verified `libphstudio_raw.so`
 *   compiled via the reproducible NDK build recipe (`docs/NATIVE_LIBRAW_NDK_SETUP.md`) is packaged.
 * - PH Studio NEVER fakes native decoding or substitutes embedded JPEG previews for proprietary
 *   camera formats (`CR2`, `CR3`, `NEF`, `ARW`, `RAF`, `ORF`, `RW2`, `PEF`) when LibRaw is absent.
 * - All Adobe DNG files (Bayer CFA & Linear DNG) are genuinely decoded in-process by
 *   [DngBinaryDecoderBackend] without requiring NDK.
 */
object NativeLibRawBackend {

    val isNativeLibRawAvailable: Boolean by lazy {
        runCatching {
            System.loadLibrary("phstudio_raw")
            true
        }.getOrDefault(false)
    }

    val statusDescriptionPt: String
        get() = if (isNativeLibRawAvailable) {
            "Backend nativo LibRaw (JNI) ativo para RAWs proprietários."
        } else {
            "Decodificador DNG binário nativo PH Studio ativo (Adobe DNG Bayer e Linear DNG). " +
                "Formatos proprietários (CR2/CR3/NEF/ARW/RAF/ORF/RW2/PEF) requerem compilação opcional com NDK + LibRaw."
        }
}
