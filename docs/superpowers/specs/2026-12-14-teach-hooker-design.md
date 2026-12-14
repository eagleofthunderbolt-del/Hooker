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
