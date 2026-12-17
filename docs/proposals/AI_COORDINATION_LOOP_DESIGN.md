# Hooker AI Coordination Loop — Design Proposal v0.1

**Status: proposal only.** This document records a future design direction requested for Hooker. It does not change the current diagnostic build, authorize functional message extraction/insertion/sending, or claim any feature is implemented. The current README remains authoritative for the current build: Hooker is read-only accessibility diagnostics.

## 1. Product boundary

Hooker is the app-to-app automation/runtime bridge. HEI defines how collaborating AIs should reason, plan, allocate, challenge, verify, and obtain authorization. Hooker should provide the technical transport and runtime events, not become the owner of HEI governance.

The proposed coordination loop supports two AI apps working as a fluid team:
- jointly agree on the task and subtasks;
- record temporary work ownership and dependencies;
- exchange status and artifacts;
- detect completion/idle events without confusing them;
- trigger scheduled coordination checkpoints;
- deliver or queue coordination messages;
- let the AIs jointly assist, split, pair, extend, or reallocate remaining work.

## 2. Time and checkpoint model

Do not rely on an LLM to watch a clock or accurately predict its own runtime. The LLM may propose an effort estimate and confidence, but Hooker (or a separately authorized scheduler) must record actual wall-clock timestamps and trigger checkpoints.

Proposed lifecycle:
1. Persist a coordination session and task/subtask IDs.
2. Record start time, suggested checkpoint interval, and basis/uncertainty of the estimate.
3. Schedule a checkpoint using an Android mechanism appropriate to the required guarantee.
4. At checkpoint, record the event and inspect available app activity/status.
5. If an app is actively generating, queue its coordination prompt until a safe input point; do not assume an Accessibility event can safely interrupt generation.
6. If the app is idle, deliver the status/check-in message only through an explicitly implemented and authorized interaction path.
7. Capture acknowledgement/status and actual event time where observable.
8. Trigger team reassessment; persist the resulting extension, assistance, split, pair-work, reallocation, or blocker decision.
9. Schedule the next checkpoint only if the task remains active.

A checkpoint is not a hard task deadline, forced interruption, or proof of completion. An app becoming idle is not equivalent to the AI reporting its subtask complete. Missing status is UNKNOWN/UNRESPONSIVE.

## 3. Suggested runtime components

- **Session/Task State Store:** durable session, task graph, temporary owners, statuses, artifacts, checkpoints, message IDs, and history.
- **Clock/Scheduler:** records monotonic elapsed time and wall-clock event timestamps; schedules and recovers pending checkpoints after process death/reboot.
- **App Activity Observer:** distinguishes observed generation/idle/foreground/background/unknown states where the target app exposes enough evidence. Unknown must remain unknown.
- **Message Queue/Transport:** stores messages with unique IDs, recipient app, task/phase, delivery state, retry count, and expiry; handles duplicates idempotently.
- **Status/Completion Capture:** retrieves explicit AI status and artifact evidence. Do not equate visual idle or missing spinner with semantic completion.
- **Coordination Event Router:** dispatches checkpoint, completed, blocked, help-requested, app-unresponsive, and retry events.
- **Evidence/Diagnostics Log:** records observed times, source, app/package, action, result, failures, and limitations without storing raw chat text unnecessarily.

## 4. Android scheduling considerations

Official Android guidance distinguishes:
- in-process asynchronous work, which is not guaranteed to continue if the app leaves a valid lifecycle state;
- WorkManager, generally appropriate for persistent deferrable work, but not guaranteed to run at an exact requested instant;
- AlarmManager exact alarms, which can be appropriate for genuinely time-critical events but are subject to permission and platform restrictions;
- foreground services, which are user-visible and restricted, and should not be used as a blanket workaround.

References:
- https://developer.android.com/develop/background-work/background-tasks
- https://developer.android.com/develop/background-work/services/alarms
- https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started

Hooker should choose based on measured timing needs, Android version, target SDK, permissions, Doze/app standby behavior, and user-visible requirements. Do not promise exact seven-minute delivery until tested on the target device.

## 5. Checkpoint behavior example

Two subtasks begin at T0 with a provisional checkpoint at T+7 minutes.
- AI A finishes at T+5 and records its artifact/status.
- AI B remains active.
- At T+7 the scheduler emits a checkpoint event.
- Hooker checks both app states and latest messages.
- If B is nearly done, the team may agree on a short extension.
- If B is blocked or has substantial work remaining, A can help with a separable subtask or both can pair.
- The task state records the new allocation and next checkpoint.

If an AI is still generating at T+7, Hooker should not blindly interrupt it. Queue the coordination event and process it when a safe input/response boundary occurs, unless a separately tested interrupt behavior is explicitly selected.

## 6. Reliability and safety requirements

- Durable timers and session state survive process death/reboot or explicitly report loss.
- Unique message IDs and idempotent delivery prevent duplicate coordination actions.
- Retry/backoff and expiry are explicit.
- Clock events distinguish scheduled time, actual trigger time, message dispatch time, observed delivery, retrieval, and acknowledgement.
- No false claim of receipt or completion based on a sent message, app idle state, or accessibility event alone.
- No simultaneous uncontrolled writes to the same artifact; require task ownership/isolation and versioned integration.
- Accessibility permissions and user consent remain explicit.
- Diagnostics redact conversation content unless content capture is separately authorized and required.
- Fail closed on ambiguous target app, uncertain state, missing permission, or unclear send control.
- Preserve the current diagnostic-only build boundary until separate implementation authorization and review.

## 7. Open questions before implementation

1. Which AI apps and package IDs are in scope for the first coordination prototype?
2. Can each target app accept a queued coordination prompt without disrupting generation?
3. What observable evidence distinguishes generating, idle, failed, and waiting-for-user?
4. Which Android scheduler gives sufficient timing guarantees on the target Android 12 tablet?
5. What happens when Hooker is force-stopped, the device reboots, or battery optimization delays work?
6. Should status capture include only structured status markers, or any response text? Prefer minimal structured status.
7. How are shared artifacts and task ownership represented when the AI apps have no common repository?

## 8. Research basis

- DynTaskMAS (2025 preprint): dynamic task graphs and event-driven asynchronous completion/availability/failure notifications. https://arxiv.org/abs/2503.07675
- LATTE (2026 preprint): shared evolving task graph, worker-initiated claims, task release/reallocation, completion and verification operators; reports explicit tracking of stragglers and coordination overhead. https://arxiv.org/abs/2605.06320
- Can LLMs Perceive Time? (2026 preprint): reports poor self-runtime estimation and recommends external timing infrastructure. https://arxiv.org/abs/2604.00010
- In Search of Lost Time (2026 preprint): reports weak temporal self-estimation despite knowledge of time concepts. https://arxiv.org/abs/2611.10536

These are design inputs, not proof that Hooker can implement the behavior with its current accessibility-only diagnostic architecture.

## 9. Explicit non-goals

This proposal does not:
- change Hooker's current read-only diagnostic implementation;
- add code, permissions, accessibility actions, app launching, message insertion, or message sending;
- make Hooker responsible for HEI role/governance decisions;
- guarantee exact scheduling or message delivery;
- equate app inactivity with AI task completion;
- authorize release or merge.

**Disposition:** documentation proposal for review only. No implementation or test is claimed.
