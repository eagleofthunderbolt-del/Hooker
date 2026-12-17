# RECOMMENDED — Self-Organizing Responsibilities and Mutual Checkpoint Work Sharing

**Status: RECOMMENDATION ONLY — NOT AUTHORISED**

This document records a proposed collaboration model for HEI and the Hooker repository. It is not an approved policy, implementation specification, task assignment, or permission to modify runtime behaviour.

## 1. Self-organizing responsibility allocation

- The Owner does not pre-assign one AI as Implementer and the other as Reviewer.
- Both AIs independently inspect the task, identify the work required, and propose how responsibilities should be distributed.
- They exchange proposals, challenge assumptions, discuss risks and dependencies, and agree on a responsibility allocation before execution.
- Implementing, reviewing, testing, researching, integrating, and documenting are responsibilities to be allocated for the task, not permanent identities attached to either AI.
- The allocation may be revisited by mutual agreement when evidence, progress, blockers, or task needs change.
- The AIs must make responsibility ownership explicit after agreement. Self-organization does not mean ambiguity or that both assume the other is doing a task.
- Required independent checking must still be preserved. An AI must not treat its own work as independently reviewed merely because responsibilities are flexible.
- Owner-reserved decisions, protected actions, and action-specific authorization remain unchanged. Agreement between AIs cannot grant authority reserved to the Owner.

## 2. External checkpoint trigger and mutual reassessment

A checkpoint is triggered by an external timing mechanism (for example, a scheduler or timer), not by relying on either AI to remember or self-trigger the checkpoint.

When the checkpoint expires:

1. Both AIs check each other's latest messages and reported progress.
2. Both compare actual progress with the agreed work, estimates, dependencies, and remaining effort.
3. Both discuss what should happen next and explicitly consider the applicable options.
4. They agree whether to continue as planned, adjust the estimate/checkpoint, request help, divide remaining work, or report a blocker.
5. They record the decision, responsibility owners, and next checkpoint/action.

The checkpoint triggers reassessment. It does not automatically interrupt work, transfer ownership, or authorize a new action.

## 3. Options when one AI finishes before the other

### Option A — Small remaining amount

If one AI has finished and the other has only a small amount of work remaining, the AI already responsible for that work completes it. The finished AI does not take over the unfinished work. The pair may agree to a short extension/checkpoint if needed.

### Option B — Substantial remaining amount

If substantial work remains, the AI still working may request assistance. Both AIs discuss the remaining work, identify separable parts and dependencies, and agree whether and how to divide it. No unilateral takeover occurs.

### Option C — Continue or adjust

At the mutual checkpoint, both may conclude that the current allocation remains appropriate, or agree to adjust estimates and the next checkpoint. They should not redistribute work merely because one AI finished earlier.

### Option D — Blocked or unsuitable for sharing

If the remaining work is blocked, tightly coupled, unsafe to split, or requires authority neither AI has, they record the blocker and identify the required evidence or Owner decision. They do not manufacture progress by transferring ownership.

## 4. Completion and verification

- Each AI reports the work it actually completed and the evidence supporting it.
- Any shared or redistributed work has explicit owners and handoff boundaries.
- The combined deliverable is checked against the task's acceptance criteria.
- Independent verification remains independent where required; task negotiation does not waive it.
- The final record distinguishes completed, incomplete, blocked, and not-run work.

## 5. Authority and implementation boundary

**NOT AUTHORISED:** The recommendations in this file have not been approved for adoption or implementation.

Until the Project Owner explicitly authorises the relevant changes:
- Do not amend canonical HEI workflows, governance, state-transition contracts, Books, Skills, or authorization rules on the strength of this recommendation.
- Do not implement timers, schedulers, task-sharing automation, role-allocation logic, or runtime changes in Hooker on the strength of this file.
- Do not create or promote an implementation task, assign work, change project status, or infer approval from publication or discussion.
- Treat this file as a proposal for review and Owner disposition only.

The creation of this recommendation file is itself only a documentation action requested by the Owner. It does not authorise the proposed system behaviour.

## 6. Open design questions for later review

- How checkpoint intervals are selected and adjusted for different task sizes.
- Which external timing mechanism is authoritative and how missed/duplicate triggers are handled.
- What minimum progress evidence each AI must provide at a checkpoint.
- How to define "small" versus "substantial" remaining work without relying on arbitrary universal thresholds.
- How to record negotiated responsibility changes and preserve traceability.
- How the model preserves independent review when the same AI may perform multiple responsibilities at different stages.

## Change receipt

- Action: Created this recommendation document in the Hooker repository.
- Path: `recommended.md`
- Scope: Proposal/documentation only.
- Approval status: NOT AUTHORISED FOR IMPLEMENTATION.
- Runtime/code/policy changes: None.
