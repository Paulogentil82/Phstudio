# PH Studio 1.5 — Object Removal, Healing, Cloning & Photographic Restoration Architecture

PH Studio 1.5 introduces a modular, 100% offline, non-destructive **32-bit floating-point photographic restoration subsystem** (`com.example.restoration.*`) designed to work seamlessly across JPEG, PNG, WebP, HEIF, and 12/14/16-bit RAW/DNG images.

---

## 1. Non-Destructive Pipeline Order & Canonical Coordinates

All restoration operations are stored and applied in **canonical pre-crop normalized coordinates `[0..1] × [0..1]`** on the orientation-normalized source image.

### Exact Execution Order in `ImageProcessingEngine`
1. **Stage 0 — RAW/DNG Linear Development** (if source is RAW/DNG: demosaic, black/white level, white balance, working color space in 32-bit float).
2. **Stage 0.5 — Committed Non-Destructive Restoration Patches (`ImageRestorationEngine.applyCommittedPatchesToTile`)**:
   - Applied **before** global Light, Tone Curves, Color/HSL, LUTs, Detail, Effects, and Local AI Masks so that subsequent color grading, presets, LUTs, and masks naturally grade the restored pixels without seams or halos.
   - Applied **before** Crop, Straighten, Rotation, Flip, and Perspective transforms so cropping or rotating the image later never misaligns committed restorations.
   - Executed identically inside both `processPixelsTiled` (8-bit source converted to 32-bit float) and `processFloatBufferTiled` (32-bit float RAW/DNG source), ensuring **single application** (never double-applied) and full preservation of 16-bit PNG / 16-bit TIFF export depth.
   - GPU AGSL preview shortcut (`RuntimeShaderPreview.supportsFullSettingsOnGpu`) automatically yields to the full 32-bit float tiled CPU pipeline whenever any enabled restoration operation is active.
3. **Stages 1–10** — Light, Tone Curves, Color, HSL, Split Toning, Vignette, Film Grain, 3D LUT, Detail/Denoise, Local AI Masks + Background Bokeh, Crop/Geometry.

---

## 2. Implemented Restoration Tools & Algorithms

| Tool (UI Label) | Enum (`RestorationToolType`) | Algorithm & Capabilities |
| :--- | :--- | :--- |
| **Remover objetos** | `OBJECT_REMOVAL` | **Rápido**: Telea-style Fast Marching min-heap Eikonal directional gradient-guided inpainting (`ALGO_FAST_TELEA`). **Detalhado**: Criminisi isophote-priority exemplar-based synthesis + deterministic seeded PatchMatch (`ALGO_DETAILED_EXEMPLAR`) + local chromatic harmonization. Supports Brush, Freehand Lasso, and persisted AI Masks (`Usar Máscara IA`), progress reporting, coroutine cancellation, and alternative seed variants (`Gerar variação`). |
| **Pincel de recuperação** | `HEALING_BRUSH` | Automatic nearby source region search (`SourceRegionFinder`, scoring border-ring RGB color, luminance, gradient magnitude, texture variance, and proximity) or manual source selection, followed by **32-bit float Poisson gradient-domain seamless cloning** (`EdgeAwareBlender`, Successive Over-Relaxation `ω = 1.65`) with local boundary color adaptation. |
| **Remover manchas** | `SPOT_REMOVAL` | Single-tap circular spot removal using `SourceRegionFinder` + Poisson gradient-domain seamless blending for sensor dust, lens spots, and small blemishes while preserving surrounding luminance and texture. |
| **Carimbo de clonagem** | `CLONE_STAMP` | True bilinear 32-bit float pixel transfer (`CloneStampProcessor`) with manual or automatic source selection, **aligned** and **non-aligned** sampling modes, independent horizontal/vertical offset, rotation (`-180°..+180°`), scale (`0.5x..2.0x`), horizontal flip, soft feathering, flow, and opacity. |
| **Correção por área** | `PATCH_REPAIR` | Freehand lasso selection (`RestorationMaskBuilder` even-odd polygon rasterizer) with manual or automatic source placement, seeded PatchMatch boundary micro-refinement (`PatchMatchProcessor`), and Poisson gradient-domain seamless blending. |
| **Restaurar danos** | `PHOTO_DAMAGE_REPAIR` | Strictly localized inside the user's brush/lasso selection (`PhotoDamageRepairProcessor`): outlier-gated 3×3 median dust/speckle suppression, directional 2px linear scratch ridge healing, and localized faded-contrast / chromatic-cast recovery. Never blurs unselected regions or alters facial/body geometry. |

---

## 3. Non-Destructive Persistence & Data Integrity (`PHR1` Asset Format)

Restoration operations are persisted non-destructively without touching original photographs and without requiring a destructive Room migration (preserving Room database version 4):

- **Project Metadata (`AdjustmentSettings.restoration: RestorationSettings`)**: Serialized via Moshi JSON inside existing project adjustments, edit history snapshots, and saved versions. Fully backward-compatible with v1.0–v1.4 JSON payloads (absent `restoration` field defaults cleanly to empty `RestorationSettings()`).
- **Binary Patch Storage (`filesDir/restoration_assets/<uuid>.phr`)**:
  - **Atomic writes**: Written to `<uuid>.phr.tmp`, flushed, and atomically renamed to `<uuid>.phr`.
  - **Header & Integrity**: `PHR1` magic header + patch dimensions (`width`, `height`) + normalized ROI (`roiLeft`, `roiTop`, `roiWidth`, `roiHeight`) + **32-byte SHA-256 checksum** over the zlib-compressed 32-bit float RGBA payload.
  - **Strict Export Validation**: Before exporting, `ImageExporter` and `ImageProcessingEngine` run `ImageRestorationEngine.validateRestorationAssetsStrict(...)`. Missing (`MissingRestorationAssetException`) or checksum-failing (`CorruptedRestorationAssetException`) assets fail explicitly with an actionable Portuguese error instead of silently dropping edits.
  - **Protected Orphan Cleanup**: Settings displays active restoration asset count and disk usage independently from thumbnail cache clearing. Pruning collects all `allReferencedRestorationAssetIds()` across active projects, edit history snapshots, and saved versions before deleting unreferenced `.phr` files.

---

## 4. Memory Safety & ROI Bounding

`RestorationMemoryEstimator` computes a tight Region-of-Interest (ROI) bounding box around each operation's selection plus sufficient context margin for exemplar search and Poisson boundary conditions:

- Rejects empty selections (`RestorationSelectionException`).
- Enforces maximum selection coverage (`72%` of full frame) to prevent degenerate full-frame inpainting hallucinations.
- Estimates working float buffer memory against available JVM heap headroom (`RestorationMemoryException`) before allocating large buffers, ensuring safe operation on large DSLR/mirrorless RAW frames.

---

## 5. Reproducible Quality Evaluation Methodology

`RestorationQualityMetrics` (verified in `PhStudio15Test.restorationQualityEvaluationBenchmark_reportsPsnrSsimAndBoundaryMetricsAcrossScenes`) evaluates restoration fidelity quantitatively against known ground-truth images across five standardized synthetic photographic scenarios:

1. **Uniform Sky** (smooth blue luminance/chroma gradient with dark foreign object).
2. **Repeating Architectural Stripes** (periodic vertical line structure).
3. **Textured Background** (periodic woven foliage/fabric texture).
4. **Shadow & Illumination Gradient** (diagonal shadow transition across neutral surface).
5. **Small Sensor Spot Removal** (compact dark sensor dust spot on textured surface).

For each scenario, five objective metrics are measured strictly over the target mask and its 2-pixel transition border:
- **PSNR (dB)** — Peak Signal-to-Noise Ratio inside the restored region.
- **SSIM** — Structural Similarity Index (luminance, contrast, structure).
- **Masked MAE** — Mean Absolute Error in `[0..1]` float range inside the restored region.
- **Boundary Discontinuity** — Mean absolute gradient step across the mask boundary relative to ground truth.
- **Color Consistency** — Mean RGB chromatic drift between reconstructed interior and ground truth.

---

## 6. Known Classical Restoration Limitations

Because PH Studio 1.5 operates 100% offline with classical signal-processing and exemplar algorithms (no cloud AI or bundled heavy diffusion models):

- **Large complex semantic occlusions** (e.g., removing a large foreground subject blocking an unseen face, text, or intricate unique architecture) cannot invent unseen semantic objects and may exhibit texture repetition.
- **Best results** are achieved on spots, sensor dust, blemishes, scratches, power lines, poles, trash/clutter against natural/textured/gradient backgrounds, and patch transfers with clean nearby donor areas.
- **Regenerating variations** (`Gerar variação`) or switching between `Rápido`, `Detalhado`, `Carimbo de clonagem`, and `Correção por área` gives photographers direct deterministic control when automatic exemplar matching picks a suboptimal donor patch.
