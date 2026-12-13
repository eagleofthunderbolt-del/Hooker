# Hooker

Hooker is an Android accessibility-based UI automation experiment. The default `main` branch README may describe an earlier diagnostic-only baseline; this feature branch contains additional experimental DeepSeek transfer code. The feature branch is not merged into `main`.

## Current feature-branch scope

### Diagnostics

- Discovers launchable apps by their displayed labels and records the package names discovered on the device.
- Provides a general accessibility-tree capture that filters for relevant controls and preserves their ancestors.
- Provides a DeepSeek-only **Dump Last Message** action. It reads raw text only from the last three direct child subtrees of a unique visible `chat_message_list`.
- Provides **Arm ChatGPT Dump** and **Dump Last Message (ChatGPT)**.
- ChatGPT diagnostics poll the active window every 500 ms for up to 60 seconds. Capture occurs when either:
  - a visible, focused, editable node with non-empty screen bounds is present; or
  - a known context-limit phrase is found in a visible, on-screen node.
- Provides **Arm ChatGPT Last 3 Message Structure Dump**. It reports every visible scrollable candidate found within the bounded traversal, including nested candidates and their hierarchy relationship. For each candidate it reports only the last three direct children in accessibility order, subtree paths, class/resource IDs, screen and relative bounds, visibility/control flags, text-node presence counts, and clickable-control candidates. It does not stringify or emit message text or content descriptions. Scrollable candidates and their children remain unclassified; sender identity and message boundaries are explicitly NOT_PERFORMED.
- Provides **TEST CHATGPT DISCOVERY + INSERTION (NO SEND)**. It inserts a fixed diagnostic draft and clears it only if the unique, freshly reacquired composer still contains that exact test value. It never activates Send or Stop.
- Provides **SEND ONE CHATGPT TEST MESSAGE**, behind a separate confirmation dialog. It sends one generated HOOKER_SEND_TEST marker to the currently open ChatGPT conversation. It does not retry an uncertain submission. Immediately before the one Send gesture, it reacquires the same ChatGPT window, reruns the context-limit preflight, and verifies the exact test payload remains in the unique composer and that the freshly located Send control is actionable.
- After the Android Send gesture callback, the send test polls UI evidence for up to six seconds and requires two consecutive positive observations of an empty composer plus the exact marker visible in the window. This is evidence that the UI reacted, not proof that the marker belongs to a validated outgoing message or that a backend accepted it. The diagnostic reports outgoing ownership as unverified and backend delivery as unconfirmed.
- The ChatGPT context scanner checks only these phrases: `Continue in a new chat`, `Message too long`, and `Context limit`. It reports the matched phrase and node metadata (class, resource ID, visibility, enabled state, and bounds). It does not copy arbitrary node text into the dump or logs.
- A context-limit-triggered capture is structural-only. It does not invoke the last-message raw-text dumper.
- The scanner is bounded to 3,000 nodes and 40 levels. Its report identifies a truncated scan; absence of a match in a truncated scan is inconclusive.

### Experimental five-hop flow

- **Test DeepSeek Send** runs a fixed test payload through the existing DeepSeek transfer engine. This is an actual UI insertion/submission attempt, not a read-only diagnostic action.
- **Extract & Prepare ChatGPT Transfer** is an experimental source-extraction path. It selects the latest text-bearing child in DeepSeek's `chat_message_list`, then requests ChatGPT launch.
- The user-invoked coordinator is wired for exactly five alternating submissions: DeepSeek → ChatGPT → DeepSeek → ChatGPT → DeepSeek → ChatGPT. It observes six source generations and makes at most one Send attempt per hop.
- DeepSeek and ChatGPT source adapters may classify an unambiguous, fully-left-of-CenterX latest candidate as `GEOMETRIC_EXPERIMENTAL`. The user explicitly authorized this evidence to qualify for the controlled prototype. It is not semantic authorship proof; ambiguous, overlapping, clipped, stale, or unknown candidates fail closed.
- Each hop is limited to 4,000 characters, requires a confirmed generation cycle, exact composer insertion, one Send attempt, and positive UI-acceptance evidence before advancing.
- **The five-hop state machine is integrated but not yet end-to-end runnable.** ChatGPT source generation and message-list selectors remain UNKNOWN, and both destination adapters still report `newOutgoingMessageObserved=false` because their exact-payload scan is window-wide rather than scoped to a validated outgoing-message item. The coordinator therefore stops at those unresolved gates instead of manufacturing success.
- A cleared composer or exact text visible somewhere in the window is not proof of a new outgoing message or backend delivery.

### DeepSeek watchdog and wake-up dispatch accounting

- The 15-second global deadline is now scheduled on a dedicated `ScheduledExecutorService`, independent of the main-thread polling Handler.
- When the watchdog expires, it records the expiry and sets an atomic deadline flag on the scheduler thread. State cleanup remains serialized on the main thread; therefore a blocked main thread can still delay the visible failure notification and cleanup.
- The state machine checks the deadline when polling/advancing and immediately before the irreversible `ACTION_SET_TEXT` and Send gesture actions. This prevents a late action after a long tree traversal has already crossed the deadline.
- This change does **not** move accessibility-tree traversal off the main thread and does not establish that traversal caused the earlier 34-second observation. Further profiling is required before claiming that cause is fixed.
- The wake-up attempt is consumed only when `dispatchGesture()` returns accepted. A rejected dispatch leaves it available and is rate-limited by a 750 ms retry delay until the existing composer-discovery deadline.
- The watchdog executor is shut down when the accessibility service is destroyed.

## Current destination safety gates

Before ChatGPT insertion, the destination adapter performs a fresh bounded context-indicator scan and aborts with `FAILED_CONTEXT_LIMIT` if a known indicator is found. Missing, ambiguous, or truncated scans fail closed. The adapter also requires a unique visible editable composer, preserves any existing draft, verifies exact insertion, and makes at most one Send gesture. DeepSeek destination insertion similarly requires an empty composer and a unique visible Send control. UI acceptance remains unconfirmed until a new outgoing message is identified inside a validated message item.

## Privacy notes

- General structural tree dumps omit `AccessibilityNodeInfo.text` and redact arbitrary content descriptions.
- The context scanner reads node text transiently only to compare against the three fixed indicator phrases. Arbitrary text is not retained or emitted.
- The explicit last-message diagnostic actions can include private conversation text from selected message subtrees.
- The DeepSeek extraction prototype reads the selected message text into process memory and exposes it through the app's copy action.
- Review copied or saved dumps before sharing them.

## Validation status

CI success verifies compilation and artifact upload only. It does not prove the diagnostic capture works on a physical device, that the detected ChatGPT package is correct on a given device, or that any message reached a backend. The ChatGPT tree and context-limit capture paths still require device validation.


## Experimental GPT-to-GPT Personal/Work loop

- The first two-agent target is ChatGPT in two Android profiles: an explicitly configured Implementer and an independently configured Reviewer. The role assignment is not inferred from whichever profile is currently active.
- `GptToGptLoopStateMachine` is a pure, fail-closed policy component. It requires distinct Personal/Work profile slots, distinct verified Android user IDs, the ChatGPT package, and window IDs before it can start.
- The handoff requires a complete Implementer response and preservation of the exact task ID, task, response, and caller-supplied evidence payload before a Reviewer submission attempt.
- Each exact payload gets one submission attempt. Uncertain, ambiguous, or timed-out delivery halts; it is never automatically resent.
- Reviewer UI receipt and Reviewer verdict are separate states. Only an independently evidenced `ACCEPTED` verdict completes the review; `REJECTED` requires an owner-authorized correction cycle; `AMBIGUOUS` halts.
- This is **policy and unit-test scaffolding only**. It is not wired to live accessibility actions, profile discovery, UI acceptance observation, or ChatGPT conversation capture.
- Critical platform blocker: the current accessibility window resolver observes package name, window ID, and bounds, but does not establish the Android user ID/profile type for each target app window. Do not mark a profile binding verified based on package/window geometry or active-window order. Live execution remains disabled until a trustworthy Android profile-identity source is implemented and validated on-device.
- The existing DeepSeek adapters and five-hop coordinator are not used by this GPT-to-GPT policy component and are preserved unchanged.


## Separate ChatGPT split-screen test stages

- **Background inspection** is passive. Hooker remains the active app while ChatGPT is resolved from one inactive split-screen application window. The diagnostic captures only the bounded metadata-only structure report and then revalidates that Hooker remains foreground and the same ChatGPT window remains inactive.
- Background inspection does not launch or activate ChatGPT, change focus, insert text, click controls, dispatch gestures, or send messages. It fails closed if the target is absent, ambiguous, inaccessible, or any application window cannot be resolved.
- **Foreground sending** remains the existing user-confirmed one-shot test and explicitly launches ChatGPT. It is not evidence of background operation.
- **Background sending** is not implemented and remains blocked until background inspection is validated on a physical split-screen device and separately reviewed.
