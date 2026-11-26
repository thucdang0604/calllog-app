package com.example.call_log_manager

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager

class PhoneStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val stateStr = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return

        val state = when (stateStr) {
            TelephonyManager.EXTRA_STATE_RINGING -> TelephonyManager.CALL_STATE_RINGING
            TelephonyManager.EXTRA_STATE_OFFHOOK -> TelephonyManager.CALL_STATE_OFFHOOK
            TelephonyManager.EXTRA_STATE_IDLE -> TelephonyManager.CALL_STATE_IDLE
            else -> return
        }

        onCallStateChanged(context.applicationContext, state)
    }

    companion object {
        private const val PREFS_NAME = "floating_window_state"
        private const val KEY_OFFHOOK_AT_MS = "phone_state_offhook_at_ms"
        private const val MAX_OFFHOOK_AGE_MS = 4L * 60L * 60L * 1000L
        private const val SYNC_DEBOUNCE_MS = 2000L

        private val stateLock = Any()
        private var currentState: Int = TelephonyManager.CALL_STATE_IDLE
        private var lastPostCallSyncScheduledAtMs: Long = 0L

        @JvmStatic
        fun onCallStateChanged(context: Context, state: Int) {
            val appContext = context.applicationContext
            val shouldScheduleSync = synchronized(stateLock) {
                val now = System.currentTimeMillis()
                val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                when (state) {
                    TelephonyManager.CALL_STATE_RINGING -> {
                        if (currentState != TelephonyManager.CALL_STATE_OFFHOOK) {
                            currentState = TelephonyManager.CALL_STATE_RINGING
                        }
                        false
                    }

                    TelephonyManager.CALL_STATE_OFFHOOK -> {
                        currentState = TelephonyManager.CALL_STATE_OFFHOOK
                        prefs.edit().putLong(KEY_OFFHOOK_AT_MS, now).apply()
                        false
                    }

                    TelephonyManager.CALL_STATE_IDLE -> {
                        val persistedOffhookAt = prefs.getLong(KEY_OFFHOOK_AT_MS, 0L)
                        val persistedValid = persistedOffhookAt > 0L &&
                            (now - persistedOffhookAt) in 0L..MAX_OFFHOOK_AGE_MS
                        val wasOffhook = currentState == TelephonyManager.CALL_STATE_OFFHOOK || persistedValid
                        currentState = TelephonyManager.CALL_STATE_IDLE
                        if (persistedOffhookAt != 0L) {
                            prefs.edit().remove(KEY_OFFHOOK_AT_MS).apply()
                        }
                        if (wasOffhook && (now - lastPostCallSyncScheduledAtMs) >= SYNC_DEBOUNCE_MS) {
                            lastPostCallSyncScheduledAtMs = now
                            true
                        } else {
                            false
                        }
                    }

                    else -> false
                }
            }

            if (shouldScheduleSync) {
                SystemCallRecordingSync.schedulePostCallSync(appContext)
            }
        }
    }
}
