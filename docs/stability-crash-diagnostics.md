# Stability and crash diagnostics

## Crash reports

Hooker installs its uncaught-exception recorder from `HookerApplication`. When the process crashes, it attempts to persist the exception class, thread name, timestamp, and bounded stack frames under the app's private files directory. It deliberately omits exception messages and application content. The previous Android uncaught-exception handler is invoked afterward.

After reopening Hooker, use **Copy Diagnostics** to copy the previous crash report together with the redacted accessibility diagnostic journal and the current workflow phase. Review the clipboard contents before sharing them. Diagnostic metadata can still be sensitive.

A crash that occurred before this version was installed cannot be reconstructed. For a repeat crash, copy diagnostics after restarting the app.

## Opening target AI applications

**Open source AI** and **Open destination AI** launch the currently selected installed endpoint independently. They do not start a transfer or submit a message. A missing/disabled target app is reported in the status panel.

The workflow's existing app-specific acquisition gate remains fail-closed. A successful app launch does not prove that Hooker has identified the latest complete assistant response, nor does it prove message delivery. No blind coordinate taps or automatic duplicate Send attempts are introduced.

## Callback and recorder hardening

- Active accessibility-window retrieval is guarded because Android may revoke the active window during service transitions.
- Accessibility node references acquired by the workflow callback are recycled on both traversal and early-exit paths.
- Activity actions that touch clipboard, local storage, or the document chooser report failures instead of allowing ordinary exceptions to escape the UI callback.
- Diagnostic retention is reported as unknown when the JSONL file cannot be read or has incomplete framing; unreadable data is not described as complete.
