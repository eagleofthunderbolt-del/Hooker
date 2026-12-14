# Diagnostic Center

## Scope

Diagnostic Center is an application-independent, read-only Android accessibility observer. It is isolated from transfer workflow state and does not depend on Agogo, ChatGPT, DeepSeek, or any package allowlist. It can observe any foreground application for which Android exposes accessibility events and window content.

## User workflow

1. Enable Hooker Diagnostic Center in Android Accessibility settings.
2. Start a capture session in Hooker.
3. Pause and resume without changing the session ID or resetting the event sequence.
4. Stop to make the session immutable.
5. Select a session for live inspection, evidence review, export, or deletion (deletion is restricted to stopped sessions).

Unredacted text is disabled by default. The explicit per-session checkbox authorizes storing visible text in that session and its exports, but password fields remain redacted even with that authorization. SHA-256 hashes are integrity checks only; they are not anonymization.

## Storage layout

Each session is stored under files/diagnostic-center/sessions/<session-id>/:

- session.json
- device.json
- windows.json
- events.jsonl
- accessibility-snapshots/
- evidence-analysis.json
- reliability-report.json

Export additionally generates:

- manifest.json
- manifest.sha256
- response-evidence.json
- submission-evidence.json
- collection-errors.json
- diagnostic-report.json

The manifest inventories every payload file except itself, with exact byte size and SHA-256. A separate manifest.sha256 sidecar hashes the manifest itself, avoiding an impossible recursive self-hash. The ZIP validator checks the sidecar, every inventory entry, byte sizes, hashes, duplicate entries, missing entries, and unexpected entries.

## Completeness and retention

- Event log maximum: 8 MiB per session.
- Snapshot maximum: 2 MiB per snapshot.
- Session storage maximum: 32 MiB.
- Node traversal maximum: 1,200 nodes and depth 60.
- Full hierarchy snapshots are rate-limited to one per 500 ms per app/window; all delivered accessibility events remain in the event journal with an explicit snapshot status such as CAPTURED, SKIPPED_THROTTLED, SKIPPED_EVENT_TYPE, ROOT_UNAVAILABLE, or SKIPPED_STORAGE_LIMIT.
- The 32 MiB session budget reserves up to 8 MiB for the append-only event journal and 64 KiB for dropped-event metadata. The snapshot budget is checked at snapshot time, not by rescanning the session directory on every event.
- Dropped-event details retain the attempted sequence, capture ID, original event uptime, capture timestamp, and reason for the most recent 100 drops. The total dropped count and omitted-detail count remain available.
- Every known limit breach marks the session incomplete and records dropped-event or truncation metadata. If the append-only event journal is full (or a single event cannot fit), the session transitions explicitly to LIMIT_REACHED; collection stops instead of repeatedly writing unbounded drop records. No earlier event or snapshot is silently deleted.
- Interrupted or failed writes are added to collection errors when storage remains writable. Sequence recovery reads the append-only event journal tail; export independently checks complete JSON-line records, contiguous sequence numbers, and monotonic capture timestamps.
- Incomplete sessions still export a structurally validated ZIP with complete=false and completenessStatus=INCOMPLETE.

## Observation semantics

- OBSERVED: directly captured Android event, node property, window, or device fact.
- DERIVED: a conclusion computed from explicitly identified observations.
- UNKNOWN: evidence is absent, ambiguous, or insufficient.
- ERROR: collection or persistence failed.

Generic accessibility activity is not proof of assistant response identity, complete response boundaries, generation completion, or successful message submission. Submission analysis remains UNKNOWN; this service never submits messages.

## Safety boundary

The Diagnostic Center service only reads accessibility events, windows, and node properties. It does not invoke performAction, click, type, copy, use the clipboard, launch apps, submit messages, or modify conversations. Collection starts only after the user starts a session and stops recording when paused or stopped. While Diagnostic Center mode is open, a persistent guard makes the legacy Hooker workflow service inert, preventing an unrelated pending workflow from acting on target apps. The guard is cleared only by the explicit Exit Diagnostic Center control or Back action.

## Device validation checklist

On a physical Android device:

1. Install the Diagnostic Center APK and enable its dedicated accessibility service.
2. Capture sessions in Agogo, ChatGPT, and another supported app such as DeepSeek.
3. Verify package/window transitions and event sequence continuity.
4. Pause, interact with apps, resume, and verify no events were recorded during the pause and sequence numbers continue afterward.
5. Stop and export each session.
6. Independently unzip each export; verify manifest.sha256, every file size, and every SHA-256 entry.
7. Confirm truncation, inaccessible nodes, or dropped events produce INCOMPLETE status and explicit warnings.
8. Confirm the target applications remain usable and no text is entered, sent, or modified by Hooker.

CI and unit tests do not replace this physical-device validation.
