# Hooker

Hooker is currently a **read-only accessibility diagnostics app**. Functional message extraction, insertion, sending, HTTP communication, and automated loops are removed from this diagnostic build.

## HOOKER-DIAG-001

### What it does

- Checks whether the known ChatGPT and Gemini Android package IDs are visible/installed at runtime.
- Lets the user arm one manual accessibility-tree capture.
- Captures one target-app accessibility tree after the user switches from Hooker to that app.
- Logs structural metadata only: class, resource ID, safe content-description labels, edit/click/scroll/visibility flags, screen bounds, and child count.
- Never logs node text. Content descriptions are emitted only when they match a conservative allowlist; all other descriptions are redacted.
- Caps a dump at 3,000 nodes and 40 levels to prevent runaway logging.

### Important interaction detail

Android cannot keep Hooker's ordinary activity in the foreground while the user taps a button inside another app. Therefore the diagnostic flow is intentionally two-step:

1. Open Hooker and enable its Accessibility Service in Android Accessibility settings.
2. Return to Hooker and tap **Arm Dump Tree**.
3. Switch to ChatGPT or Gemini. Hooker captures one tree on the next qualifying accessibility event from that target app.
4. Repeat the arm-and-switch sequence for the other app.

No overlay, click automation, text insertion, app launching, or message submission is used.

### Package checks

The build checks these package IDs at runtime:

- ChatGPT: `com.openai.chatgpt`
- Gemini: `com.google.android.apps.bard`

The second identifier is retained only as a candidate for runtime verification, not treated as proof that Gemini is installed. If it is not visible/installed, the UI reports that fact. The installed package must be established from the tablet's runtime result before writing app-specific selectors.

### Reading Logcat

With the tablet connected to a computer with Android Platform Tools:

```bash
adb logcat -c
adb logcat -s Hooker:I HookerTree:I
```

Arm a dump and switch to the target app. Look for `DUMP_BEGIN` and `DUMP_END` markers. Save each app's output separately.

Do not publish unredacted logs publicly. Although message text is not logged, package metadata and UI structure can still reveal application details.

### Current verification status

Repository changes have been pushed, but this environment has not run an Android Gradle build or tested the service on a physical tablet. Do not treat the diagnostic build as compile-verified or device-verified until those checks are completed.
