# PH Studio 1.4 — On-Device Machine Learning Models & Architecture

PH Studio 1.4 executes all intelligent masking, refinement, and depth-aware background blur **locally on the Android device**. No photographs or segmentation masks are transmitted to external servers.

---

## 1. Integrated On-Device Models

| Feature | Engine / Library | Model Distribution | Offline Capability |
| :--- | :--- | :--- | :--- |
| **Person / Portrait Selection** | Google ML Kit Selfie Segmentation (`com.google.mlkit:segmentation-selfie:16.0.0-beta6`) | Statically bundled TFLite model inside APK | **100% offline** immediately after installation |
| **Subject, Background & Multi-Subject Selection** | Google ML Kit Subject Segmentation (`com.google.android.gms:play-services-mlkit-subject-segmentation:16.0.0-beta1`) | Managed on-device module via Google Play Services (`mlkit.vision.DEPENDENCIES = subject_segment`) | Runs locally on-device once provisioned by Play Services; falls back honestly to bundled Selfie Segmentation when unavailable |
| **Sky Selection** | `SkyMaskAnalyzer` + AI Foreground Exclusion | Deterministic horizon-connected chromatic/gradient analysis combined with multiplicative ML foreground exclusion and guided edge filtering | **100% offline** |
| **Interactive Tap Object Selection** | ML Kit Multi-Subject + `InteractiveRegionSegmenter` | Matches ML Kit individual detected subjects at the tapped coordinate; falls back to edge-aware Lab/luminance region segmentation for secondary props/objects | **100% offline** (for fallback) / local on-device |

---

## 2. Why Sky Uses Computational Analysis + AI Foreground Exclusion

Neither `com.google.mlkit:segmentation-selfie` nor `play-services-mlkit-subject-segmentation` includes a dedicated semantic `sky` class. Rather than shipping a fabricated "AI Sky" label or an unverified binary blob, PH Studio 1.4 transparently implements:

1. Horizon-connected sky candidate estimation in the upper frame (`SkyMaskAnalyzer`).
2. Multiplicative exclusion using the on-device ML foreground mask (so people, buildings, or foreground subjects intersecting the sky are protected).
3. O(N) edge-aware Guided Filter refinement (`MaskRefinementProcessor`) to preserve clean transitions along rooflines, horizons, and silhouettes.

### Optional: Adding a Dedicated Bundled Neural Sky Model (LiteRT / MediaPipe)

If you wish to bundle a verified semantic sky segmentation `.tflite` model in a future release:

1. Place a verified Apache-2.0 / commercial-safe semantic segmentation `.tflite` model (for example, MediaPipe Image Segmenter `deeplab_v3.tflite` or a dedicated sky-matte TFLite model) under `app/src/main/assets/models/`.
2. Add the official `com.google.mediapipe:tasks-vision` or `org.tensorflow:tensorflow-lite-task-vision` dependency to `gradle/libs.versions.toml` and `app/build.gradle.kts`.
3. Extend `AiSegmentationBackend` in `com.example.aimask.OnDeviceAiSegmentationEngine` with a `runSkySegmentation(bitmap)` method reading the sky class confidence channel, and keep `SkyMaskAnalyzer` as the automatic fallback.

---

## 3. High-Bit-Depth Pipeline & Persistence Details

- **32-bit Float Compatibility**: All AI masks are stored and sampled as 32-bit floating-point alpha mattes (`FloatMaskBuffer`) with bilinear interpolation, working identically on 8-bit JPEG/PNG/WebP/HEIF images and 32-bit float RAW/DNG pipelines (including 16-bit PNG and 16-bit TIFF exports).
- **Non-Destructive Storage**: Compact lossless PNG mattes are persisted in `context.filesDir/ai_masks/<uuid>.png` and referenced by ID from `MaskLayer.aiMaskAssetId` and `MaskSubComponent.aiMaskAssetId` inside Room project JSON (preserving Room database version 4 with zero destructive migrations).
- **Background Blur (Bokeh)**: Uses premultiplied alpha-weighted Gaussian bokeh (`BackgroundBlurProcessor`) with specular highlight boost and halo-aware tiling (`EffectsProcessor.computeRequiredHalo`) so high-resolution exports have zero foreground halo bleeding or tile seams.
- **Play Policy Compliance**: No external `.dex`/`.jar`/`.so` dynamic code loading and no broad storage permissions (`READ_EXTERNAL_STORAGE` / `READ_MEDIA_IMAGES`).
