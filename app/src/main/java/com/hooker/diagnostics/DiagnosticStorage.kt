package com.hooker.diagnostics

/** Shared process-wide lock serializes callback writes, lifecycle changes, export and cleanup. */
object DiagnosticStorage {
    val LOCK = Any()
}