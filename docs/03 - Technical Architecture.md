# **03 \- Technical Architecture (DraftDeck Keyboard)**

**Phase 03 Status:** **COMPLETE** (`v0.0.1-skeleton` compiled, signed via GitHub Actions, installed via Obtainium, and 10-point hardware smoke-tested on Google TV Streamer 4K; Manager Gate Check spec-sync applied and Phase 04 `v0.1.0-mic` / `v0.1.1-mic` hardware outcomes synced).

# **1\. Identity, Positioning & Core Decisions**

* **App Identity & Public Repo:** Friendly name **DraftDeck Keyboard** \| Application ID `io.github.zymb26.draftdeck` \| Public GitHub repository `zymb26/draftdeck` (cloned in Termux at `~/draftdeck`, default branch `main`) \| Signed release APK `draftdeck-<tag>.apk` (Obtainium regex `^draftdeck-.*\.apk$`).  
* **Independent BYOK Positioning:** DraftDeck uses a **100% independent Bring-Your-Own-Key (BYOK) voice and AI cleanup stack**. Raw 16 kHz PCM audio is buffered strictly in volatile RAM and sent directly to the user's configured STT/LLM provider with zero Google Assistant or Android system speech-recognizer dependency—which is why DraftDeck requests `RECORD_AUDIO` directly.  
* **From-Scratch Minimal Kotlin IME:** Built cleanly from `InputMethodService` (no legacy Java TV keyboard fork, no phone-centric dictionary/composing-text engine) for a \~3–5 MB APK, fast cold-start, zero-composition `commitText()` insertion, and full control over D-pad focus trapping and floating insets.  
* **Pure Programmatic Android Views:** Both the IME floating deck and `SettingsActivity` use programmatic Kotlin Android Views (no Jetpack Compose), eliminating `InputMethodService` `LifecycleOwner`/`SavedStateRegistryOwner` bridge boilerplate and first-frame TV composition jank.  
* **Universal 32-Bit ABI Compatibility:** Target hardware (Google TV Streamer 4K, paired primarily with the Onn 4K remote plus secondary Google TV Streamer Remote) runs Android TV 14 on **32-bit ARM (`armeabi-v7a`)**. Builds remain universal pure Kotlin/JVM bytecode with no ABI splits and no `arm64-v8a`\-only native dependencies.

# **2\. IME Window, Virtual Focus & DPI-Safe Scaling**

## **2.1 TV IME Lifecycle & True Pass-Through Insets**

* **TV Overrides:** `TvKeyboardService` explicitly overrides:  
  * `onEvaluateFullscreenMode(): Boolean = false` (prevents Android TV from forcing full-screen extract UI).  
  * `onEvaluateInputViewShown(): Boolean = true` (forces the soft IME to display even when Android TV reports a paired remote/hardware keyboard attached).  
* **Viewport-Sized Root Container:** Because AOSP `InputMethodService.setInputView()` replaces the returned view's `LayoutParams` with `MATCH_PARENT × WRAP_CONTENT` inside `SoftInputWindow`, the transparent root `FrameLayout` enforces usable viewport height via `onMeasure()` / `minimumHeight`—computed from `WindowManager.getMaximumWindowMetrics()` minus system bars/display cutout and refreshed in `onConfigurationChanged()` and `onInitializeInterface()`. This keeps all 8 perimeter dock zones (including Top and Center) anchored accurately without collapsing to the bottom.  
* **True Pass-Through `onComputeInsets()`:**  
  * `outInsets.contentTopInsets = decorView.height` and `outInsets.visibleTopInsets = decorView.height` so Chrome, WebView, and native apps never resize or reflow behind the floating deck.  
  * `outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION`.  
  * `outInsets.touchableRegion` is computed strictly in **IME window (`DecorView`) coordinates** via `card.getLocationInWindow()` around the visible floating card, dynamically expanding when the Draft Box or `Fn` overlay opens and re-syncing on every layout/dock change.  
  * Clicks outside the card pass straight through to the host app (clicking blank non-editable space naturally lets the host app blur the field and hide the IME); Hide ⌄ provides guaranteed 1-click dismissal.

## **2.2 Virtual Focus Controller (`FLAG_NOT_FOCUSABLE` D-Pad Fix)**

Because standard IME windows carry `WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE` to keep the host app's input field focused and `InputConnection` alive, standard Android View focus (`requestFocus()`, `nextFocus*`) is unreliable inside an IME.

* **`VirtualFocusController`:** Maintains the active virtual focus coordinate across the active surface (Top Action Bar / Live Status Strip, optional Draft Box bar, 12×5 Main/Alt grid, or `Fn` overlay) and renders the custom focus ring directly on the active key/control.  
* **Opening Sync & Focus Reset:** Initial UI sync (password-field state, Submit label) and center (G / H) opening-focus reset live in `onStartInputView(info, restarting)`—explicitly **skipping** the focus reset when `restarting == true` so Chrome DOM re-renders don't yank focus mid-typing.  
* **D-Pad, Paired Key-Up & API 36 Back Swallowing:**  
  * Declare `android:enableOnBackInvokedCallback="false"` on `<application>` in `AndroidManifest.xml` and call `setBackDisposition(BACK_DISPOSITION_WILL_NOT_DISMISS)` in `TvKeyboardService` so Android 16 (API 36\) predictive back never bypasses swallowed `KEYCODE_BACK` events.  
  * `TvKeyboardService.onKeyDown()` and `onKeyUp()` intercept `DPAD_UP`/`DOWN`/`LEFT`/`RIGHT`, `DPAD_CENTER`/`ENTER`, and `KEYCODE_BACK` whenever the IME is visible:  
    * Track IME-consumed `onKeyDown()` keycodes in `swallowedDownKeyCodes` and consume/remove matching `onKeyUp()` events **before** the `!isInputViewShown` early return (clearing on `onDestroy()` and stale `!isInputViewShown` `onKeyDown()`) so D-pad OK on Hide ⌄, Settings, or the keyboard picker never leaks a stray `KEY_UP` into the host app (locked in Phase 04 `v0.1.1-mic`).  
    * Executes full horizontal (Col 1 ↔ Col 12\) and vertical (Row 5 ↔ Top Action Bar) focus wrapping.  
    * Swallows `KEYCODE_BACK` cleanly on both down and up events so accidental presses never dismiss the keyboard or trigger host-app navigation (coexisting with `tvQuickActions`' Accessibility-layer Mouse Emulation toggle).  
    * Drives \~300 ms single-alt long-press commit (only on keys with visible corner hints), Space long-press Android IME picker, and auto-repeat on ⌫, arrows, and ⌫ Word (no auto-repeat on Space; ⌫ remains strictly auto-repeat while Del stays dedicated on the `!@#` Alt/Edit layer).  
* **Unified Mouse/Touch Parity:** All pointer/touch `MotionEvent` interactions (hardware mouse, touch, `tvQuickActions` ADB Mouse Emulation) route through the same `VirtualFocusController` press/long-press/release state machine so hover/click/hold behavior matches D-pad input identically.

## **2.3 Viewport-Proportional & Cell-Relative Scaling**

* **`ViewportScaler`:** Queries usable window bounds via `WindowManager.getMaximumWindowMetrics()` minus system bars/cutout (API 30+; `DisplayMetrics` fallback on API 29), refreshed in `onConfigurationChanged()` / `onInitializeInterface()`, and sizes the floating card as clamped percentages of usable screen bounds—eliminating hardcoded 320 dpi `dp` assumptions across stock and custom Streamer DPIs.  
* **Cell-Relative Typography:** Keycap primary labels (\~0.38 × cellHeight) and corner alt-hints (\~0.22 × cellHeight) are sized directly in raw pixels (`TypedValue.COMPLEX_UNIT_PX`), completely isolating key legibility from Android system font-scale (`sp`) settings.  
* **Stretch Slot:** Supports a single scalar `DeckScalePreset` multiplier (Compact / Standard / Large) subject to the Phase 07 Dual-DPI Verification Gate.

# **3\. Package & File Architecture**

Root package: `io.github.zymb26.draftdeck` *(items marked `[v0.0.1]` / `[v0.1.1-mic]` are already implemented and hardware-verified in the repo)*

```
app/src/main/java/io/github/zymb26/draftdeck/
├── DraftDeckApplication.kt             # [v0.1.1-mic] Process-scoped singletons (DataStore w/ SupervisorJob, OkHttpClient, GroqSttProvider)
├── ime/
│   ├── TvKeyboardService.kt            # [v0.1.1-mic] InputMethodService lifecycle, TV overrides, window-coord insets, swallowedDownKeyCodes, Chrome guard
│   ├── VirtualFocusController.kt       # Virtual focus ring, D-pad/Back interception, unified Mouse/Touch dispatch, long-press & auto-repeat
│   ├── InputBridge.kt                  # Zero-composition commitText(), delete, sticky ⇧/Ctrl, IME actions, Direct vs Draft routing
│   ├── DraftBufferController.kt        # Local 2–3 line Draft Box buffer, selection/local undo stack, Clear (✕), hide persistence, Insert→Submit
│   ├── ContextSplicer.kt               # Surrogate-safe 120/60 slicing + boundary spacing (explicit \u201C/\u201D escapes), casing & duplicate-punct guards
│   └── UndoTracker.kt                  # Two-step Undo-to-Raw, Direct-Mode onUpdateSelection absorption, TYPE_NULL terminal guard
├── ui/
│   ├── FloatingDeckController.kt       # Viewport-height root (onMeasure/minimumHeight), 8-zone dock, glass alpha, getLocationInWindow() insets
│   ├── ViewportScaler.kt             # WindowMetrics viewport-% geometry & cell-relative PX typography
│   ├── KeyGridView.kt                  # 12×5 Main + !@# Alt/Edit grids with corner alt-hints & virtual focus ring rendering
│   ├── TopActionBarView.kt             # 6-button bar morphing into LiveStatusStripView
│   ├── LiveStatusStripView.kt          # Mic meter, timer, amber cap-10s pulse, Stop/Cancel, persistent ErrorRetry [Retry][Dismiss]
│   ├── DraftBoxView.kt                 # Collapsible 2–3 line dark-glass Draft Box view + Clear (✕) chip bound to DraftBufferController
│   └── FnOverlayView.kt                # Clickable 8-zone dock pad, Glass Opacity toggle, Settings trigger
├── voice/
│   ├── VoiceState.kt                   # [v0.1.1-mic] Sealed pipeline states (Idle, Recording, Transcribing, Polishing, Committed, ErrorRetry) + VoiceDiagnostics
│   ├── VoicePipelineController.kt      # [v0.1.1-mic] Orchestrator, AtomicLong session generation token, Coroutine + OkHttp Call.cancel() wiring
│   ├── AudioCaptureEngine.kt           # [v0.1.1-mic] AudioRecord(VOICE_RECOGNITION), 16 kHz mono 16-bit PCM RAM capture, safety cap timer (+ Phase 05 tail drain)
│   └── WavEncoder.kt                   # [v0.1.1-mic] In-memory RIFF/WAV framing + 350ms tap & click-resistant 0.002 RMS (>=5 interior windows) guards
├── ai/
│   ├── ProviderContracts.kt            # [v0.1.1-mic] SttProvider, TextCleanupProvider, DraftDeckJson, ProviderError (incl. MissingApiKey & RateLimited)
│   ├── ProviderRegistry.kt             # Resolves Single-Key Groq default vs modular STT/LLM overrides
│   ├── GroqSttProvider.kt              # [v0.1.1-mic] whisper-large-v3-turbo multipart upload + plain-term prompt biasing
│   ├── DeepgramSttProvider.kt          # Nova-3 raw audio + gated keyterm= & redact_usage=true
│   ├── OpenAiCompatibleProviders.kt    # Custom URL STT + Chat Completions cleanup (backs Groq gpt-oss-20b w/ supportsReasoningParams)
│   └── CleanupPrompts.kt               # Verbatim prompt-cached system prompt & <before>/<speech>/<after> user template
├── data/
│   ├── SpikeKeyStore.kt                # [v0.1.1-mic TEMPORARY] Preferences DataStore Groq key; replaced & deleted by SecretVaultStore in Phase 06
│   ├── SecretVault.kt                  # @Serializable BYOK key container (groqApiKey, sttApiKeyOverride, llmApiKeyOverride)
│   ├── SecretVaultStore.kt             # Lazy Dispatchers.IO Tink keyset recovery + DataStore<SecretVault> via context.dataStoreFile("secret_vault.pb")
│   └── PrefsRepository.kt              # Non-secret DataStore<Preferences> (providers, mode, cap, vocab, dock, opacity, draft text)
└── settings/
    ├── PermissionTrampolineActivity.kt # [v0.0.1] Transparent Leanback-safe RECORD_AUDIO requester + System App Permissions fallback
    └── SettingsActivity.kt             # [v0.1.1-mic] Leanback launcher entry: SOFT_INPUT_STATE_ALWAYS_HIDDEN, IME/mic checks, BYOK config, vocab & mode prefs
```

* **Package-Level Implementation Contracts:**  
  1. **`ai` Serialization & R8 Safety:** All `@Serializable` STT/LLM DTOs live in `io.github.zymb26.draftdeck.ai` and serialize/deserialize through a single shared `Json { ignoreUnknownKeys = true }` instance (`DraftDeckJson`) using explicit `.serializer()` calls.  
  2. **`ProviderContracts.kt` Parity:** Retain `MissingApiKey` and `RateLimited(val retryAfterSeconds: Int?)` alongside `Unauthorized`, `Timeout`, `NetworkOffline`, `HttpError`, and `ParseError` in `sealed interface ProviderError` (matching `02 - Voice & AI Pipeline Spec` §2.1).  
  3. **`ContextSplicer.kt` Smart-Quote Escapes:** Use explicit `\u201C` (left curly double quote) and `\u201D` (right curly double quote) Unicode escapes in boundary-spacing rules so smart quotes never collapse into duplicate ASCII `"` checks.

# **4\. Voice State Machine, Session Isolation & Android 14+ Permissions**

## **4.1 State Machine, Timeouts & Session-Bound Cancellation**

```
Idle ──▶ Recording ──▶ Transcribing ──▶ Polishing ──▶ Committed ──▶ Idle (UndoTracker armed)
             │               │              │
             │ (<350ms /     │ (STT error)  │ (>6s / error: fallback raw commit)
             │  Silence<5w / ▼              ▼
             │  Cancel)   ErrorRetry     Committed (RAW_ACTIVE)
             ▼            (WAV in RAM)
            Idle ◀── [Dismiss / manual key / Hide ⌄ / onFinishInputView / onWindowHidden / field switch]
```

* **Direct IME Mic Capture (Verified in Phase 04):** `AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION)` succeeds directly from `InputMethodService` on Android TV 14 (`remote-submix` / `REMOTE_SUBMIX #25`) with zero `FOREGROUND_SERVICE_MICROPHONE` required. In Phase 05, `AudioCaptureEngine` adds a \~250–300 ms post-Stop Bluetooth tail drain on normal Stop taps while evaluating `< 350 ms` accidental taps against pre-drain elapsed time (skipping drain on Cancel, Hide, safety-cap expiry, or pre-drain `< 350 ms`).  
* **Pre-Recording Permission Gate:** `VoicePipelineController.startRecording()` verifies `ContextCompat.checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED` **before** transitioning out of `Idle` (and before allocating `AudioRecord`). If missing, it stays in `Idle` and launches `PermissionTrampolineActivity`.  
* **Three-Layer Cancellation & Leak Prevention:**  
  1. `AtomicLong` `sessionGen` increments on every start, cancel, explicit Hide ⌄, manual key press, `onFinishInput()`, `onFinishInputView()`, `onWindowHidden()`, or real field switch. Wiring `onFinishInputView()` and `onWindowHidden()` directly into `abortSession(dropRetainedWav = true)` ensures host-app hides (`hideSoftInputFromWindow`) or remote Home/App presses never leave `AudioRecord` capturing in the background or WAV clips lingering in RAM.  
  2. Every HTTP request runs inside `suspendCancellableCoroutine` with `cont.invokeOnCancellation { call.cancel() }`. Calling `abortSession(dropRetainedWav)` cancels the coroutine `Job`, aborts the active OkHttp socket immediately, releases `AudioRecord` (single-owner release in the `Dispatchers.IO` read coroutine's `finally` block), and nulls out the volatile RAM `ByteArray` WAV reference.  
  3. Immediately before `InputBridge.commitDictation()` on `Dispatchers.Main`, the controller verifies `capturedGen == sessionGen.get()` and re-checks password-field status—preventing late cross-app or password-box commits.  
* **6-Second LLM Timeout Isolation:** Enforce the 6-second LLM hard cap via per-call OkHttp `callTimeout(6, TimeUnit.SECONDS)` or `withTimeoutOrNull(6_000)`—never by letting a raw `TimeoutCancellationException` collide with user/session `CancellationException`—so an LLM timeout cleanly triggers raw-transcript fallback commit while user/hide cancellation still aborts silently.

## **4.2 Chrome `onStartInput` Guard & Password Hard-Reject**

Chrome and WebView routinely fire `onStartInput(attribute, restarting = true)` mid-input during DOM re-renders without actually changing fields, while HTML-to-HTML input switches can reuse the same `fieldId` (`0`).

* `TvKeyboardService` tracks a widened active field signature: `(packageName, fieldId, isPasswordField, inputType, imeOptions, fieldName, hintText)`.  
* **Password Check (Unconditional):** On every `onStartInput`, evaluate `EditorInfo.inputType` against `TYPE_TEXT_VARIATION_PASSWORD`, `VISIBLE_PASSWORD`, `WEB_PASSWORD`, and `NUMBER_PASSWORD`. If true, immediately abort any active/retained voice session, wipe volatile WAV RAM, and block voice capture (`"Voice disabled in password fields"`).  
* **Real Field-Switch Abort:** Trigger `VoicePipelineController.abortSession(dropRetainedWav = true)` and `UndoTracker.invalidate()` whenever `!restarting` OR any field of the widened `FieldSignature` changes. Spurious `restarting = true` callbacks on the exact same non-password field do not kill an in-flight dictation or retained retry clip.

## **4.3 Leanback Permission Trampoline & TV Manifest**

* **API 36 Predictive-Back Opt-Out:** Set `android:enableOnBackInvokedCallback="false"` on `<application>` in `AndroidManifest.xml` (paired with `setBackDisposition(BACK_DISPOSITION_WILL_NOT_DISMISS)` in `TvKeyboardService`) so API 36 devices preserve `KEYCODE_BACK` swallowing.  
* **Manifest Configuration (`PermissionTrampolineActivity`):** `android:taskAffinity=""`, `android:launchMode="singleTask"`, `android:excludeFromRecents="true"`, transparent theme, launched with `FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_NO_ANIMATION`.  
* **Flow:** Invokes `ActivityResultContracts.RequestPermission()`. On grant, calls `finish()` immediately to return focus to the host app/IME. On denial or Android TV OS suppression, renders a D-pad-focusable card with **\[ Try Again \]**, **\[ Open System App Permissions \]** (`Settings.ACTION_APPLICATION_DETAILS_SETTINGS`), and **\[ Cancel \]**.  
* **TV Hardware Features:** `android.software.leanback`, `android.hardware.touchscreen`, and `android.hardware.microphone` all declared with `android:required="false"`, plus a 320×180 dp `tv_banner` vector drawable and `LEANBACK_LAUNCHER` intent filter on `SettingsActivity`.

# **5\. Encrypted Local Persistence & Backup Hardening**

| Store | Storage Engine | Contents | Backup Policy |
| :---- | :---- | :---- | :---- |
| **`secret_vault.pb`** | Typed `DataStore<SecretVault>` resolved via `context.dataStoreFile("secret_vault.pb")` and wrapped in `AeadSerializer` (`datastore-tink:1.3.0` \+ Tink `AndroidKeysetManager`, `AES256_GCM` in Android Keystore, `associatedData = "secret_vault.pb"`) | `groqApiKey`, `sttApiKeyOverride`, `llmApiKeyOverride` | Strictly excluded (API 29–30 & API 31+) |
| **`app_prefs.preferences_pb`** | `DataStore<Preferences>` | STT/LLM provider IDs, custom base URLs, model IDs, Deepgram vocab toggle, dictation mode, safety cap seconds (default 60), plain-term vocab list, 8-zone dock, glass opacity, deck preset, unsent Draft Box text *(temporary Phase 04 `spike_groq_api_key` deleted in Phase 06\)* | Local device only (`allowBackup="false"`) |

* **Keystore Startup & Corruption Recovery:**  
  * `androidx.datastore:datastore-tink:1.3.0`'s `AeadSerializer` already wraps decryption/serialization failures into `CorruptionException`, which `ReplaceFileCorruptionHandler { SecretVault() }` resets cleanly on ciphertext corruption.  
  * Because `AndroidKeysetManager.Builder().build()` can itself throw during startup if the Android Keystore master key is invalidated (e.g., after an OS update or lock-screen reset), instantiate the Tink keyset **lazily on `Dispatchers.IO`** inside `SecretVaultStore`. On any Keystore/keyset build failure, catch the exception, delete the Android Keystore master-key alias \+ `draftdeck_tink_keyset_prefs.xml` \+ `context.dataStoreFile("secret_vault.pb")`, rebuild a fresh keyset, and flag Settings to prompt key re-entry—preventing IME startup crash loops.  
  * Always resolve the vault path via `context.dataStoreFile("secret_vault.pb")` so the on-disk location (`files/datastore/secret_vault.pb`) matches the backup exclusion rules verbatim.  
* **Dual-API Backup Exclusions (Verified in `v0.0.1-skeleton`):** `android:allowBackup="false"` in `AndroidManifest.xml`, plus explicit exclusions for both `datastore/secret_vault.pb` and `draftdeck_tink_keyset_prefs.xml` in `res/xml/data_extraction_rules.xml` (`<cloud-backup>` and `<device-transfer>`) and `res/xml/full_backup_content.xml`.  
* **Application-Scoped Singletons:** Both DataStores and `OkHttpClient` are instantiated once in `DraftDeckApplication` using `SupervisorJob() + Dispatchers.IO`.

# **6\. Verified Build Matrix, R8 Minification & CI/CD Pipeline**

## **6.1 Verified `gradle/libs.versions.toml` Build Matrix**

| Component | Verified Version | Notes |
| :---- | :---- | :---- |
| **Android Gradle Plugin (AGP)** | `9.0.1` | Built-in Kotlin enabled by default; **do not** apply `org.jetbrains.kotlin.android` |
| **Gradle** | `9.1.0` | Provisioned on CI via `gradle/actions/setup-gradle@v6` (`gradle-version: '9.1.0'`); no local SDK/Gradle in Termux and no `gradle-wrapper.jar` in git |
| **JDK / Bytecode** | Temurin JDK 21 (`JavaVersion.VERSION_17` / `JvmTarget.JVM_17`) | Runs Gradle 9.1 / AGP 9.0 cleanly with JVM 17 bytecode |
| **SDK Targets** | `compileSdk = 36`, `targetSdk = 36`, `minSdk = 29` | Android 10–16 coverage; API 31+ `getSurroundingText()` with API 29–30 fallback |
| **Kotlin & Serialization Plugin** | `2.3.20` (`org.jetbrains.kotlin.plugin.serialization`) | Aligns AGP 9.0 built-in Kotlin compiler |
| **`kotlinx-serialization-json`** | `1.11.0` | Built against Kotlin 2.3.20 |
| **`kotlinx-coroutines-android`** | `1.11.0` | Session-bound structured concurrency |
| **`com.squareup.okhttp3:okhttp`** | **`5.4.0`** | **Verified fix:** `5.5.1` failed `:app:checkReleaseAarMetadata` (requires `compileSdk = 37`); `5.4.0` compiles cleanly against `compileSdk = 36` \+ AGP `9.0.1` |
| **Jetpack DataStore \+ Tink** | `datastore` / `datastore-core` / `datastore-preferences` / `datastore-tink` `1.3.0` \+ `tink-android` `1.24.0` | Zero deprecated `EncryptedSharedPreferences` (`security-crypto`) |
| **AndroidX Core / Activity / Test** | `core-ktx = 1.16.0`, `activity-ktx = 1.10.1`, `junit = 4.13.2` | Lightweight `ComponentActivity` \+ `ActivityResultContracts` (no AppCompat/Compose bloat) |

## **6.2 Release Minification (`app/proguard-rules.pro`)**

Release builds enable `isMinifyEnabled = true` and `isShrinkResources = true` (`proguard-android-optimize.txt` \+ `app/proguard-rules.pro`), preserving `kotlinx.serialization` models/`$$serializer` classes (`data.**`, `ai.**`), `com.google.crypto.tink.**`, and suppressing optional non-Android OkHttp/Okio runtime warnings (Conscrypt, BouncyCastle, OpenJSSE, `animal_sniffer`). Verified live in Phase 04 (`v0.1.0-mic` \+ `v0.1.1-mic`).

## **6.3 Verified Termux → GitHub Actions → Obtainium Pipeline**

* **CI Actions (Node 24-Native):** Uses `actions/checkout@v6`, `actions/setup-java@v5`, `gradle/actions/setup-gradle@v6` (`gradle-version: '9.1.0'`), and `softprops/action-gh-release@v2`.  
* **`.github/workflows/ci.yml`** (push/PR to `main` \+ `workflow_dispatch`): Runs `gradle assembleDebug testDebugUnitTest assembleRelease --stacktrace` (unsigned R8 gate landed in Phase 04 `v0.1.0-mic`).  
* **`.github/workflows/release.yml`** (tag push `v*` \+ `workflow_dispatch`): Runs `gradle testDebugUnitTest --stacktrace`, decodes `KEYSTORE_BASE64` strictly inside `${{ runner.temp }}/release.jks`, deletes it with `if: always()`, builds signed `draftdeck-${TAG}.apk` (`versionName = TAG#v`, monotonic `versionCode = GITHUB_RUN_NUMBER`), and publishes a GitHub Release only when `github.event_name != 'workflow_dispatch'` (auto-marking tags containing `-` as prereleases; landed in Phase 04 `v0.1.0-mic`).  
* **Obtainium (Streamer 4K, Shizuku-backed):** Tracks `zymb26/draftdeck` with **Include prereleases \= ON** (Phases 03–07) and APK regex `^draftdeck-.*\.apk$`.  
* **Mandatory Termux & Drive Bridge Rules:**  
  * Multi-file patches deliver via the `rclone` Google Drive Bridge (`dd-pull`, `dd-snap`, `dd-ok`, `dd-reset`, `.git/AUDIT_PENDING` pre-commit guard) per Master Workflow §4 Rule 6\.  
  * Never put `set -e`, `set -euo pipefail`, or bare `exit` in interactive Termux copy-paste blocks (isolate strict mode inside a script/subshell if ever needed).  
  * Always use plain `cd ~/draftdeck` (never `cd "$HOME/draftdeck"`).  
  * Avoid interactive pagers in pasted blocks (`git --no-pager` or `core.pager cat`).  
  * Never force-retag a published GitHub Release—bump monotonically for all future builds (next tag: `v0.2.0`).

# **7\. Phase 03 Verification Results (COMPLETE)**

* **CI & Obtainium Proof:** Both CI and Release Signed APK passed cleanly on GitHub Actions; `draftdeck-v0.0.1-skeleton.apk` installed and updated cleanly via Obtainium on Google TV Streamer 4K (`armeabi-v7a`).  
* **Full 10-Point Hardware Smoke Test Passed:**  
  1. `SettingsActivity` launched cleanly with TV banner, Version `0.0.1-skeleton`, `armeabi-v7a` ABI, D-pad focus ring, IME enable check, and Keyboard Picker trigger.  
  2. Floating dark-glass card rendered over host apps without fullscreen extract mode or viewport jump.  
  3. Virtual D-pad focus \+ horizontal wrap worked inside `FLAG_NOT_FOCUSABLE` IME window.  
  4. `KEYCODE_BACK` swallow and `tvQuickActions` coexistence passed.  
  5. Mouse/touch parity verified across `tvQuickActions` Mouse (both without hardware mouse emulation and across all 4 hardware mouse emulation modes).  
  6. Zero-composition `commitText()` commits verified in **Chrome** (including `gemini.google.com`'s notoriously tricky input box), **Firefox**, and **Termux**.  
  7. Password-field hard-reject blocked voice capture cleanly.  
  8. `PermissionTrampolineActivity` mic permission flow and explicit Hide ⌄ dismiss passed.

# **8\. Open Questions & Downstream Handoffs (Phase 04+)**

* **Phase 04 — Remote Mic Hardware Spike (`v0.1.0-mic` at `73e81c3` \+ `v0.1.1-mic` at `1da0808`) — COMPLETE:**  
  * Landed all Phase 03 CI/manifest/lifecycle carry-overs (`ci.yml` unsigned R8, `release.yml` pre-release tests \+ `workflow_dispatch` publish guard, `enableOnBackInvokedCallback="false"`, `BACK_DISPOSITION_WILL_NOT_DISMISS`, `onFinishInputView()`/`onWindowHidden()` aborts).  
  * Confirmed direct `AudioRecord(VOICE_RECOGNITION)` from `InputMethodService` on `remote-submix` (\#25) with zero FGS required, locked click-resistant 0.002 RMS silence guard (\>= 5 active interior windows, 100 ms edge exclusion), locked `swallowedDownKeyCodes` key-up guard \+ `SettingsActivity` `SOFT_INPUT_STATE_ALWAYS_HIDDEN`, confirmed physical Mic key is OS/BLE-owned (`tvQuickActions` voice hooks deferred to v2), and verified live R8 Groq STT end-to-end (`04 - Remote Mic Spike Results`).  
* **Phase 05 — Core IME, Viewport Insets & True Pass-Through Check (`v0.2.0`):**  
  * **Build/Verify:** Enforce usable viewport height via `onMeasure()`/`minimumHeight` (`WindowManager.getMaximumWindowMetrics()` minus system bars/cutout, refreshed in `onConfigurationChanged()`/`onInitializeInterface()`), move initial UI sync \+ G/H focus reset into `onStartInputView()` (skipping reset when `restarting == true`), strip temporary `ACTION_VOICE_TOGGLE` / `KEYCODE_F9` spike hooks (and stale `SettingsActivity.kt` contingency note text) \+ replace `Switch KB` with Space long-press, add \~250–300 ms post-Stop Bluetooth tail drain in `AudioCaptureEngine` (preserving pre-drain `< 350 ms` accidental-tap evaluation and skipping drain on Cancel/Hide/cap expiry), and complete the single-click link/second-input pass-through sanity check on the real 12×5 `FloatingDeckController` card.  
  * **Preserve from Phase 04:** Keep `card.getLocationInWindow()` window-coord insets, widened Chrome `FieldSignature`, and `swallowedDownKeyCodes` paired `KEY_UP` swallowing across all D-pad hide/switch actions.  
* **Phase 06 — AI Cleanup, Encrypted Vault & Context Splicer (`v0.3.0`):**  
  * Enforce the pre-recording missing-API-key gate, migrate `SpikeKeyStore` to lazy `Dispatchers.IO` `AndroidKeysetManager.Builder().build()` `SecretVaultStore` recovery (deleting Keystore alias \+ `draftdeck_tink_keyset_prefs.xml` \+ `secret_vault.pb` on failure, resolved via `context.dataStoreFile("secret_vault.pb")`), and delete legacy `spike_groq_api_key` from `app_prefs`.  
  * Add punctuation-only transcript guard (reject zero-alphanumeric outputs like Whisper's lone `"."`), implement `DeepgramSttProvider` \+ Personal Vocabulary biasing, enforce the 6s LLM timeout via per-call OkHttp `callTimeout` or `withTimeoutOrNull(6_000)`, and use explicit `\u201C` / `\u201D` escapes in `ContextSplicer.kt`.  
* **Phase 07 — Release Verification Gate (`v1.0`):**  
  * Execute Dual-DPI Verification Gate (custom DPI \+ stock Streamer 4K DPI), make the final keep-or-cut call on `DeckScalePreset` (Compact / Standard / Large), and run R8 release smoke tests across Chrome, Gmail, Termux (`TYPE_NULL`), and password fields.

