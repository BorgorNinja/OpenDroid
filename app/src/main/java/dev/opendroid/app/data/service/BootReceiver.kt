package dev.opendroid.app.data.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import dev.opendroid.app.data.settings.SettingsRepository
import dev.opendroid.app.domain.AppMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action !in ACTIONS) return
        val pending = goAsync()
        val scope = CoroutineScope(Dispatchers.IO)
        scope.launch {
            try {
                runCatching {
                    val appContext = context.applicationContext
                    val repo = SettingsRepository(appContext, scope)
                    val loaded = withTimeoutOrNull(3_000) {
                        repo.settings.first { it.mode != AppMode.Demo || it.startOnBoot }
                    }
                    if (loaded?.startOnBoot == true) {
                        ContextCompat.startForegroundService(
                            appContext,
                            Intent(appContext, AgentService::class.java),
                        )
                    }
                }
            } finally {
                runCatching { pending.finish() }
            }
        }
    }

    private companion object {
        val ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
        )
    }
}
