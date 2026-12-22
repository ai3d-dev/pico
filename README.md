# AI3D Studio for PICO

A Kotlin app for PICO OS 6, built with PICO Spatial SDK 6.3.4. It connects directly to the AI3D v2 API using the headset user's own key.

## Use the app

1. Open **Account → Enter API key**. Choose **Keep this key on this headset** to use it in future sessions. Use a scoped key from your AI3D account and enable its private-jobs setting for private results. [AI3D account](https://api.ai3d.dev/v2/#account)
2. Open **Create** and select a model from the live catalog. Enter a prompt, paste a public HTTPS reference, upload supported media from the headset, or enter an existing job ID as the model requires. **Model options** exposes additional inputs. **Edit request JSON** accepts a complete documented request for workflows with specialized parameters.
3. Review the estimated reservation and confirm the generation. AI3D uses prepaid credits for billable operations.
4. Follow jobs in **Jobs**. Open an artifact as it becomes available, including partial results on jobs that are finalizing or failed. Save results to a location you choose on the headset.

**Tools** uses the live OpenAPI description to make supported customer operations available, including rig checks, automatic rigging, AniGen, World Labs, scene composition, job metadata, sharing, and read-only queries. Live provider availability, model entitlements, and key permissions apply. AI3D account management, credit purchases, and operator-only endpoints use the AI3D portal or the appropriate administrative integration.

## Spatial interaction

Create, Jobs, Tools, and Account share a stable planar workspace. Spatial UI controls support the platform's input paths, including gaze and pinch, controller ray, and keyboard navigation. Text prompts and structured choices stay in the planar workspace. Model inspection opens a separate volumetric window on demand.

Use **Try 3D preview** to inspect the bundled field camera offline. Turn and scale it with spatial gestures or the labeled controls. **Reset** restores the initial framing. The preview loads supported meshes and PLY/SPZ splats through the PICO renderer. GLB and USDZ models with embedded clips expose playback controls. Loading is bounded, and every downloadable artifact can be saved from its job within the client download limit. Image artifacts have a panel preview. Other formats can be exported for use in an appropriate viewer.

## Build and run

Use JDK 17 or 21 and Android SDK Platform 35 with Build Tools 35.0.0. Set `ANDROID_HOME` or use Android Studio's local SDK configuration. Gradle resolves the PICO SDK from PICO's Maven repository.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.ai3d.pico/.LaunchActivity
```

Use a PICO OS 6 headset or the [PICO OS 6 Emulator](https://developer.picoxr.com/document/spatial-toolkit/install-pico-emulator/). The APK targets ARM64. A stock Android emulator cannot exercise the spatial renderer. For a smoke test without a key or a charge, open the live model catalog and the bundled preview. With a read-only key, sign in and open existing jobs and artifacts without creating a generation.

## Credentials and interrupted submissions

The app uses masked key entry with Android screenshot protection, autofill disabled, and a keyboard request to disable personalized learning for the key field. An opt-in remembered key is encrypted with Android Keystore and kept in backup-excluded private storage. **Disconnect** removes the local key. The API client sends bearer credentials only to `https://api.ai3d.dev/v2` over TLS and disables redirects for API and artifact requests.

The app records an idempotency ID before sending a job. Recover an interrupted submission from **Jobs**. An identical request can reuse its ID until AI3D returns a job or the user explicitly clears the pending record. Review any `submission_unknown` job in AI3D before starting a replacement.

[PICO design guidelines](https://developer.picoxr.com/design/) · [AI3D API guide](https://api.ai3d.dev/v2/llms.txt)
