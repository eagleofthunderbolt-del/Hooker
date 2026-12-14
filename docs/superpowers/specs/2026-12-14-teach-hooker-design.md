# Teach Hooker Design

## Intent
Teach Hooker lets a user identify important controls in each AI application once and save app-specific recognition profiles for later workflows.

## Goals
- Teach COMPOSER, SEND, COPY, RESPONSE_CONTAINER, and STOP_GENERATION roles.
- Prefer accessibility identity and context; use user-selected screenshot templates as fallback.
- Revalidate before every future action; ambiguity returns UNKNOWN.
- Persist profiles privately and independently per package.
- Preserve DeepSeek components for future provider support.

## Non-goals
- No root, bootloader changes, system partition modifications, or root-dependent features.
- No blind coordinate replay, auto-send from recognition, or inference that a response container proves latest-message identity/completion.
- No server/backend dependency or Railway deployment.

## Approaches
- Accessibility-only: safest, but cannot support controls omitted from the accessibility tree.
- Coordinates-only: simple, but fragile under layout, keyboard, rotation, density, scrolling, and app updates.
- Hybrid (selected by Owner): accessibility primary; screenshot template fallback; normalized geometry only as a locator hint and never an unchecked action target.

## Design
1. User selects an installed target app and starts Teach Mode.
2. For accessibility-exposed controls, a view-click event captures a bounded node snapshot and ancestor/sibling context. Arbitrary chat text and descriptions are never persisted; labels are allowlisted.
3. User assigns one of the five roles and confirms the candidate.
4. If the node is absent/insufficient, API 30+ screenshot capture plus optional overlay permission presents a screen-aligned captured frame. The user selects the control region in that frame. The cropped template and normalized bounds are saved.
5. Recognition verifies package/version/display context, then searches accessibility candidates. It accepts only one candidate above a confidence threshold and runner-up margin; otherwise it tries visual matching. Visual matching likewise requires a unique match. Failure or disagreement returns UNKNOWN.
6. Any coordinate is derived from a fresh current match. Saved absolute coordinates are never replayed.
7. Profiles are stored in app-private storage with atomic replacement, schema/matcher versions, app version, locator metadata, template checksum, and validation context. No message text or routine screenshots are logged.

## Platform constraints
- Keep minSdk 26, compileSdk 35, targetSdk 35.
- Accessibility matching works at minSdk; AccessibilityService screenshots require API 30+.
- Visual teaching is disabled on API 26–29 and on screenshot/overlay denial.
- Overlay permission is requested only after the user chooses visual teaching.
- Secure windows and Android restrictions cause a safe unavailable/UNKNOWN result.

## Acceptance
- Separate Agogo and ChatGPT profiles save/reload across process death.
- All five roles can be taught and deterministically replaced.
- Unicode metadata round-trips; corrupt writes do not destroy the last valid profile.
- Duplicate, stale, invisible, disabled, wrong-package, and low-confidence candidates return UNKNOWN.
- Keyboard/orientation/density/app-version changes require revalidation.
- Screenshot denial, secure windows, and API 26–29 fail gracefully.
- Teaching and recognition never click or submit.
- Existing discovery behavior and DeepSeek-related files remain intact.


## Adaptive Recognition Engine (Owner-approved extension)

### Core principle
**Teach once, validate continuously, adapt cautiously.** A saved profile is evidence for matching, never authority to click. Every action requires a fresh, unique recognition result.

### Recognition evidence
For each role, preserve the following evidence where available:
- Exact target package and app version/version code.
- Accessibility resource ID, class and control type.
- Text/content description only when explicitly allowlisted as stable control metadata; never persist arbitrary conversation text.
- Parent/ancestor path and bounded sibling/neighbor signatures.
- Normalized element bounds, dimensions and relative position to stable anchors.
- Current window/display context, orientation, density, viewport and keyboard/inset state.
- Optional visual template, crop bounds, template algorithm version and checksum.
- Last validation outcome/time and profile schema version.

No single field (especially coordinates, text, or visual similarity) is sufficient by itself for a high-risk action.

### Per-interaction validation
Before focus, text insertion, copy, or submit:
1. Confirm the active package and target window.
2. Re-read the current accessibility hierarchy; never reuse a stale node handle.
3. Generate candidates using stable identity, class/type, hierarchy and neighbor context.
4. Score independent evidence with role-specific thresholds and a runner-up margin.
5. Check geometry plausibility relative to current viewport and known anchors.
6. If accessibility evidence is insufficient, use a fresh screenshot and compare the visual template in a bounded, current search region.
7. Require one unique candidate. Re-read its current bounds and enabled/visible/actionable state immediately before dispatch.
8. If evidence conflicts, is stale, or is ambiguous, return UNKNOWN and do not interact.

Functional consistency is validated only through safe, non-submitting checks (e.g. focusability/editability for COMPOSER, clickability/enabled state for SEND). Never test a SEND control by clicking it. Successful dispatch must be verified separately; recognition is not proof of action success.

### Change detection and adaptation
- Listen for relevant AccessibilityService window/content events, including `TYPE_WINDOW_CONTENT_CHANGED`, `TYPE_WINDOW_STATE_CHANGED`, and `TYPE_WINDOWS_CHANGED` where supported.
- Treat events as invalidation signals, not proof of a specific control's identity. Event streams may be incomplete or noisy.
- Re-evaluate on keyboard/inset changes, scroll, resize, orientation, display density/viewport changes, app version changes, target window changes and hierarchy mutations.
- Debounce/coalesce bursts of content events and ignore Hooker's own overlay window to prevent feedback loops.
- On a change, transition to RECHECKING before moving or showing the anchor.
- A profile may be adapted only after a fresh, unique match supported by stable identity/structure and a successful non-destructive validation. Record the new context atomically; retain the previous known-good profile until the update validates.
- A visual-only or coordinate-only candidate must never silently rewrite the accessibility identity.
- If an app version changes or independent evidence materially conflicts, mark the affected role STALE/UNKNOWN and request Teach Mode. Do not auto-learn from a low-confidence candidate.

### Smart Anchor floating control
Smart Anchor is a persistent, optional, context-aware floating control attached to the currently verified COMPOSER:
- Position is derived from the composer's latest `getBoundsInScreen()` bounds plus a small display-relative offset; it is never replayed from stored absolute coordinates.
- Track fresh composer bounds after relevant window/content events, keyboard/inset changes, scroll, resize and orientation changes.
- States:
  - `ATTACHED`: one current composer candidate passes role-specific confidence and uniqueness thresholds.
  - `RECHECKING`: layout/window changed; freeze interaction and revalidate.
  - `DETACHED`: no unique verified composer, wrong app/window, permission lost, screenshot unavailable when required, or profile stale.
- State transitions must be observable and accessible; uncertainty must be visually distinct and must disable the control's action.
- Never place the overlay over the composer text-entry target or Send control. Clamp the computed position to the usable display bounds and avoid system bars/cutouts where possible.
- Respect IME/system-window layering: `TYPE_APPLICATION_OVERLAY` is below critical system windows and the IME may cover it. If the anchor cannot remain visible, hide/detach rather than fighting the keyboard or stealing focus.
- Overlay touch region must be minimal; outside it, touches pass through. Do not make the overlay full-screen touchable.
- Request `SYSTEM_ALERT_WINDOW` only after explicit user activation of Smart Anchor. Permission denial leaves the rest of Teach Hooker functional without the floating control.
- Do not let Hooker's overlay-generated window events trigger an endless recognition/update loop.

### Explicit outcome model
Recognition result: `VERIFIED(candidate, confidence, evidence)`, `CHANGED_RECOGNIZABLE(candidate, confidence, evidence)`, or `UNKNOWN(reason)`.
Anchor state: `ATTACHED`, `RECHECKING`, or `DETACHED`.
These are separate from action outcomes. A verified recognition result never means a click, text insertion, copy, or submission succeeded.

### Additional acceptance criteria
- Every interaction obtains a fresh recognition result; stale nodes/bounds are rejected.
- Wrong package/window, ambiguous duplicates, low confidence, conflicting evidence, disabled/invisible controls and stale app version return UNKNOWN.
- Keyboard appearance/disappearance, scrolling, resizing, orientation and display changes trigger rechecking before anchor repositioning.
- Smart Anchor follows only a uniquely verified composer and never follows a raw saved coordinate.
- The anchor detaches or hides if the composer cannot be verified, permission is revoked, or the IME/system window obscures it.
- Overlay does not intercept unrelated app touches or create an accessibility event feedback loop.
- Adaptation is atomic, evidence-backed and reversible; uncertainty never causes silent profile mutation.
- SEND is never functionally tested by clicking; recognition and dispatch verification remain separate.
