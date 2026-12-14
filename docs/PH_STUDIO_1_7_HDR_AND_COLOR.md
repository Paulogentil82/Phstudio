# PH Studio 1.7 — HDR, Ultra HDR, Wide-Gamut Color Management & Exposure Merging

## Overview
PH Studio 1.7 introduces a 100% offline, non-destructive, scene-referred 32-bit float HDR and wide-gamut color management pipeline on top of the existing PH Studio architecture (Room v4, Jetpack Compose, Material 3, Brazilian Portuguese UI).

## Architecture Summary

### 1. Color Science & ICC Engine (`com.example.hdr`)
- **`ColorManagementEngine`**: Double-precision CIE xy primaries and RGB↔XYZ matrices with Bradford D65↔D50 chromatic adaptation for sRGB, Linear sRGB, Extended sRGB, Display P3, Adobe RGB (1998), ProPhoto RGB, Rec.709, Rec.2020, SMPTE ST 2084 PQ (10,000 nits / 203 nits BT.2408 diffuse white), and ITU-R BT.2100 HLG, plus CIE Lab and CIEDE2000 ($\Delta E_{00}$).
- **`IccProfileManager`**: Bounded ICC v2/v4 Matrix/TRC parser (rejecting files > 2 MB, non-`acsp` signatures, > 128 tags, CLUT/CMYK profiles via `UnsupportedIccProfileException`) and ICC v2.4.0 Matrix/TRC profile generator embedded into JPEG (APP2 `ICC_PROFILE\0`), PNG-16 (RFC 2083 `iCCP`), and TIFF-16 (tag `34675`).
- **`GamutMappingEngine` & `SoftProofingEngine`**: Four selectable gamut mapping intents (Relative Colorimetric, Perceptual Compression, Luminance-Preserving Chroma, Hue-Preserving Gamut) and display-space soft proofing with out-of-gamut overlay and transparent non-CMYK disclaimer.

### 2. Unbounded 32-bit Float HDR & Ultra HDR Codec
- **`HdrImageBuffer`**: Unbounded 32-bit float planar RGB buffer (`> 1.0f` highlight headroom preserved) with `HdrMemoryEstimator` OOM guards.
- **`GainMapProcessor` & `UltraHdrCodec`**: Strict binary JPEG verification (never relying on file extensions), EXIF-orientation-synchronized primary + gain-map decoding, 1-channel and 3-channel bilinear reconstruction, fresh pixel-aligned gain map regeneration after edits/crops/warps, EXIF-preserving Ultra HDR v1.0 / ISO 21496-1 JPEG encoding (APP1 XMP `Container:Directory` + `hdrgm:`, APP2 `ICC_PROFILE`, APP2 `MPF\0`, secondary Gain Map JPEG), and mandatory post-export verification (`verifyUltraHdrBytes`).
- **`HdrToneMappingEngine`**: Five strictly monotonic operators (`BT2390_EETF`, `FILMIC_ACES`, `HABLE_UNCHARTED`, `REINHARD_EXTENDED`, and edge-aware `LOCAL_ADAPTIVE`).
- **`HdrProcessingEngine`**: Non-destructive pipeline keeping `settings.hdr.isNeutral()` legacy SDR projects 100% unchanged while preserving `> 1.0f` headroom through RAW HDR development, creative grading ratio restoration, LUT HDR policies, optical vignetting, and single-pass unclamped optical/geometry warps (`allowExtendedRange = true`).

### 3. HDR Display & Exposure Merging
- **`HdrDisplayCapabilities`**: Queries real Android `Display.HdrCapabilities`, `Display.isHdr`, `Display.getHdrSdrRatio()`, and wide-color support; toggles `window.colorMode` (`COLOR_MODE_HDR`) only while active HDR preview is enabled and restores `COLOR_MODE_DEFAULT` on exit.
- **`HdrExposureMergeEngine` & `HdrAssetStore`**: Guided 2–5 exposure merge with EXIF EV computation, scene-similarity NCC checks, multiscale alignment, reference-frame deghosting, hat-weighted linear radiance reconstruction, and atomic `.phhdr` persistence with orphan-safe cleanup.

## Known Scope & Validation Boundaries
- All automated verification tests execute on JVM / Robolectric (`@Config(sdk = [36])`, `GraphicsMode.Mode.NATIVE`).
- Physical hardware HDR brightness/EDR visual checks on real Android devices (e.g., Samsung Galaxy S25 Ultra / S24 / S23) cannot run inside the cloud build container and should be verified directly on hardware after installing the APK.
- Full-resolution 108 MP / 200 MP streaming export is explicitly out of scope for PH Studio 1.7.
