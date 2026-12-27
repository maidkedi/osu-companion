package com.osuchat.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.osuchat.app.data.irc.BanchoIrcClient
import com.osuchat.app.domain.repository.ChatRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

@AndroidEntryPoint
class NotificationActionReceiver : BroadcastReceiver() {

    @Inject
    lateinit var chatRepository: ChatRepository

    @Inject
    lateinit var banchoIrcClient: BanchoIrcClient

    @Inject
    lateinit var notificationManager: ChatNotificationManager

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_DISMISS_CHANNEL_NOTIFICATION -> {
                val channelId = intent.getStringExtra(EXTRA_CHANNEL_ID) ?: return
                notificationManager.onChannelNotificationDismissed(channelId)
            }
            ACTION_DISCONNECT_NOTIFICATION -> {
                val appContext = context.applicationContext
                banchoIrcClient.disconnectExplicitly()
                ChatConnectionService.stop(appContext)
                val pendingResult = goAsync()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                scope.launch {
                    try {
                        withTimeoutOrNull(5_000L) {
                            runCatching { chatRepository.disconnectExplicitly() }
                        }
                        appContext.sendBroadcast(
                            Intent(ChatConnectionService.ACTION_APP_SHUTDOWN).apply {
                                setPackage(appContext.packageName)
                            }
                        )
                    } finally {
                        pendingResult.finish()
                        scope.cancel()
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_DISCONNECT_NOTIFICATION = "com.osuchat.app.ACTION_DISCONNECT_NOTIFICATION"
        const val ACTION_DISMISS_CHANNEL_NOTIFICATION = "com.osuchat.app.ACTION_DISMISS_CHANNEL_NOTIFICATION"
        const val EXTRA_CHANNEL_ID = "extra_channel_id"
    }
}
