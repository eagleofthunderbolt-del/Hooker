# Hooker

Hooker is currently a **read-only accessibility diagnostics app**. Functional message extraction, insertion, sending, HTTP communication, and automated loops are not implemented or authorized in this diagnostic build.

## HOOKER-DIAG-003

### What it does

- Discovers launchable apps only when their package IDs exactly match the official ChatGPT (`com.openai.chatgpt`) or DeepSeek (`com.deepseek.chat`) allowlist.
- Lets the user arm one manual accessibility-tree capture.
- Enumerates Android interactive windows after a qualifying ChatGPT or DeepSeek window event; it does not rely on `rootInActiveWindow`.
- Acquires each enumerated window root once per attempt. Package identity validation and tree dumping use that same acquired root object, which is recycled exactly once in a `finally` path.
- Excludes a window only after its acquired root reports a package outside the exact allowlist. Null roots, throwing root access, and missing/throwing package identity remain UNKNOWN and prevent a negative ChatGPT observation.
- Treats each qualifying target event as an independent snapshot. No pane data is carried across attempts. Captured target-window count is separate from semantic pane qualification: every pane role remains UNKNOWN and the qualified-pane count remains zero because generic Android accessibility metadata cannot prove that a window is a substantive app pane. No two-pane completion claim is emitted.
- Retries unavailable, unknown-identity, and target-event/non-target-snapshot mismatches for up to five qualifying target events. After exhaustion, a final-attempt validated pane may be retained as explicitly PARTIAL; with no validated target pane, output is cleared and capture fails.
- Disarms and reports a terminal failure if tree dumping fails without a usable pane, the service is interrupted while armed, or the service is destroyed while armed.
- Filters the tree to nodes that are editable, clickable, scrollable, have a resource ID, or have a nonblank content description.
- Preserves ancestors of matching nodes so the retained controls remain in their UI context.
- Includes structural metadata such as class, resource ID, allowlisted/redacted content description, edit/click/scroll/visibility flags, screen bounds, and child count.
- Never accesses `AccessibilityNodeInfo.text`. Content descriptions are emitted only when they match a conservative allowlist; all other descriptions are redacted.
- Caps traversal at 3,000 visited nodes and depth 40 (root depth zero). Structured per-tree results distinguish COMPLETE, TRUNCATED (with independent NODE_LIMIT and DEPTH_LIMIT reasons), and FAILED. Window coverage and tree traversal coverage remain separate.

### Capture and export workflow

1. Open Hooker and enable its Accessibility Service in Android Accessibility settings.
2. Return to Hooker and tap **Arm Dump Tree**.
3. Switch to ChatGPT or DeepSeek. Hooker records the triggering event identity and enumerates the returned default-display window snapshot. Each root is acquired once and used for both package identity and dumping. The output reports exact ChatGPT/DeepSeek/known-non-target/unknown identities and tri-state ChatGPT presence. An empty, unavailable, failed, or partly unidentified snapshot cannot prove ChatGPT absence. Captured target windows are reported with pane role UNKNOWN; no two-pane completion claim is made.
4. Return to Hooker.
5. Tap **Copy Dump** to copy the captured diagnostic text, or **Save Dump to File** to write `dump.txt` under the app-specific external files directory (falling back to internal app storage).

No storage permission, FileProvider, Share action, overlay, click automation, text insertion, app launching, or message submission is used. The captured dump remains in process memory until another capture is armed or the process exits.

### Package checks

Hooker queries launchable apps and accepts only the exact package IDs `com.openai.chatgpt` and `com.deepseek.chat`. Display labels are not used for target identity. Distribution variants or regional package IDs outside this allowlist are intentionally not accepted.

### Privacy

Raw chat text is never read or included in the dump. Content descriptions can contain user or conversation information, so only exact allowlisted labels are shown; other descriptions are redacted. Treat exported diagnostic files as potentially sensitive because package metadata and UI structure may still reveal application details. Review them before sharing.

### Current verification status

A successful CI build verifies compilation and unit tests, not physical-device behavior. The capture, filtering, interruption/reconnection behavior, clipboard, and file-save workflow still requires validation on the target tablet. In particular, semantic pane identity, split-screen/background behavior, and end-to-end capture have not been verified.
