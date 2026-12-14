package com.hooker.diagnostics

import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.UUID

class CaptureController(context: Context) {
    private val app = context.applicationContext
    private val root = File(app.filesDir, "diagnostic-center/sessions")

    fun start(unredactedAuthorized: Boolean): CaptureSession = synchronized(DiagnosticStorage.LOCK) {
        val existing = currentSession()
        require(existing == null || existing.state == SessionState.STOPPED || existing.state == SessionState.LIMIT_REACHED) { "A capture session is already active." }
        val session = CaptureSession(UUID.randomUUID().toString(), System.currentTimeMillis(),
            SystemClock.elapsedRealtime(), SessionState.RECORDING, unredactedAuthorized,
            0, 0, false, emptyList(), emptyList(),
            listOf("${System.currentTimeMillis()}|${SystemClock.elapsedRealtime()}|RECORDING"), emptyList(), 0)
        val dir = sessionDirectory(app, session.id)
        check(dir.mkdirs() || dir.isDirectory) { "Could not create session storage." }
        writeJson(File(dir, "session.json"), session.json())
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(ACTIVE_ID, session.id).apply()
        try {
            writeJson(File(dir, "device.json"), DeviceCollector.collect(app))
            writeJson(File(dir, "windows.json"), JSONObject().put("classification", "UNKNOWN")
                .put("reason", "No accessibility window observation has been collected yet."))
            File(dir, "events.jsonl").writeText("", Charsets.UTF_8)
            writeJson(File(dir, "evidence-analysis.json"), JSONObject().put("observations", org.json.JSONArray()))
            writeJson(File(dir, "reliability-report.json"), JSONObject().put("captureIncomplete", false))
        } catch (error: Exception) {
            noteError("Session initialization failed: ${error.javaClass.simpleName}: ${error.message.orEmpty()}")
        }
        currentSession() ?: session
    }

    fun pause() = changeState(SessionState.PAUSED)
    fun resume() = changeState(SessionState.RECORDING)
    fun stop() = changeState(SessionState.STOPPED)

    fun currentSession(): CaptureSession? = synchronized(DiagnosticStorage.LOCK) {
        val id = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(ACTIVE_ID, null) ?: return@synchronized null
        readSession(id)
    }

    fun listSessions(): List<CaptureSession> = synchronized(DiagnosticStorage.LOCK) {
        root.listFiles()?.filter { it.isDirectory }?.mapNotNull { readSession(it.name) }
            ?.sortedByDescending { it.createdAtEpochMs } ?: emptyList()
    }

    fun canStoreSnapshot(snapshotBytes: Long): Boolean = synchronized(DiagnosticStorage.LOCK) {
        val session = currentSession() ?: return@synchronized false
        val dir = sessionDirectory(app, session.id)
        val totalBytes = dir.walkTopDown().filter { it.isFile && it.name != "events.jsonl" }.sumOf { it.length() }
        if (snapshotBytes > MAX_SNAPSHOT_BYTES || totalBytes + snapshotBytes + MAX_EVENT_BYTES + DROPPED_DETAIL_RESERVE_BYTES > MAX_SESSION_BYTES) {
            noteTruncation("Snapshot retention limit reached; hierarchy snapshot omitted while event journal continues.")
            return@synchronized false
        }
        true
    }

    fun canCaptureNext(captureId: String, eventTimeUptimeMs: Long): Boolean = synchronized(DiagnosticStorage.LOCK) {
        val session = currentSession() ?: return@synchronized false
        if (!SessionAccessPolicy.canCapture(session.state)) return@synchronized false
        val dir = sessionDirectory(app, session.id)
        val events = File(dir, "events.jsonl")
        if (events.length() >= MAX_EVENT_BYTES) {
            noteDroppedEvent("events.jsonl reached its 8 MiB retention limit", captureId, eventTimeUptimeMs, terminal = true)
            return@synchronized false
        }
        true
    }

    fun noteDroppedEvent(reason: String, captureId: String, eventTimeUptimeMs: Long, terminal: Boolean = false) = update {
        val detail = JSONObject().put("attemptedSequence", it.nextSequence)
            .put("captureId", captureId).put("eventTimeUptimeMs", eventTimeUptimeMs)
            .put("capturedAtEpochMs", System.currentTimeMillis()).put("reason", reason)
            .put("classification", "OBSERVED").toString()
        val all = it.droppedEventDetails + detail
        it.copy(state = if (terminal) SessionState.LIMIT_REACHED else it.state,
            stateHistory = if (terminal) it.stateHistory + "${System.currentTimeMillis()}|${SystemClock.elapsedRealtime()}|LIMIT_REACHED" else it.stateHistory,
            droppedEvents = it.droppedEvents + 1, incomplete = true,
            truncationReasons = (it.truncationReasons + reason).distinct(),
            droppedEventDetails = all.takeLast(MAX_DROPPED_DETAILS),
            droppedDetailsOmitted = it.droppedDetailsOmitted + (all.size - MAX_DROPPED_DETAILS).coerceAtLeast(0))
    }
    fun noteTruncation(reason: String) = update {
        it.copy(incomplete = true, truncationReasons = (it.truncationReasons + reason).distinct())
    }
    fun noteError(error: String) = update { it.copy(incomplete = true, errors = it.errors + error) }

    fun clearSession(sessionId: String) = synchronized(DiagnosticStorage.LOCK) {
        val session = readSession(sessionId) ?: return@synchronized false
        require(SessionAccessPolicy.canClear(session.state)) { "Only terminal sessions can be cleared." }
        val dir = sessionDirectory(app, sessionId)
        check(dir.deleteRecursively()) { "Could not delete stopped session storage." }
        val activeId = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(ACTIVE_ID, null)
        if (activeId == sessionId) app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(ACTIVE_ID).apply()
        true
    }

    private fun changeState(state: SessionState): CaptureSession = synchronized(DiagnosticStorage.LOCK) {
        val current = currentSession() ?: error("No capture session exists.")
        val next = when (state) {
            SessionState.PAUSED -> SessionLifecycle.pause(current.state)
            SessionState.RECORDING -> SessionLifecycle.resume(current.state)
            SessionState.STOPPED -> SessionLifecycle.stop(current.state)
            SessionState.LIMIT_REACHED -> error("Retention-limited sessions cannot resume or change state.")
        }
        val changed = current.copy(state = next,
            stateHistory = current.stateHistory + "${System.currentTimeMillis()}|${SystemClock.elapsedRealtime()}|$next")
        writeJson(File(sessionDirectory(app, current.id), "session.json"), changed.json())
        changed
    }

    private fun update(transform: (CaptureSession) -> CaptureSession) = synchronized(DiagnosticStorage.LOCK) {
        val current = currentSession() ?: return@synchronized
        if (current.state == SessionState.STOPPED || current.state == SessionState.LIMIT_REACHED) return@synchronized
        val changed = transform(current)
        if (changed != current) writeJson(File(sessionDirectory(app, current.id), "session.json"), changed.json())
    }

    private fun readSession(id: String): CaptureSession? = runCatching {
        val json = File(sessionDirectory(app, id), "session.json").readText().let(::JSONObject)
        val stored = CaptureSession(json.getString("sessionId"), json.getLong("createdAtEpochMs"),
            json.getLong("createdAtElapsedMs"), SessionState.valueOf(json.getString("state")),
            json.optBoolean("unredactedAuthorized"), json.optLong("nextSequence"),
            json.optLong("droppedEvents"), json.optBoolean("captureIncomplete"),
            json.getJSONArray("truncationReasons").let { a -> (0 until a.length()).map(a::getString) },
            json.getJSONArray("errors").let { a -> (0 until a.length()).map(a::getString) },
            json.optJSONArray("stateHistory")?.let { a -> (0 until a.length()).map(a::getString) } ?: emptyList(),
            json.optJSONArray("droppedEventDetails")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).toString() } } ?: emptyList(),
            json.optLong("droppedDetailsOmitted"))
        val eventFile = File(sessionDirectory(app, id), "events.jsonl")
        var recoveredNext = 0L
        var recoveryError: String? = null
        if (eventFile.exists() && eventFile.length() > 0L) {
            try {
                val lastLine = RandomAccessFile(eventFile, "r").use { raf ->
                    var position = raf.length() - 1
                    if (position >= 0) {
                        raf.seek(position)
                        if (raf.readByte().toInt().toChar() == 10.toChar()) position--
                    }
                    while (position >= 0) {
                        raf.seek(position)
                        if (raf.readByte().toInt().toChar() == 10.toChar()) break
                        position--
                    }
                    val start = position + 1
                    val size = (raf.length() - start).coerceAtMost(8L * 1024L * 1024L).toInt()
                    val bytes = ByteArray(size)
                    raf.seek(start)
                    raf.readFully(bytes)
                    String(bytes, Charsets.UTF_8)
                }
                recoveredNext = JSONObject(lastLine).getLong("sequence") + 1
                if (recoveredNext < stored.nextSequence) {
                    recoveryError = "Event journal tail is behind the persisted session sequence."
                }
            } catch (_: Exception) {
                recoveryError = "Event journal tail is malformed; sequence recovery is uncertain."
            }
        }
        if ((!eventFile.exists() || eventFile.length() == 0L) && stored.nextSequence > 0L) {
            recoveryError = "Event journal is empty but persisted session metadata records prior events."
        }
        val recovered = stored.copy(
            nextSequence = maxOf(stored.nextSequence, recoveredNext),
            incomplete = stored.incomplete || recoveryError != null,
            errors = if (recoveryError != null && !stored.errors.contains(recoveryError))
                stored.errors + recoveryError else stored.errors
        )
        recovered
    }.getOrNull()

    private fun writeJson(file: File, json: JSONObject) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(temp).use { it.write(json.toString(2).toByteArray(Charsets.UTF_8)); it.fd.sync() }
        check(temp.renameTo(file)) { "Atomic metadata replacement failed for ${file.name}" }
    }

    companion object {
        private const val PREFS = "diagnostic_center"
        private const val ACTIVE_ID = "active_session_id"
        private const val MAX_EVENT_BYTES = 8L * 1024L * 1024L
        private const val MAX_SESSION_BYTES = 32L * 1024L * 1024L
        private const val MAX_SNAPSHOT_BYTES = 2L * 1024L * 1024L
        private const val DROPPED_DETAIL_RESERVE_BYTES = 64L * 1024L
        private const val MAX_DROPPED_DETAILS = 100
        fun sessionDirectory(context: Context, id: String) =
            SessionDirectoryIdentity.resolve(File(context.applicationContext.filesDir, "diagnostic-center/sessions"), id)
    }
}
