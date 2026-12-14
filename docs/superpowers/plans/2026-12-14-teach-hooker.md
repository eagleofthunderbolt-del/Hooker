# Teach Hooker Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add user-assisted teaching and persistent, revalidated recognition profiles for AI app controls.

**Architecture:** A pure Kotlin profile/matching core, app-private atomic persistence, and AccessibilityService capture. Accessibility selectors are primary; API 30+ screenshot templates with an optional selection overlay are fallback. Recognition fails closed on ambiguity.

**Tech Stack:** Kotlin/JVM 17, Android SDK compile 35 / min 26 / target 35, JUnit 4.13.2.

**Spec:** `docs/superpowers/specs/2026-12-14-teach-hooker-design.md`

## Global Constraints
- No root or root-dependent behavior.
- Preserve all DeepSeek-related implementation.
- Accessibility primary; visual fallback; never replay absolute coordinates blindly.
- Visual screenshot teaching is API 30+ only; minSdk remains 26.
- Overlay permission is optional and requested only for visual teaching.
- Recognition alone never clicks or sends.
- No chat text in profiles or routine logs.
- No Railway deployment or backend dependency.

## Review Focus
- Duplicate/ambiguous candidates return UNKNOWN.
- App version, orientation, keyboard, density, and viewport changes require revalidation.
- Screenshot denial, secure windows, API 26–29, and overlay denial fail gracefully.
- Corrupt/partial writes never replace the last valid profile.
- Node text/descriptions may contain conversation data; only allowlisted control labels may persist.

---

### Task 1: Profile model and persistence
**Files:** Create `RecognitionProfile.kt`, `RecognitionProfileStore.kt`, and `RecognitionProfileTest.kt`.

**Interfaces:** `ControlRole` = COMPOSER, SEND, COPY, RESPONSE_CONTAINER, STOP_GENERATION. `AccessibilityLocator` stores package, class, resource ID, allowlisted label, normalized bounds, ancestor path and sibling context. `VisualLocator` stores template bytes/checksum, normalized bounds and matcher version. `ControlProfile` combines role, optional locators, app version and validation context. Store exposes `save(profile)`, `load(packageName)`, and `delete(packageName)`.

- [ ] Write failing tests for all roles, package isolation, role replacement, Unicode round-trip, corrupt profile handling, and atomic replacement.
- [ ] Run `./gradlew testDebugUnitTest`; verify expected missing-type failures.
- [ ] Implement immutable models and app-private atomic persistence without unnecessary dependencies.
- [ ] Run focused tests and the full unit suite.
- [ ] Commit `add Teach Hooker profile model and storage`.

### Task 2: Accessibility teaching and matching
**Files:** Create `AccessibilityLocatorCapture.kt`; modify `HookerAccessibilityService.kt` and `accessibility_service_config.xml`; create `AccessibilityLocatorMatcherTest.kt`.

**Interfaces:** Capture the clicked event source plus bounded ancestor/sibling context. Extract structural attributes and allowlisted labels only. Matcher returns Match(candidate, confidence) only for one candidate above threshold and runner-up margin; otherwise Unknown(reason).

- [ ] Write failing tests for resource-ID match, contextual fallback, wrong package, invisible/disabled candidates, duplicates, low confidence and ambiguous runner-up.
- [ ] Run unit suite and verify expected missing-matcher failures.
- [ ] Implement bounded snapshot capture and deterministic weighted matching; retain node ownership/recycling discipline.
- [ ] Run focused and full tests.
- [ ] Commit `add accessibility Teach Hooker recognition`.

### Task 3: Screenshot visual fallback
**Files:** Create `VisualTemplateMatcher.kt`, `VisualTeachOverlay.kt`, and `VisualTemplateMatcherTest.kt`; modify service, manifest, and accessibility config.

**Interfaces:** API 30+ AccessibilityService screenshot capture; overlay displays captured frame and maps taps through the displayed-image transform to screen-space bounds; matcher consumes pixel buffers and normalized search bounds and returns unique Match or Unknown. Overlay permission is requested only for explicit visual teaching.

- [ ] Write failing pure matcher tests for exact/scaled match, changed background, no match, repeated-pattern ambiguity and clipping.
- [ ] Run tests to verify expected missing-matcher failures.
- [ ] Implement bounded template matching, screenshot lifecycle and overlay cleanup for cancel/denial/interruption.
- [ ] Run focused/full tests and assemble debug APK.
- [ ] Commit `add screenshot visual teaching fallback`.

### Task 4: Teach Mode UI and validation
**Files:** Create `TeachModeController.kt` and tests; modify `MainActivity.kt` and strings.

**Interfaces:** Select app, start teaching, select semantic role, review candidate, save/cancel. Status states: waiting-for-tap, candidate-review, saved, visual-fallback-unavailable, profile-invalidated. Validation checks package, app version and display context. Teaching/recognition never dispatches actions.

- [ ] Write failing controller tests for state transitions, wrong package, role replacement, cancel, unavailable visual fallback and stale profile.
- [ ] Verify expected failures.
- [ ] Implement controller and minimal accessible UI for five roles and per-app profile status.
- [ ] Run focused/full tests and debug build.
- [ ] Commit `add Teach Hooker UI and profile validation`.

### Task 5: Integration review
- [ ] Test profile save/load and accessibility-first/visual-fallback ordering.
- [ ] Run full unit suite and debug build.
- [ ] Review privacy, coordinate replay, stale profile acceptance, service lifecycle, and accidental DeepSeek deletion.
- [ ] Record device-only checks separately; CI cannot prove screenshot, overlay, or target-app selection behavior.
- [ ] Commit `verify Teach Hooker recognition workflow`.


### Task 6: Adaptive Recognition Engine and Smart Anchor

**Files (final paths may be refined after source inspection):**
- Create: `AdaptiveRecognitionEngine.kt`, `RecognitionEvidence.kt`, `SmartAnchorController.kt`, and focused unit tests.
- Modify: `HookerAccessibilityService.kt`, accessibility service config, `AndroidManifest.xml`, and Teach Hooker UI.
- Add overlay permission onboarding only for explicit Smart Anchor activation.

**Interfaces:**
- Recognition: `VERIFIED(candidate, confidence, evidence)`, `CHANGED_RECOGNIZABLE(candidate, confidence, evidence)`, `UNKNOWN(reason)`.
- Anchor: `ATTACHED`, `RECHECKING`, `DETACHED`.
- Every action requests a fresh unique match; no stale node handles or saved-coordinate dispatch.
- Window/content events invalidate cached geometry; coalesce noisy event bursts and ignore Hooker's own overlay.
- Smart Anchor position derives from current composer bounds and current usable display geometry. The overlay must not steal focus or intercept unrelated touches.
- Adapt profile only after independent stable evidence and safe validation; update atomically while retaining the prior known-good profile.

- [ ] Write tests for fresh-per-action matching, role-specific confidence, runner-up ambiguity, conflicting evidence, package/window mismatch and stale context.
- [ ] Write Smart Anchor state tests for attach, recheck, detach, permission revocation, composer disappearance, and keyboard/rotation/scroll changes.
- [ ] Test that overlay movement is derived from fresh bounds, clamps to usable display bounds, and never dispatches actions while RECHECKING/DETACHED.
- [ ] Implement event-driven invalidation and bounded re-evaluation; do not interpret an accessibility event as identity proof.
- [ ] Implement optional `TYPE_APPLICATION_OVERLAY` with explicit permission flow, minimal touch region, pass-through outside the control, and IME/system-layering fallback to hidden/DETACHED.
- [ ] Implement cautious atomic profile adaptation and explicit Teach Mode re-teaching for material identity changes.
- [ ] Run unit tests and debug build; device-test keyboard, scroll, rotation, permission denial/revocation and app-version change before claiming Smart Anchor works.
- [ ] Review for overlay feedback loops, focus theft, stale node use, blind coordinate actions, and accidental DeepSeek removal.


### Task 7: ChatGPT composer variants and integration identity

- [ ] Model integration identity separately from package name: native Android package versus web origin + browser/tab context.
- [ ] Add `Ask ChatGPT` as an allowlisted supporting COMPOSER label for ChatGPT Android and ChatGPT Web.
- [ ] Keep independent profiles; never merge Android and Web selectors.
- [ ] Test placeholder-present, placeholder-absent-after-text-entry, matching text in a non-composer node, and wrong-origin/package cases.
- [ ] Require editable/focusable semantics plus structural and current-geometry evidence even when the placeholder is present.

### Task 8: Adaptive conversation scrolling and response acquisition

**Files:** Create `AdaptiveScrollController.kt`, `ResponseSegmentAssembler.kt`, and focused unit tests; extend per-integration profile schema and AccessibilityService integration.

**Interfaces:**
- Scroll navigation: `AT_LATEST`, `SCROLL_REQUIRED(direction)`, `WAIT_GENERATION`, `UNKNOWN(reason)`.
- Acquisition: `COMPLETE(responseId, exactText, evidence)` or `INCOMPLETE(reason)`.
- Teach scrollable conversation container, direction toward latest boundary, response boundaries, and generation status per app profile.
- Reuse Adaptive Recognition Engine for fresh container/response/status validation. This controller owns navigation/acquisition; Smart Anchor remains composer-only.
- Prefer current accessibility scroll actions; use a freshly validated gesture only as fallback.
- Assemble ordered contiguous response segments; preserve exact text and reject gaps, conflicting duplicates, truncation, identity changes, and missing boundaries.
- Persist only COMPLETE response data before transfer.

- [ ] Add tests for both scroll directions, auto-scroll disabled, nested container ambiguity, no-progress loops, generation incomplete, and latest boundary missing.
- [ ] Add segment assembly tests for Unicode/multiline preservation, overlap/duplicates, conflicting duplicates, gaps, missing start/end, response ID changes, and truncation.
- [ ] Implement bounded adaptive scrolling and revalidate after every scroll.
- [ ] Implement generation completion validation and exact segment acquisition.
- [ ] Implement Response Memory persistence before transfer and preserve completed source response after downstream failure.
- [ ] Run full unit suite and debug build; mark real-device checks unverified until actually exercised on device.
