# PH Studio 1.6 — Optical Engineering, Geometry & Application Optimization

## 1. Coordinate Spaces & Non-Destructive Pipeline Order

All edits remain strictly non-destructive and never modify original user photographs or RAW/DNG negatives.

1. `ORIGINAL_SENSOR` -> `RAW_ACTIVE_AREA` -> `ORIENTED_ORIGINAL` -> `CANONICAL_EDIT`:
   - RAW/DNG demosaicing, linear color space conversion (ProPhoto RGB / Display P3 / Adobe RGB / Linear sRGB), and white balance.
   - Stage 0.25: **Optical Vignette Compensation** (linear-light IEC 61966-2-1 gain `1 / (1 + k1*r^2 + k2*r^4 + k3*r^6)` with highlight roll-off and `maxGainLinear` noise ceiling).
   - Stage 0.35: **Edge-Aware Defringe** (Sobel luminance edge & local contrast gated purple/green axial fringe suppression).
   - Stage 0.5: **Non-Destructive Restoration** (`PHR1` patches) in canonical space.
   - Stages 1–9: Global Light, Color, Curves, HSL, Color Grading, 3D LUT, AI/Manual Masks & Bokeh, Creative Effects (including post-crop creative vignette), and Detail.
2. `CANONICAL_EDIT` -> `OPTICALLY_CORRECTED` -> `PERSPECTIVE_CORRECTED` -> `CROPPED` -> `DISPLAY_PREVIEW` / `EXPORT`:
   - Stage 10: **Single-Pass Composed Geometric Warp (`OpticalCorrectionEngine`)** composes crop, flip, 90° rotation, straighten, projective perspective / guided homography, lens distortion (`Brown-Conrady`, `Lensfun poly3/poly5/ptlens`, `Division`), and per-channel R/G/B lateral chromatic aberration (`TCA`) into ONE tiled inverse resampling step, avoiding multi-pass blur accumulation.

## 2. Supported Mathematical Distortion Models & Attribution

- **Supported**:
  - `BROWN_CONRADY` (`k1, k2, k3, p1, p2`), normalized by half-diagonal `0.5 * sqrt(w^2 + h^2)`.
  - `LENSFUN_POLY3` (`k1`), `LENSFUN_POLY5` (`k1, k2`), `LENSFUN_PTLENS` (`a, b, c`), normalized by half-short-edge `0.5 * min(w, h)` following Lensfun conventions.
  - `DIVISION` (Fitzgibbon 1-parameter radial division model).
- **Explicitly Unsupported (Logged & Skipped Safely)**:
  - Fisheye projection conversions (`equisolid`, `stereographic`, `orthographic`, `thoby`) and Adobe LCP XML profiles are explicitly recognized as unsupported and reported transparently rather than approximated inaccurately.
- **Bundled Profile Database Attribution**:
  - `app/src/main/assets/lens_profiles/ph_lensfun_verified.xml` contains 16 camera bodies and 13 interchangeable/compact lenses following the open-source Lensfun XML v2 schema (`CC-BY-SA-3.0`).
  - **Zero fabricated smartphone profiles** are bundled.

## 3. Smartphone & DNG Double-Correction Prevention

- Modern smartphone JPEGs/HEICs (Samsung Galaxy S25/S24/Ultra, Google Pixel, iPhone, Xiaomi, etc.) and computational RAW / Samsung Expert RAW DNGs are automatically classified as `OpticalCorrectionStatus.LIKELY_ALREADY_CORRECTED`.
- PH Studio **never** automatically applies lens distortion or optical vignette profiles to already-corrected smartphone photos; users may still inspect metadata or manually opt in with a clear warning banner.
- Adobe DNG optical opcodes (`OpcodeList1/2/3`: `1 = WarpRectilinear`, `2 = WarpFisheye`, `3 = FixVignetteRadial`, `9 = GainMap`) are extracted in `DngBinaryDecoderBackend` and classified transparently (`PARSED_METADATA_ONLY`).

## 4. Resampling Tiers

| Mode | Kernel | Usage |
|------|--------|-------|
| `BILINEAR_FAST` | 2×2 Bilinear | Interactive slider dragging |
| `BICUBIC_REFINED` | 4×4 Catmull-Rom Bicubic | Settled high-resolution preview |
| `LANCZOS_EXPORT` | 6×6 Lanczos-3 | Final 8-bit & 16-bit export |

## 5. Application Size Optimization & 16 KB Alignment

- **Debug APK baseline (v1.5)**: ~96.74 MB compressed (~98 MB on disk), dominated by 4-ABI `libxeno_native.so` (73.78 MB from bundled offline ML Kit Selfie Segmentation) and unminified `material-icons-extended` DEX (20.96 MB compressed / 67.79 MB raw).
- **Optimizations in v1.6**:
  - Enabled R8 (`isMinifyEnabled = true`) and resource shrinking (`isShrinkResources = true`) for `release` builds with verified keep rules (`app/proguard-rules.pro`) preserving Moshi generated adapters, Room entities/DAOs, and ML Kit offline models.
  - Enabled Android App Bundle (`AAB`) ABI, density, and language splits so Play Store installs deliver only the target device's ABI (e.g., `arm64-v8a` only instead of 4 ABIs).
  - Preserved `packaging { jniLibs { useLegacyPackaging = false } }` to maintain strict 16 KB ELF64 page-size alignment (`p_align = 16384`) for Android 15+ devices.
  - Preserved 100% of offline functionality and bundled on-device ML models.
