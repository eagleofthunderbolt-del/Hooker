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
- The ChatGPT context scanner checks only these phrases: `Continue in a new chat`, `Message too long`, and `Context limit`. It reports the matched phrase and node metadata (class, resource ID, visibility, enabled state, and bounds). It does not copy arbitrary node text into the dump or logs.
- A context-limit-triggered capture is structural-only. It does not invoke the last-message raw-text dumper.
- The scanner is bounded to 3,000 nodes and 40 levels. Its report identifies a truncated scan; absence of a match in a truncated scan is inconclusive.

### Experimental DeepSeek flow

- **Test DeepSeek Send** runs a fixed test payload through the existing DeepSeek transfer engine. This is an actual UI insertion/submission attempt, not a read-only diagnostic action.
- **Extract & Prepare ChatGPT Transfer** is an experimental source-extraction path. It selects the latest text-bearing child in DeepSeek's `chat_message_list`, then requests ChatGPT launch.
- The extraction parser does not yet positively verify the message role as assistant. Do not treat its output as role-verified.
- The ChatGPT destination adapter contains an exact-insertion and single-Send path, but the current coordinator rejects the DeepSeek source candidate because its role evidence is UNKNOWN. Therefore the coordinator currently stops before ChatGPT insertion or Send. Do not interpret the adapter's existence or SEND_ENABLED build flag as proof that an end-to-end transfer is available.

### DeepSeek watchdog and wake-up dispatch accounting

- The 15-second global deadline is now scheduled on a dedicated `ScheduledExecutorService`, independent of the main-thread polling Handler.
- When the watchdog expires, it records the expiry and sets an atomic deadline flag on the scheduler thread. State cleanup remains serialized on the main thread; therefore a blocked main thread can still delay the visible failure notification and cleanup.
- The state machine checks the deadline when polling/advancing and immediately before the irreversible `ACTION_SET_TEXT` and Send gesture actions. This prevents a late action after a long tree traversal has already crossed the deadline.
- This change does **not** move accessibility-tree traversal off the main thread and does not establish that traversal caused the earlier 34-second observation. Further profiling is required before claiming that cause is fixed.
- The wake-up attempt is consumed only when `dispatchGesture()` returns accepted. A rejected dispatch leaves it available and is rate-limited by a 750 ms retry delay until the existing composer-discovery deadline.
- The watchdog executor is shut down when the accessibility service is destroyed.

## Safety boundary for future ChatGPT sending

The diagnostic context scan is not yet a functional pre-flight gate in a ChatGPT destination state machine. Before any future ChatGPT `ACTION_SET_TEXT`, the destination adapter must perform a fresh bounded scan of the active ChatGPT window and abort with `FAILED_CONTEXT_LIMIT` if any known context-limit indicator is found. It must also positively identify one unique visible, enabled, editable, non-read-only composer. A missing, ambiguous, or truncated scan must fail closed. The check must run immediately before injection, not only when the diagnostic dump is captured.

## Privacy notes

- General structural tree dumps omit `AccessibilityNodeInfo.text` and redact arbitrary content descriptions.
- The context scanner reads node text transiently only to compare against the three fixed indicator phrases. Arbitrary text is not retained or emitted.
- The explicit last-message diagnostic actions can include private conversation text from selected message subtrees.
- The DeepSeek extraction prototype reads the selected message text into process memory and exposes it through the app's copy action.
- Review copied or saved dumps before sharing them.

## Validation status

CI success verifies compilation and artifact upload only. It does not prove the diagnostic capture works on a physical device, that the detected ChatGPT package is correct on a given device, or that any message reached a backend. The ChatGPT tree and context-limit capture paths still require device validation.
