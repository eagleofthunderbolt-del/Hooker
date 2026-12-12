package com.hooker

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast

/**
 * Best-effort extended text Toast. Android owns the actual display duration and
 * may rate-limit repeated Toasts, so this retries the same Toast during a
 * ten-second window rather than claiming an OS-level duration guarantee.
 */
internal object LongToastNotifier {
    private const val DISPLAY_WINDOW_MS = 10_000L
    private const val REPEAT_INTERVAL_MS = 2_500L

    private val handler = Handler(Looper.getMainLooper())
    private var activeToast: Toast? = null
    private var activeRunnable: Runnable? = null

    fun show(context: Context, message: CharSequence) {
        val appContext = context.applicationContext
        if (!handler.post {
            activeRunnable?.let(handler::removeCallbacks)
            activeToast?.cancel()

            val toast = Toast.makeText(appContext, message, Toast.LENGTH_LONG)
            val deadline = SystemClock.elapsedRealtime() + DISPLAY_WINDOW_MS

            val repeat = object : Runnable {
                override fun run() {
                    if (SystemClock.elapsedRealtime() >= deadline) {
                        toast.cancel()
                        if (activeToast === toast) {
                            activeToast = null
                            activeRunnable = null
                        }
                        return
                    }

                    toast.show()
                    val remaining = deadline - SystemClock.elapsedRealtime()
                    if (remaining > 0L &&
                        !handler.postDelayed(this, minOf(REPEAT_INTERVAL_MS, remaining))
                    ) {
                        toast.cancel()
                        if (activeToast === toast) {
                            activeToast = null
                            activeRunnable = null
                        }
                    }
                }
            }

            activeToast = toast
            activeRunnable = repeat
            repeat.run()
        }) {
            DiagnosticLogger.w("Hooker", "Extended Toast could not be scheduled on the main looper")
        }
    }

    fun cancel() {
        val cleanup = Runnable {
            activeRunnable?.let(handler::removeCallbacks)
            activeRunnable = null
            activeToast?.cancel()
            activeToast = null
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            cleanup.run()
        } else if (!handler.post(cleanup)) {
            DiagnosticLogger.w("Hooker", "Extended Toast cancellation could not be scheduled")
        }
    }
}
