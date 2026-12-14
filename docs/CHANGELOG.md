# PH Studio — Changelog

All notable versions of **PH Studio** (`com.aistudio.phstudio.kxrvmq`) are documented below.

---

## [1.7] (versionCode 8) — Professional HDR, Ultra HDR, Wide-Gamut Color Management & Exposure Merging

### Added
- **Wide-Gamut Color Science & ICC v2/v4 Engine (`com.example.hdr.*`)**:
  - Double-precision CIE xy RGB↔XYZ primaries and Bradford D65↔D50 chromatic adaptation (`ColorManagementEngine`) supporting sRGB, Linear sRGB, Extended sRGB, Display P3, Adobe RGB (1998), ProPhoto RGB, Rec.709, Rec.2020, SMPTE ST 2084 PQ (10,000 nits / 203 nits BT.2408 diffuse white), and ITU-R BT.2100 HLG, plus CIE Lab and full CIEDE2000 ($\Delta E_{00}$) evaluation.
  - Security-hardened ICC v2/v4 Matrix/TRC parser & v2.4.0 profile generator (`IccProfileManager`) with strict bounds checks (<= 2 MB, `acsp` signature, <= 128 tags, explicit rejection of CLUT/CMYK/corrupt profiles via `UnsupportedIccProfileException`) and JPEG APP2 `ICC_PROFILE\0`, PNG-16 RFC 2083 `iCCP`, and TIFF-16 tag `34675` embedding.
  - Four real gamut mapping intents (`GamutMappingEngine`: Relative Colorimetric, Perceptual Compression, Luminance-Preserving Chroma, Hue-Preserving Gamut) and honest display-space **Prova de cores (Soft Proofing)** (`SoftProofingEngine`) with out-of-gamut pixel percentage & overlay.
- **Unbounded 32-bit Float HDR, Ultra HDR Gain Maps & Monotonic Tone Mapping**:
  - Scene-referred 32-bit float planar HDR buffer (`HdrImageBuffer`) preserving values `> 1.0f` without premature SDR clipping across exposure, highlight recovery, RAW/DNG headroom (`RawProcessingEngine` `preserveExtendedHdrHeadroom`), LUT HDR policies, and single-pass unclamped optical/geometry warps (`OpticalCorrectionEngine` `allowExtendedRange = true`).
  - Genuine Android Ultra HDR v1.0 / ISO 21496-1 codec (`UltraHdrCodec` + `GainMapProcessor`): strict binary inspection (never trusting file extensions), synchronized EXIF-orientation primary+gain-map decoding, 1-ch & 3-ch bilinear gain-map reconstruction, fresh pixel-aligned gain-map regeneration after edits/crops/rotations, EXIF-preserving Ultra HDR JPEG packaging with XMP `Container:Directory` + `hdrgm:` + APP2 `MPF\0`, and post-export structural verification.
  - Five strictly monotonic tone mapping operators (`HdrToneMappingEngine`: BT.2390 EETF, ACES Filmic, Hable Uncharted, Extended Reinhard, and edge-aware Local Adaptive).
  - Extended 192-bin HDR histogram (`HdrHistogramProcessor` + `HdrHistogramOverlay`) showing SDR + extended HDR (+0..+4 EV) regions, SDR white reference divider, and out-of-gamut percentage.
  - Real Android display HDR capability detection (`HdrDisplayCapabilities`) with dynamic `window.colorMode` (`COLOR_MODE_HDR` / `COLOR_MODE_DEFAULT` restoration) and truthful hardware status reporting (`HDR ativo`, `Prévia SDR`, `HDR indisponível neste dispositivo`).
- **Guided Scene-Linear HDR Exposure Merging ("Mesclar HDR")**:
  - `HdrExposureMergeEngine` + `HdrMergeDialog`: EXIF EV extraction (`computeAbsoluteEv`), scene-similarity NCC & EV-spread validation, multiscale coarse-to-fine alignment, reference-frame motion detection & deghosting, hat-weighted 32-bit float radiance reconstruction, and atomic `.phhdr` persistence (`HdrAssetStore`) with orphan-safe cleanup.
- **v1.6 Audit Fixes**:
  - Transparent lens profile provenance audit (`docs/LENS_PROFILE_PROVENANCE_AUDIT.md`, `isApproximateCalibration = true` on reference profiles).
  - Eliminated full-frame bitmap `IntArray` allocation in `OpticalCorrectionEngine` and full-frame scratch arrays in `RawProcessingEngine.applyLinearRawNoiseReduction` via bounded strip/tile processing.

---

## [1.6] (versionCode 7) — Professional Lens Correction, Optical Profiles, Advanced Geometry & App Optimization

### Added
- **Optical Correction & High-Precision Resampling Engine (`com.example.optics.*`)**:
  - Single-pass composed inverse warp (`OpticalCorrectionEngine`) combining lens distortion, per-channel lateral chromatic aberration (R/G/B TCA), projective perspective homographies, guided geometry, straightening, rotation, flip, and crop in a single tiled resampling pass (`ImageResampler`: Bilinear for interactive drag, Bicubic Catmull-Rom for refined preview, Lanczos-3 for high-resolution export).
  - Five real mathematical lens distortion models (`OpticalCoordinateMapper`): Brown-Conrady (`k1, k2, k3, p1, p2`), Lensfun `poly3`, Lensfun `poly5`, Lensfun `ptlens` (`a, b, c`), and Fitzgibbon Division model, with Newton-Raphson forward/inverse mapping and inscribed zero-black-corner auto-crop.
  - Automatic lateral chromatic aberration estimator (`ChromaticAberrationProcessor`) via peripheral sub-pixel radial edge correlation with explicit confidence gating.
  - Edge-aware longitudinal **Defringe ("Remover franjas")** (`DefringeProcessor`) gated by Sobel luminance gradient & local contrast, preserving uniform purple/green photographic subjects, with interactive eyedropper hue sampling and affected-region overlay.
  - Linear-light IEC 61966-2-1 **Optical Vignette Compensation** (`OpticalVignetteProcessor`) with highlight roll-off and `maxGainLinear` noise protection, strictly separated from creative post-crop vignetting.
- **Verified Lens Profile Database & Double-Correction Prevention**:
  - Bundled attributed Lensfun XML v2 database (`assets/lens_profiles/ph_lensfun_verified.xml`, CC-BY-SA-3.0: 16 cameras, 13 lenses, zero fabricated smartphone profiles).
  - Security-hardened Lensfun XML & versioned PH Studio JSON v1 parser (`LensProfileParser`) rejecting DTD/XXE payloads and invalid coefficients, with SHA-256 profile checksums, focal/aperture/distance interpolation (`LensProfileMatcher`), and strict missing-profile export validation (`MissingLensProfileException`).
  - Smartphone & DNG double-correction prevention (`OpticalMetadataAnalyzer` + `DngBinaryDecoderBackend` opcode extraction for `WarpRectilinear`, `WarpFisheye`, `FixVignetteRadial`, `GainMap`) defaulting smartphone JPEGs/HEICs/Expert RAW to `LIKELY_ALREADY_CORRECTED` without automatic re-correction.
  - Optional local straight-line ("plumb-line") radial distortion calibration utility (`LensCalibrationEngine`) tagged `isApproximateCalibration = true`.
- **Automatic & Guided Perspective Geometry**:
  - Computer-vision `AutomaticGeometryAnalyzer` (Gaussian + Sobel NMS + Radon/Hough peak clustering) for automatic horizon leveling, vertical, horizontal, and full perspective correction with confidence-gated organic-scene skip.
  - Interactive **Geometria guiada** (`PerspectiveCorrectionEngine`) supporting 2 vertical, 2 horizontal, or 4 full rectification guide lines with degenerate/crossed-guide rejection, plus aspect ratio, shift X/Y, scale, rotation, and adjustable alignment grid overlays.
- **UI & Application Size Optimization**:
  - New **Óptica** 4-tab editor panel (`EditorOpticsPanel`), upgraded **Geometria** panel (`EditorCropMaskPanels`), interactive canvas guide lines & Defringe eyedropper (`EditorCanvas`), and `Óptica e Perfis de Lente` Settings summary.
  - Release R8 code shrinking + resource shrinking (`proguard-rules.pro` verified for Moshi/Room/ML Kit), AAB ABI/density/language splits, and preserved 16 KB ELF64 page alignment (`useLegacyPackaging = false`).

---

## [1.5] (versionCode 6) — Professional Object Removal, Healing, Cloning & Image Restoration

### Added
- **Non-Destructive 32-bit Float Restoration Engine (`com.example.restoration.*`)**:
  - **Remover objetos**: Two genuine 100% offline quality modes — **Rápido** (Telea Fast Marching directional gradient-guided inpainting) and **Detalhado** (Criminisi isophote-priority exemplar-based + seeded PatchMatch texture synthesis + local chromatic harmonization) — with brush, freehand lasso, persisted AI mask import (`Usar Máscara IA`), progress indicator, cancellation, and deterministic variation seeds (`Gerar variação`).
  - **Pincel de recuperação (Healing Brush)**: Automatic nearby source search (`SourceRegionFinder`) or manual source selection with 32-bit float Poisson gradient-domain seamless cloning (`EdgeAwareBlender`).
  - **Remover manchas (Spot Removal)**: Single-tap sensor dust and blemish removal with automatic texture/luminance matching and Poisson seamless blending.
  - **Carimbo de clonagem (Clone Stamp)**: Bilinear 32-bit float pixel cloning with aligned and non-aligned sampling, manual/auto source crosshair + link-line overlay, offset, rotation, scale, horizontal flip, feather, flow, and opacity.
  - **Correção por área (Patch Repair)**: Freehand lasso selection with manual/auto donor placement, seeded PatchMatch boundary refinement, and Poisson blending.
  - **Restaurar danos (Photo Damage Repair)**: Localized dust/speckle suppression, linear scratch ridge healing, and faded contrast/color recovery strictly inside the masked region.
- **Non-Destructive `PHR1` Restoration Asset Persistence (`RestorationAssetStore`)**:
  - Atomic writes, zlib-compressed 32-bit float RGBA patches, and embedded SHA-256 integrity verification under `filesDir/restoration_assets/`.
  - Strict export validation preventing silent omission of missing or corrupted restoration patches.
  - Protected orphan cleanup in Settings preserving active projects, edit history snapshots, and saved versions.
- **Stage 0.5 Canonical Pre-Crop Pipeline Integration**:
  - Integrated into both 8-bit Bitmap and 32-bit float RAW/DNG processing paths (supporting genuine 16-bit PNG and 16-bit TIFF export) with full crop/rotation/flip alignment and zero double-application.
- **Real On-Device ML Model Availability Probing**:
  - Upgraded `OnDeviceAiSegmentationEngine` with Google Play Services `ModuleInstall.areModulesAvailable(...)` and `GoogleApiAvailability` checks, explicit `AiModelAvailabilityState` states, live runtime verification/fallback tracking, and manual status refresh in Settings.
- **Reproducible Quantitative Quality Evaluation & v1.5 Regression Suite**:
  - Added `RestorationQualityMetrics` (PSNR, SSIM, Masked MAE, Boundary Discontinuity, Color Consistency) and `PhStudio15Test.kt`.

---

## [1.4] (versionCode 5) — Professional AI Masking & On-Device Intelligent Selection

- Integrated on-device Google ML Kit Selfie Segmentation (bundled offline) and Subject Segmentation (Play Services dynamic module) with honest fallback and failure reporting.
- Added Subject, Person, Background, Sky (`SkyMaskAnalyzer` + AI foreground exclusion), and Interactive Tap Object selection.
- Added edge-aware Guided Filter refinement, morphological expand/contract, feathering, threshold, density, multi-component boolean mask composition (`ADD`, `SUBTRACT`, `INTERSECT`), brush touch-up, 4 mask overlay modes, and edge-protected premultiplied background bokeh blur.
- Added lossless non-destructive AI mask persistence (`AiMaskStore`) and Settings orphan cleanup.
- Expanded automated test suite to 64 passing tests.

---

## [1.3] (versionCode 4) — Professional RAW/DNG Development & High-Bit-Depth Processing

- Implemented genuine Bayer CFA & Linear DNG decoding (`DngBinaryDecoderBackend`), 32-bit float linear RAW development (`RawProcessingEngine`), ProPhoto RGB / Display P3 / Adobe RGB / sRGB Linear working color spaces, and true 16-bit PNG & 16-bit TIFF export (`Png16BitEncoder`, `Tiff16BitEncoder`).
- Upgraded Room database cleanly to version 4 with non-destructive migrations.
- Expanded automated test suite to 52 passing tests.

---

## [1.2] (versionCode 3) — Professional Presets, LUTs, XMP & Color Profiles

- Added 3D `.cube` LUT engine (trilinear & tetrahedral interpolation), 20 original built-in LUTs, XMP preset import/export, portable preset packages, color profile management, and Room database version 3.
- Expanded automated test suite to 37 passing tests.

---

## [1.1] (versionCode 2) — Technical Audit, Stability & Performance Upgrade

- Connected GPU RuntimeShader (AGSL) live preview with automatic CPU fallback, float-precision tiled rendering with halo margins, strict export resolution validation, persistent edit history, and EXIF/GPS privacy safeguards.
- Established 26 automated regression tests.

---

## [1.0] (versionCode 1) — Initial PH Studio Release

- Native Kotlin / Jetpack Compose / Material Design 3 offline photo editor in Brazilian Portuguese with 60 original built-in presets, Light/Color/Curves/HSL/Detail/Effects/Geometry/Local Mask tools, Room local project library, and non-destructive editing.
