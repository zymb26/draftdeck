# **01 \- Feature & UX Spec (Custom Android TV Keyboard)**

# **1\. Product Vision & Target Context**

* **Goal:** Build a public-release, TV-first Android IME optimized for D-pad ergonomics, **Talk → Edit → Talk** dictation, and power-user workflows (Chrome, Gmail, native Android TV apps, Termux).  
* **Core Input Rule:** Zero-composition `commitText()` direct text insertion (avoiding `setComposingText()`) to eliminate TV Gboard word-doubling and Chrome/WebView glitches.  
* **Primary Test Setup:** Google TV Streamer 4K paired with an **Onn 4K remote** (primary daily-driver remote; secondary Google TV Streamer Remote also verified in Phase 04), running custom non-standard DPI settings and **tvQuickActions Pro** (ADB Mouse Emulation, screenshots, button remaps, and button-mapped ADB triggers; general ADB commands stay in Termux).

# **2\. Visual Design, Footprint & DPI Scaling**

* **Floating Dark-Glass Card:** Translucent dark tint (\~75–85% alpha) with a crisp 1dp border and a high-contrast D-pad focus border—**no live GPU backdrop blur/frosting** (avoids Android TV compositor lag and unsupported blur artifacts) while keeping text partially visible behind the deck and labels/hints sharp over bright pages.  
* **8-Zone Perimeter Docking:** The floating deck snaps to **Top-Left, Top, Top-Right, Center-Left, Center-Right, Bottom-Left, Bottom, Bottom-Right** via the Fn overlay. Active dock position persists across sessions.  
* **DPI-Safe Responsive Sizing (Public Release Requirement):**  
  * **Viewport-Proportional Footprint:** Size the floating deck as a bounded percentage of usable screen width/height—never hardcoded to stock Android TV 320dpi scaling.  
  * **Cell-Relative Typography:** Scale primary key labels and corner alt-hints relative to rendered cell height and clamp/isolate from Android's system font-size setting so corner hints never collide with primary labels.  
  * **Dual-DPI Verification Gate (Phase 07):** Verify legibility, dock alignment, and focus rings at both custom DPI and stock Google TV Streamer 4K DPI before v1.0 release.

# **3\. Keyboard Layouts**

## **3.1 Main Layer (12×5 Grid)**

Permanent 1–0 number row with visible corner alt-hints, clean A–Z letters (no diacritics, no hidden alt-popups), inverted-T 4-way arrows, Tab, sticky one-shot Ctrl and ⇧, and dedicated ↵ (Newline) vs. morphing Submit / Insert.

| 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 | 9 | 10 | 11 | 12 |
| :---- | :---- | :---- | :---- | :---- | :---- | :---- | :---- | :---- | :---- | :---- | :---- |
| 1 \! | 2 @ | 3 \# | 4 \$ | 5 % | 6 ^ | 7 & | 8 \* | 9 ( | 0 ) | \- \_ | ⌫ |
| Q | W | E | R | T | Y | U | I | O | P | / \\ | ↵ |
| A | S | D | F | G | H | J | K | L | ' " | : ; | Submit / Insert |
| ⇧ | Z | X | C | V | B | N | M | , \! | . ? | ↑ | Tab |
| Fn | \!@\# | Ctrl | Space | Space | Space | Space | Space | Space | ← | ↓ | → |

* **Space** spans Columns 4–9 as a single wide key.  
* **Sticky One-Shot Modifiers (⇧, Ctrl):** Single tap arms the modifier for the next keypress (visually highlighted) then auto-releases (e.g., Ctrl → C for Termux Ctrl+C, ⇧ → Tab for reverse form navigation). Double-tap locks ⇧ (**CAPS LOCK**); Ctrl remains one-shot only in v1.0 to avoid accidental stuck modifiers.  
* **Separate ↵ vs. Submit:** ↵ inserts a carriage return/newline; Submit triggers the target field's IME action (Go/Send/Search/Done). While the Draft Box is open, Submit morphs into **Insert** (see Section 4.4).  
* **No Hidden Letter Alternates:** A–Z keys carry no diacritics or unlabelled secondary characters. Only keys with a visible corner hint trigger long-press alternates.

## **3.2 Alt / Edit Layer (\!@\#)**

Drops currency and redundant symbols already hinted on the main layer. Keeps ⌫, ↵, Submit/Insert, Tab, and the inverted-T arrows pinned in the exact same right-side columns for muscle memory.

* **Selection & Clipboard:** Select (toggles selection mode so arrows highlight text), Unselect (clears highlight without deleting), Select All, Cut, Copy, Paste. *(Guaranteed reliable inside the local Draft Box buffer; best-effort in Direct Mode on external apps like Chrome/WebView in v1.0.)*  
* **Fast Cursor & Forward Delete:** Word ←, Word →, Home, End, Del.  
* **Non-Redundant Symbols & Power Helpers:** `[ ] { } < > + = ~ |` and backtick (`` ` ``), plus quick-insert keys `https://`, `.com`, and `Esc`.

## **3.3 Clickable Fn Utility Overlay**

Tapping Fn opens a clickable inline utility panel (no hijacked D-pad nudging; fully usable via D-pad, mouse, and touch, with room for future features):

* **8-Zone Dock Pad:** Click any perimeter zone to snap the floating deck and return to QWERTY.  
* **Glass Opacity Toggle:** Cycles translucency level.  
* **Settings (⚙):** Opens the keyboard configuration screen.  
* *(Stretch goal slot)* **Deck Size Presets** (Compact / Standard / Large).

# **4\. Top Action Bar, Talk → Edit → Talk & Hybrid Draft Box**

## **4.1 Top Action Bar (6 Buttons — Above Row 1\)**

`[ Mic ] [ Mode: Clean / Raw / Tighten ] [ Draft ] [ ⌫ Word ] [ Undo ] [ Hide ⌄ ]`

* **Mic:** Starts/stops voice dictation.  
* **Mode:** 1-tap cycle between Clean, Raw, and Tighten without opening Settings.  
* **Draft:** Manual on/off toggle for the built-in Draft Box (no auto-detection heuristics).  
* **⌫ Word:** Deletes the preceding word in one click (supports hold-to-repeat).  
* **Undo (Two-Step Undo-to-Raw):** Immediately after an AI-polished dictation (Clean/Tighten), the 1st tap swaps the polished output back to the **raw transcript**; the 2nd tap deletes the dictated chunk completely. For manual edits, performs standard undo.  
* **Hide ⌄:** Explicitly dismisses the keyboard.

## **4.2 Zero-Overhead Live Dictation Feedback**

* During normal typing, no dictation status views or animations run.  
* When active (Listening → Transcribing → Polishing → Inserted), the Top Action Bar temporarily morphs into a **Live Status Strip** displaying a live mic level meter, elapsed timer, **Stop**, and **Cancel**, paired with a subtle glass border glow indicating state.  
* On recoverable STT error (`ErrorRetry`), the Live Status Strip shows the error cue with persistent **\[ Retry \]** and **\[ Dismiss \]** (plus **\[ Settings \]** on 401/403 or missing API key). Keep this strip clean—do **not** pin Hide ⌄ onto the Error strip (tapping `[ Dismiss ]` or typing any key immediately returns the full Top Action Bar without risking accidental loss of the retry clip).

## **4.3 Dictation Trigger & Stop Behavior**

* **On-Screen Mic (Locked v1.0 Trigger):** Tap-to-toggle with **manual stop** (stays open until Stop is pressed, with a generous safety timeout cap—no premature silence auto-stop during mid-thought pauses).  
* **Physical Remote Mic Button (Phase 04 Hardware Outcome):** Verified via logcat on Google TV Streamer 4K that pressing the physical remote Mic button is intercepted at the OS/BLE layer (`AtvRemote.BleRemoteDevice` → `com.google.android.katniss`) before `InputMethodService` receives any `KeyEvent`. On-screen Tap-to-Talk Mic serves the v1.0 workflow cleanly with zero third-party dependency; external `tvQuickActions` voice-toggle hooks (`ACTION_VOICE_TOGGLE` / `KEYCODE_F9`) are deferred to the **v2 Backlog**.

## **4.4 Hybrid Draft Box Mechanics**

* **Manual Toggle:** Pressing Draft slides open a compact 2–3 line dark-glass editing box attached directly above the Top Action Bar.  
* **Explicit Clear (✕) Chip:** Place a small Clear (✕) control on the Draft Box bar so unsent text can be wiped in one click without switching to `!@#` → Select All → ⌫.  
* **Local Buffer Reliability:** Dictation, cursor movement, Select/Unselect, ⌫ Word, ↵ (newline), and Undo-to-Raw operate on the keyboard's own text buffer—bypassing flaky Chrome/WebView `InputConnection` quirks.  
* **Morphing Insert → Submit Flow:** While the Draft Box is open, the grid's Submit key morphs into **Insert**. Tapping Insert dumps the full draft into the underlying target field via `commitText()`, **clears and collapses** the Draft Box, and immediately morphs back into **Submit** (leaving D-pad focus ready to submit the form if desired).  
* **Persistence on Hide:** Dismissing the keyboard (Hide ⌄ or leaving focus) preserves any unsent text inside the Draft Box until the user explicitly inserts or clicks Clear (✕).

# **5\. D-Pad Ergonomics, Long-Press & Input Parity**

* **Universal Input Parity:** Every key, Top Action Bar button, and Fn panel control responds identically to D-pad \+ OK, hardware/ADB-emulated mouse clicks, and touch/virtual-mouse events.  
* **Tight Floating Hit-Box (Locked in Phase 03):** Expose only the floating card's bounds as the touchable IME region via True Pass-Through `onComputeInsets()` (`TOUCHABLE_INSETS_REGION` in IME window coordinates). Clicks outside the card pass straight through to the host app (dismissing naturally when focus leaves the text field), with Hide ⌄ providing guaranteed 1-click dismissal.  
* **Full Focus Wrapping:** Horizontal wrap (Col 1 ↔ Col 12\) and vertical wrap (Row 5 ↔ Top Action Bar) eliminate extra clicks from the permanent number row.  
* **Strict Focus Trap, Back Ignored & Key-Up Swallow:** Focus stays locked inside the keyboard until Hide ⌄ or outside click/focus loss. Physical Back key events reaching the keyboard are swallowed/ignored so accidental presses or double-taps never close the keyboard or trigger "navigate back" in underlying apps. Any key consumed on `onKeyDown()` (such as D-pad OK on Hide ⌄) must also have its paired `onKeyUp()` swallowed even if `isInputViewShown` has already flipped false (locked in Phase 04 `v0.1.1-mic`).  
* **Opening Focus:** Always lands on the center of the grid (G / H).  
* **Long-Press (Instant Single-Alt Commit):** Holding any key with a visible corner hint for \~300ms directly inserts its primary alternate character (no popup strip navigation).  
* **Auto-Repeat:** Holding ⌫, ← ↑ ↓ →, or ⌫ Word repeats cleanly. *(No auto-repeat on Space; ⌫ remains strictly auto-repeat while Del stays dedicated on the `!@#` Alt/Edit layer.)*  
* **Keyboard Switcher:** Long-pressing Space opens Android's system Input Method Picker (exclusively assigned to Space long-press).

# **6\. TVQuickActions & System Coexistence**

* **Public-Release Independence:** Core features have zero dependency on `tvQuickActions`.  
* **Standard IME Layering & Mouse Emulation:** Keyboard stays on the standard IME layer so overlays and ADB Mouse Emulation (which dispatches real pointer clicks across all layers) work seamlessly.  
* **Verified Back-Button Behavior:** On the test setup (primary Onn 4K remote: button 786-573 enables Mouse Emulation, Back disables it; tvQuickActions' default `Button: BACK` single-press stays enabled), tvQuickActions intercepts Back at the Accessibility layer first to turn Mouse Emulation off. Once off, the IME swallows Back safely.  
* **Contingency Voice Hook (Deferred to v2):** Phase 04 hardware testing confirmed the physical Mic key is intercepted at the OS/BLE layer (`com.google.android.katniss`) and that on-screen Tap-to-Talk Mic fits the v1.0 workflow without external dependencies. Optional zero-focus-stealing `tvQuickActions` voice-toggle triggers (`ACTION_VOICE_TOGGLE` / `KEYCODE_F9`) are deferred to the **v2 Backlog**.

# **7\. v1.0 MVP vs. v2 Backlog**

## **v1.0 MVP (Locked)**

* Floating 12×5 translucent dark-glass deck (no GPU blur; permanent 1–0 with corner hints, clean A–Z, dedicated ↵ \+ morphing Submit/Insert, inverted-T arrows, Tab, sticky one-shot Ctrl, sticky/lockable ⇧).  
* `!@#` Alt/Edit layer (Select, Unselect, Select All, Cut, Copy, Paste, Del, Word ←/→, Home/End, non-redundant symbols, `https://`, `.com`, `Esc`; full reliability in Draft Box, best-effort selection in Direct Mode).  
* Clickable Fn overlay (8-zone dock pad with saved state, Glass Opacity, Settings ⚙).  
* 6-button Top Action Bar, zero-overhead Live Status Strip (including clean `ErrorRetry` strip), manual Draft Box with Clear (✕) chip, hide persistence, morphing Insert → Submit, and two-step Undo-to-Raw.  
* Full D-pad/Mouse/Touch parity, horizontal/vertical wrap, strict focus trap (Back ignored, paired `KEY_UP` swallowed), G/H opening focus, \~300ms instant single-alt commit, auto-repeat on ⌫/arrows/⌫ Word, and Space long-press keyboard picker.  
* Zero-composition `commitText()`, batch Tap-to-Talk on-screen dictation capture (manual stop \+ 60s default safety cap), Settings screen (BYOK API keys, provider, dictation mode, custom vocabulary), viewport-proportional DPI scaling \+ Phase 07 dual-DPI check.

## **v1.0 Stretch Goal**

* **Deck Size Presets (Compact / Standard / Large):** Design grid to support resizing, with explicit approval to cut/defer to v1.1/v2 if 12-column keycap \+ corner-hint legibility across multiple presets proves unworkable.

## **v2 Backlog (Deferred)**

* Multi-item clipboard history.  
* Saved snippets / quick phrases (future Fn overlay panel).  
* Spoken voice commands ("new line", "delete that").  
* Per-app memory (remembering dock position or Draft Box toggle per app).  
* Double-tap lock for Ctrl, hardened Direct-Mode selection across flaky Chrome/WebView inputs, and restoring overwritten host-app selections on Direct-Mode Step-2 Undo.  
* Offline local STT (Sherpa-ONNX / Whisper.cpp).  
* In-app microphone / RMS floor calibration for varied public-release remotes.  
* Optional Deepgram `mip_opt_out=true` privacy toggle.  
* External zero-focus-stealing `tvQuickActions` voice-toggle triggers (`ACTION_VOICE_TOGGLE` / `KEYCODE_F9`) for users who want physical-button remapping.  
* Optional mid-recording BLE mic flatline detection (\~1.5 s of continuous exact-zero frames to alert or auto-stop on remotes with hard BLE firmware cutoffs — 15 s on Onn 4K remote, 30 s on Google TV Streamer Remote).

# **8\. Open Questions & Handoff for Upcoming Phases**

* **Phase 02 (Voice & AI Pipeline):** **Complete** — all voice capture, BYOK provider contracts, prompts, splicing, timeouts, and Undo-to-Raw mechanics are locked in `02 - Voice & AI Pipeline Spec`.  
* **Phase 03 (Architecture & CI Build):Complete** — from-scratch Kotlin IME, programmatic Android Views, True Pass-Through `onComputeInsets()`, `VirtualFocusController`, Leanback `PermissionTrampolineActivity`, Tink \+ DataStore storage, ⌫ auto-repeat vs. `!@#` Del, and CI/CD → Obtainium pipeline are locked in `03 - Technical Architecture`.  
* **Phase 04 (Remote Mic Hardware Spike):Complete** — direct `AudioRecord(VOICE_RECOGNITION)` on `remote-submix` (no FGS), click-resistant 0.002 RMS silence guard, OS/BLE-owned physical Mic key (`tvQuickActions` voice hooks deferred to v2), `swallowedDownKeyCodes` key-up guard, and live R8 Groq STT are verified in `04 - Remote Mic Spike Results`.  
* **Phase 07 (TV Testing & Release):**  
  * Execute Dual-DPI Verification Gate (custom DPI \+ stock Streamer 4K DPI).  
  * Final keep-or-cut call on Deck Size Presets (Compact / Standard / Large).  
  * Stress-test Tab/Shift+Tab, sticky Ctrl, `commitText()`, and selection controls across Chrome, Gmail, Termux, YouTube, and password fields.

