# Hooker

Hooker is currently a **read-only accessibility diagnostics app**. Functional message extraction, insertion, sending, HTTP communication, and automated loops are not implemented or authorized in this diagnostic build.

## HOOKER-DIAG-003

### What it does

- Discovers launchable apps only when their package IDs exactly match the official ChatGPT (`com.openai.chatgpt`) or DeepSeek (`com.deepseek.chat`) allowlist.
- Lets the user arm one manual accessibility-tree capture.
- Captures one target-app accessibility tree after switching from Hooker to that app and receiving a qualifying window-state or window-content event.
- Requires the event package and active-root package to match exactly and belong to the allowlist.
- Retries unavailable or mismatched roots for up to five qualifying target-app events; the capture remains armed while retries remain.
- Disarms and reports a terminal failure if root validation exhausts its retry limit, tree capture fails, the service is interrupted while armed, or the service is destroyed while armed.
- Filters the tree to nodes that are editable, clickable, scrollable, have a resource ID, or have a nonblank content description.
- Preserves ancestors of matching nodes so the retained controls remain in their UI context.
- Includes structural metadata such as class, resource ID, allowlisted/redacted content description, edit/click/scroll/visibility flags, screen bounds, and child count.
- Never accesses `AccessibilityNodeInfo.text`. Content descriptions are emitted only when they match a conservative allowlist; all other descriptions are redacted.
- Caps traversal at 3,000 visited nodes and 40 levels. The dump reports whether traversal was truncated.

### Capture and export workflow

1. Open Hooker and enable its Accessibility Service in Android Accessibility settings.
2. Return to Hooker and tap **Arm Dump Tree**.
3. Switch to ChatGPT or DeepSeek. Hooker captures one tree on the next qualifying accessibility event from that target app, provided its active root passes package validation.
4. Return to Hooker.
5. Tap **Copy Dump** to copy the captured diagnostic text, or **Save Dump to File** to write `dump.txt` under the app-specific external files directory (falling back to internal app storage).

No storage permission, FileProvider, Share action, overlay, click automation, text insertion, app launching, or message submission is used. The captured dump remains in process memory until another capture is armed or the process exits.

### Package checks

Hooker queries launchable apps and accepts only the exact package IDs `com.openai.chatgpt` and `com.deepseek.chat`. Display labels are not used for target identity. Distribution variants or regional package IDs outside this allowlist are intentionally not accepted.

### Privacy

Raw chat text is never read or included in the dump. Content descriptions can contain user or conversation information, so only exact allowlisted labels are shown; other descriptions are redacted. Treat exported diagnostic files as potentially sensitive because package metadata and UI structure may still reveal application details. Review them before sharing.

### Current verification status

A successful CI build verifies compilation and unit tests, not physical-device behavior. The capture, filtering, interruption/reconnection behavior, clipboard, and file-save workflow still requires validation on the target tablet. In particular, split-screen/background behavior and end-to-end capture have not been verified.
