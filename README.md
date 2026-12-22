# AI3D Studio for PICO (native Kotlin)

AI3D Studio is a native Android spatial app for PICO Space Pro on PICO OS 6. Use it to generate assets with your own AI3D API key, track jobs, and inspect models and splats in a separate window in Shared Space. The app uses Kotlin, PICO Spatial SDK 6.3.4, and the AI3D v2 API. [PICO Spatial SDK](https://developer.picoxr.com/document/spatial-sdk/) · [AI3D API reference](https://api.ai3d.dev/v2/docs)

The [Unity edition](https://github.com/ai3d-dev/pico-unity/blob/main/README.md) uses Unity and PICO SpatialAdapter and keeps 3D inspection in its workspace window. This native edition uses a system-managed preview volume and previews USDZ, FBX, PLY, SPZ, and WebP in addition to the formats shared by both clients.

[Download v0.1.1 for sideloading](https://github.com/ai3d-dev/pico/releases/download/v0.1.1/AI3DStudio-PICO-Native.apk) · [Release notes and checksum](https://github.com/ai3d-dev/pico/releases/tag/v0.1.1)

Install the development-signed APK with `adb install -r AI3DStudio-PICO-Native.apk` on a connected ARM64 PICO OS 6 device or emulator. Look for **AI3D Studio Native** in the launcher.

## Use the workspace

1. Open **Account → Enter API key** and enter a scoped key with the required permissions and spending limits. Select **Keep this key on this headset** if you want to reuse it in future sessions, then choose **Connect**. Enable private jobs on your key if its results should be private. [AI3D account](https://api.ai3d.dev/v2/#account)
2. Open **Create**, search the live catalog, and select **Set up** on a model. Its form may ask for a prompt, an existing job ID, a public HTTPS reference, or an uploaded file. **Read model guide** and **Model options** are available where supported. Use **Edit request JSON** to supply the complete request body for a workflow with specialized inputs. [AI3D model guides](https://api.ai3d.dev/v2/model-guides)
3. Choose **Review estimate** or **Review generation**, check the reservation estimate when available, then choose **Submit job**. Billable jobs use prepaid credits, and the final charge may differ from the estimate. [AI3D API integration guide](https://api.ai3d.dev/v2/llms.txt)
4. Open **Jobs** to track progress, browse creation history, or find an existing job by ID. Open available artifacts while a job is finalizing or after it fails. Choose **Save file** to export a result through the system document picker.

Catalog prices use default inputs. A rate per output second can change the total when you change duration. Check the request-specific quote when available. [Catalog snapshot for v0.1.1](docs/catalog-0.1.1.json)

Opening JSON starts from the current form. If you edit JSON, discard those edits explicitly to go back to the form. Check the target job and visibility before confirming a sharing change. Public sharing can expose the original input image.

**Tools** uses the live OpenAPI schema to show supported customer operations, including rig checks, automatic rigging, AniGen, World Labs, scene composition, job metadata, sharing, and read-only queries. Available models and tools depend on provider availability, entitlements, and key permissions. Use the AI3D portal for account administration and credit purchases. [AI3D OpenAPI schema](https://api.ai3d.dev/v2/openapi.json)

### Preview and export

The planar workspace supports gaze and pinch, controller rays, and keyboard navigation. **Try 3D preview** opens the bundled field camera offline. In the preview window, drag the model to turn it, use the spatial scale gesture to zoom, or use the labeled toolbar controls. **Reset** restores the starting orientation and scale.

| Action | Formats | Client limit per file |
| --- | --- | --- |
| Upload an image reference | PNG, JPEG, WebP | 10 MiB |
| Upload a video reference | MP4, MOV, WebM | 30 MiB |
| Open spatial preview | GLB, USDZ, OBJ, STL, FBX, PLY, SPZ | 128 MiB |
| Show image in Jobs | JPEG, PNG, WebP | 128 MiB |
| Save file | Downloadable AI3D artifacts, including formats that need an external viewer | 512 MiB |

Preview availability depends on the file and its contents. The toolbar shows **Play**, **Pause**, **Resume**, and **Next clip** as applicable when the PICO renderer finds embedded animation in GLB or USDZ. Saving exports the original artifact.

### Credentials and recovery

The credential window masks the key, requests screenshot and screen-recording protection, disables autofill, and asks the keyboard to avoid personalized learning. The app validates the key with a read-only account request before keeping it. The optional remembered key is encrypted with Android Keystore in app-private, backup-excluded storage. Removing the key in **Account** deletes the local credential and ends the session. Key revocation is handled in the AI3D portal.

API and artifact requests use HTTPS to `api.ai3d.dev`. The client rejects redirects and sends bearer credentials only to that origin. The app uses the system document picker for selected input and export files. Downloaded previews share a 256 MiB app cache. Jobs displays one expanded image at a time. Switching accounts or disconnecting clears the model and title from a private preview window. Previously downloaded files can remain in app-private cache until eviction. If a saved key cannot be read, remove it from Account before reconnecting.

Before submitting a job, the app stores its request ID and fingerprint on the headset. If a response is interrupted, open **Jobs → Pending submission → Check request** to see whether AI3D accepted it. An identical retry with the same key can reuse the recorded ID. Use **Forget request** to clear local tracking after checking creation history. A remote job can continue and incur charges after the local record is cleared. If AI3D shows `submission_unknown`, check the original job before submitting a replacement.

## Build and install

- Use JDK 17 or 21 with Android SDK Platform 35, Build Tools 35.0.0, and Android SDK Platform-Tools. The checked-in Gradle wrapper uses Gradle 8.10.2. Set `JAVA_HOME` and `ANDROID_HOME` for command-line builds or configure the Gradle JDK and SDK path in Android Studio. [Android Gradle Plugin 8.8 requirements](https://developer.android.com/build/releases/agp-8-8-0-release-notes)
- Use a PICO Space Pro running PICO OS 6 or the PICO OS 6 Emulator. The APK targets ARM64 and requires Android API level 35. Use PICO’s emulator to exercise spatial rendering and input. [PICO Emulator guide](https://developer.picoxr.com/document/pico-cli/emulator-guide/)
- The first build resolves dependencies from Google Maven, Maven Central, the Gradle Plugin Portal, and PICO's configured Maven repository. [Gradle repository configuration](settings.gradle.kts)

Clone the repository and open its root in Android Studio, or build from a terminal. On Windows use `gradlew.bat`.

```sh
git clone https://github.com/ai3d-dev/pico.git
cd pico
```

From the repository root, build a debug APK and run the local tests and lint.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
adb devices -l
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.ai3d.pico/.LaunchActivity
```

With multiple devices attached, use `adb -s SERIAL` for install and launch. In Android Studio, open the repository root and run the `app` configuration against your connected PICO target.

### Validate a build

- The JVM tests cover request drafts, visibility, source validation, pricing, credential transitions, preview ownership, cache limits, recovery IDs and transport restrictions. They run without a headset or API key. The test and lint reports are generated at `app/build/reports/tests/testDebugUnitTest/index.html` and `app/build/reports/lint-results-debug.html`.
- For a keyless smoke test, open **Create** to load the live catalog, then open **Try 3D preview**. Turn, zoom, and reset the field camera in its separate window. Look to the right of the panel if the preview is outside your initial view.
- With a read-only key, connect in **Account**, check the connection, open an existing result in **Jobs**, and preview or save an available artifact. These checks avoid submitting a billable job.
- Use a physical headset for final checks of gaze and pinch, controller rays, keyboard input, and 3D preview performance.

## Code map

| Code | Responsibility |
| --- | --- |
| [SpatialApplication.kt](app/src/main/java/dev/ai3d/pico/SpatialApplication.kt), [Studio.kt](app/src/main/java/dev/ai3d/pico/Studio.kt) | App entry point, planar workspace, and navigation |
| [Catalog.kt](app/src/main/java/dev/ai3d/pico/Catalog.kt), [WorkflowFields.kt](app/src/main/java/dev/ai3d/pico/WorkflowFields.kt), [WorkflowScreen.kt](app/src/main/java/dev/ai3d/pico/WorkflowScreen.kt) | Catalog and OpenAPI parsing, request forms, and generation review |
| [Ai3dApi.kt](app/src/main/java/dev/ai3d/pico/Ai3dApi.kt), [StudioState.kt](app/src/main/java/dev/ai3d/pico/StudioState.kt) | API transport, session state, submission recovery, and file transfers |
| [JobsScreen.kt](app/src/main/java/dev/ai3d/pico/JobsScreen.kt), [SpatialPreview.kt](app/src/main/java/dev/ai3d/pico/SpatialPreview.kt) | Job history, artifacts, and volumetric inspection |
| [SecureKeyActivity.kt](app/src/main/java/dev/ai3d/pico/SecureKeyActivity.kt), [KeyStore.kt](app/src/main/java/dev/ai3d/pico/KeyStore.kt), [DocumentsActivity.kt](app/src/main/java/dev/ai3d/pico/DocumentsActivity.kt) | Protected key entry, optional credential storage, and system file pickers |

Third-party attribution is in [NOTICE](NOTICE).
