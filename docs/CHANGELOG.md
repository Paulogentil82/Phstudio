# PH Studio — Changelog

All notable versions of **PH Studio** (`com.aistudio.phstudio.kxrvmq`) are documented below.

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
