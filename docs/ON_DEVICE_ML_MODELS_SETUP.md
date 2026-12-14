# PH Studio 1.5 — On-Device Machine Learning Models, Availability Detection & Architecture

PH Studio executes all intelligent masking, refinement, depth-aware background blur, and photographic restoration **locally on the Android device**. No photographs, masks, or restoration patches are transmitted to external servers.

---

## 1. Integrated On-Device Models & Verified Status

| Feature | Engine / Library | Model Distribution | Offline Capability |
| :--- | :--- | :--- | :--- |
| **Person / Portrait Selection** | Google ML Kit Selfie Segmentation (`com.google.mlkit:segmentation-selfie:16.0.0-beta6`) | Statically bundled TFLite model inside APK | **100% offline** immediately after installation |
| **Subject, Background & Multi-Subject Selection** | Google ML Kit Subject Segmentation (`com.google.android.gms:play-services-mlkit-subject-segmentation:16.0.0-beta1`) | Managed on-device module via Google Play Services (`mlkit.vision.DEPENDENCIES = subject_segment`) | Runs locally on-device once provisioned by Google Play Services; **NOT** statically bundled inside the APK. Automatically falls back to bundled Selfie Segmentation when unavailable |
| **Sky Selection** | `SkyMaskAnalyzer` + AI Foreground Exclusion | Deterministic horizon-connected chromatic/gradient analysis combined with multiplicative ML foreground exclusion and guided edge filtering | **100% offline** |
| **Interactive Tap Object Selection** | ML Kit Multi-Subject + `InteractiveRegionSegmenter` | Matches ML Kit individual detected subjects at the tapped coordinate; falls back to edge-aware Lab/luminance region segmentation for secondary props/objects | **100% offline** (fallback) / local on-device |
| **Object Removal, Healing, Cloning & Restoration** | Classical 32-bit Float Engine (`com.example.restoration.*`) | Telea Fast Marching directional inpainting (`Rápido`), Criminisi Exemplar + Seeded PatchMatch texture synthesis (`Detalhado`), Poisson gradient-domain seamless cloning, bilinear Clone Stamp, and localized dust/scratch repair | **100% offline** |

---

## 2. Version 1.5 Model Availability Detection Improvements

Prior to PH Studio 1.5, checking whether ML Kit Subject Segmentation was usable relied only on `Class.forName(...)`, which proved that the Java API classes were compiled into the APK rather than verifying whether Google Play Services had actually provisioned the dynamic TFLite module on the device.

PH Studio 1.5 resolves this via `AiModelAvailabilityState` and `MlKitOnDeviceBackend.probeSubjectModelAvailability()` in `com.example.aimask.OnDeviceAiSegmentationEngine`:

1. **Google Play Services check**: Queries `GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)`.
2. **Real dynamic module availability query**: Queries `ModuleInstall.getClient(context).areModulesAvailable(subjectSegmenter)` asynchronously.
3. **Explicit state machine (`AiModelAvailabilityState`)**:
   - `BUNDLED_OFFLINE` — Statically bundled model present inside APK (`Selfie Segmentation`).
   - `MODEL_AVAILABLE` — Play Services confirmed the dynamic module is provisioned locally.
   - `API_INSTALLED_NOT_PROVISIONED` — API classes exist, but Play Services reports the dynamic module is not yet downloaded/provisioned on this device.
   - `INITIALIZATION_FAILED` — Play Services or module check failed with an explicit diagnostic message.
   - `INFERENCE_VERIFIED` — Real inference succeeded on-device during the current session.
   - `OFFLINE_FALLBACK_ACTIVE` — Play Services Subject Segmentation failed at runtime and PH Studio honestly fell back to bundled offline Selfie Segmentation.
   - `UNAVAILABLE` — Capability not installed/unavailable.
4. **Settings UI integration**: The Settings screen triggers `refreshModelCapabilitiesStatus()` on open and exposes a manual **"Verificar disponibilidade"** button so users can verify real on-device model readiness at any time.

---

## 3. Investigation of Additional Bundled Neural Models (v1.5 Audit)

During PH Studio 1.5 development, three candidate offline neural model additions were evaluated under strict license, build-container, and APK-size constraints:

### A. Offline General-Foreground Segmentation (Bundled Alternative to Play Services)
- **Finding**: Google ML Kit distributes Subject Segmentation exclusively as a Google Play Services dynamic module (`play-services-mlkit-subject-segmentation`), with no official standalone bundled Maven artifact equivalent to `segmentation-selfie`. Standalone foreground/salient-object segmentation `.tflite` weights (e.g., U²-Net / IS-Net / DeepLabV3) are not shipped as official Maven artifacts in the offline build environment and must be externally audited and bundled into `app/src/main/assets/models/`.
- **Decision**: Keep bundled `segmentation-selfie` as the guaranteed 100% offline portrait fallback and report Play Services Subject Segmentation availability accurately via `ModuleInstall`.

### B. Dedicated Neural Sky Segmentation
- **Finding**: Neither `com.google.mlkit:segmentation-selfie` nor `play-services-mlkit-subject-segmentation` includes a semantic `sky` class. No verified Apache-2.0 sky-segmentation `.tflite` weight file is pre-bundled in this repository.
- **Decision**: Preserve the honest, 100% offline `SkyMaskAnalyzer` + AI foreground exclusion + Guided Filter pipeline and never claim a dedicated neural sky model is present.

### C. Optional On-Device Neural Inpainting (LaMa / MI-GAN / LiteRT)
- **Finding**: Evaluating neural inpainting models (such as LaMa-Dilated FP16 ~50–100 MB or MI-GAN quantized ~25–45 MB) confirmed that:
  1. No verified, license-audited `.tflite`/`.ort` inpainting weights are bundled in the repository or available from official Maven Central/Google Maven artifacts.
  2. Downloading unverified third-party model weights at runtime is prohibited by PH Studio's offline-first and Google Play integrity policies.
  3. Bundling unverified weights would violate license clarity and inflate APK size significantly without physical-device latency verification.
- **Decision**: PH Studio 1.5 exposes **only two honest, deterministic, 100% offline restoration quality modes**:
  - **`Rápido`** — Telea Fast Marching directional gradient-guided inpainting.
  - **`Detalhado`** — Criminisi isophote-priority exemplar-based + seeded PatchMatch texture synthesis + Poisson gradient-domain seamless blending.
  - An **"Inteligente"** neural quality mode is intentionally **omitted** so users are never misled by a fake neural label.

---

## 4. How to Integrate Future Verified Bundled Models (LiteRT / MediaPipe)

If verified Apache-2.0 / MIT `.tflite` weights are later added to the repository:

1. Place verified model files in `app/src/main/assets/models/` with matching `LICENSE` and SHA-256 manifest entries.
2. Add official LiteRT / MediaPipe dependencies (`com.google.ai.edge.litert` or `com.google.mediapipe:tasks-vision`) to `gradle/libs.versions.toml` and `app/build.gradle.kts`.
3. For semantic sky segmentation, extend `AiSegmentationBackend.runSkySegmentation(bitmap)` while keeping `SkyMaskAnalyzer` as automatic fallback.
4. For neural inpainting, implement a dedicated `NeuralInpaintingProcessor` behind `RestorationQualityMode.NEURAL` only once real quantized TFLite inference is verified with latency and memory benchmarks on physical Android hardware.

---

## 5. High-Bit-Depth Pipeline, Persistence & Play Policy Compliance

- **32-bit Float Compatibility**: All AI masks (`FloatMaskBuffer`) and restoration patches (`FloatRestorationPatch`) operate in 32-bit floating-point precision, supporting both 8-bit images and 32-bit float RAW/DNG pipelines (including genuine 16-bit PNG and 16-bit TIFF export).
- **Non-Destructive Storage**:
  - AI masks: `context.filesDir/ai_masks/<uuid>.png`
  - Restoration patches: `context.filesDir/restoration_assets/<uuid>.phr` (atomic write, zlib-compressed 32-bit float RGBA, embedded SHA-256 checksum)
- **Play Policy Compliance**: Zero dynamic executable code loading (`.dex`/`.jar`/`.so`), zero cloud telemetry, zero broad storage permissions (`READ_EXTERNAL_STORAGE` / `READ_MEDIA_IMAGES`).
