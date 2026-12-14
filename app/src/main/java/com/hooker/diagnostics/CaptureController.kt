package com.hooker.diagnostics

import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class CaptureController(context: Context) {
    private val app = context.applicationContext
    private val root = File(app.filesDir, "diagnostic-center/sessions")

    fun start(unredactedAuthorized: Boolean): CaptureSession = synchronized(LOCK) {
        val existing = currentSession()
        require(existing == null || existing.state == SessionState.STOPPED) { "A capture session is already active." }
        val session = CaptureSession(UUID.randomUUID().toString(), System.currentTimeMillis(),
            SystemClock.elapsedRealtime(), SessionState.RECORDING, unredactedAuthorized,
            0, 0, false, emptyList(), emptyList())
        val dir = sessionDirectory(app, session.id)
        check(dir.mkdirs() || dir.isDirectory) { "Could not create session storage." }
        writeJson(File(dir, "session.json"), session.json())
        writeJson(File(dir, "device.json"), DeviceCollector.collect(app))
        writeJson(File(dir, "windows.json"), JSONObject().put("classification", "UNKNOWN")
            .put("reason", "No accessibility window observation has been collected yet."))
        writeJson(File(dir, "evidence-analysis.json"), JSONObject().put("observations", org.json.JSONArray()))
        writeJson(File(dir, "reliability-report.json"), JSONObject().put("captureIncomplete", false))
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(ACTIVE_ID, session.id).apply()
        session
    }

    fun pause(): CaptureSession = changeState(SessionState.PAUSED)
    fun resume(): CaptureSession = changeState(SessionState.RECORDING)
    fun stop(): CaptureSession = changeState(SessionState.STOPPED)

    fun currentSession(): CaptureSession? = synchronized(LOCK) {
        val id = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(ACTIVE_ID, null) ?: return@synchronized null
        readSession(id)
    }

    fun listSessions(): List<CaptureSession> = synchronized(LOCK) {
        root.listFiles()?.filter { it.isDirectory }?.mapNotNull { readSession(it.name) }
            ?.sortedByDescending { it.createdAtEpochMs } ?: emptyList()
    }

    fun advanceSequence(next: Long) = update { it.copy(nextSequence = next) }
    fun noteDroppedEvent(reason: String) = update {
        it.copy(droppedEvents = it.droppedEvents + 1, incomplete = true,
            truncationReasons = (it.truncationReasons + reason).distinct())
    }
    fun noteTruncation(reason: String) = update {
        it.copy(incomplete = true, truncationReasons = (it.truncationReasons + reason).distinct())
    }
    fun noteError(error: String) = update { it.copy(incomplete = true, errors = it.errors + error) }

    private fun changeState(state: SessionState): CaptureSession = synchronized(LOCK) {
        val current = currentSession() ?: error("No capture session exists.")
        require(current.state != SessionState.STOPPED) { "Stopped sessions are immutable." }
        val changed = current.copy(state = state)
        writeJson(File(sessionDirectory(app, current.id), "session.json"), changed.json())
        changed
    }

    private fun update(transform: (CaptureSession) -> CaptureSession) = synchronized(LOCK) {
        val current = currentSession() ?: return@synchronized
        val changed = transform(current)
        writeJson(File(sessionDirectory(app, current.id), "session.json"), changed.json())
    }

    private fun readSession(id: String): CaptureSession? = runCatching {
        val json = File(sessionDirectory(app, id), "session.json").readText().let(::JSONObject)
        CaptureSession(json.getString("sessionId"), json.getLong("createdAtEpochMs"),
            json.getLong("createdAtElapsedMs"), SessionState.valueOf(json.getString("state")),
            json.optBoolean("unredactedAuthorized"), json.optLong("nextSequence"),
            json.optLong("droppedEvents"), json.optBoolean("captureIncomplete"),
            json.getJSONArray("truncationReasons").let { a -> (0 until a.length()).map(a::getString) },
            json.getJSONArray("errors").let { a -> (0 until a.length()).map(a::getString) })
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
        private val LOCK = Any()
        fun sessionDirectory(context: Context, id: String) =
            File(File(context.applicationContext.filesDir, "diagnostic-center/sessions"), id)
    }
}
