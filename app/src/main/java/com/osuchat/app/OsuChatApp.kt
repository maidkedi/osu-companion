package com.osuchat.app

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.osuchat.app.data.local.OsuChatDatabase
import com.osuchat.app.domain.repository.ChatRepository
import com.osuchat.app.service.BeatmapAudioPlayer
import com.osuchat.app.util.RosuPpEngine
import com.osuchat.app.widget.BanchoStatsWidget
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class OsuChatApp : Application(), DefaultLifecycleObserver {

    @Inject
    lateinit var chatRepository: Lazy<ChatRepository>

    @Inject
    lateinit var rosuPpEngine: Lazy<RosuPpEngine>

    @Inject
    lateinit var beatmapAudioPlayer: Lazy<BeatmapAudioPlayer>

    @Inject
    lateinit var database: Lazy<OsuChatDatabase>

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super<Application>.onCreate()
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        appScope.launch {
            BanchoStatsWidget.schedulePeriodicUpdates(this@OsuChatApp)
            runThrottledDatabaseMaintenance()
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        chatRepository.get().setAppInForeground(true)
    }

    override fun onStop(owner: LifecycleOwner) {
        chatRepository.get().setAppInForeground(false)
        beatmapAudioPlayer.get().stop()
        rosuPpEngine.get().destroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            rosuPpEngine.get().destroy()
        }
    }

    override fun onTerminate() {
        rosuPpEngine.get().destroy()
        beatmapAudioPlayer.get().release()
        super.onTerminate()
    }

    private suspend fun runThrottledDatabaseMaintenance() {
        val prefs = getSharedPreferences(MAINTENANCE_PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val lastRun = prefs.getLong(KEY_LAST_DB_PRUNE_AT, 0L)
        if (now - lastRun < DB_PRUNE_INTERVAL_MS) return

        runCatching {
            val db = database.get()
            db.messageDao().pruneOldUnbookmarkedMessages(now - MESSAGE_RETENTION_MS)
            db.messageDao().pruneExcessUnbookmarkedMessages(MAX_STORED_MESSAGES)
            db.beatmapCacheDao().pruneOlderThan(now - CACHE_RETENTION_MS)
            db.beatmapCacheDao().pruneExcess(MAX_CACHED_BEATMAPS)
            db.playerProfileCacheDao().pruneOlderThan(now - CACHE_RETENTION_MS)
            db.playerProfileCacheDao().pruneExcess(MAX_CACHED_PROFILES)
            prefs.edit().putLong(KEY_LAST_DB_PRUNE_AT, now).apply()
        }
    }

    companion object {
        private const val MAINTENANCE_PREFS = "osu_chat_maintenance"
        private const val KEY_LAST_DB_PRUNE_AT = "last_db_prune_at"
        private const val DB_PRUNE_INTERVAL_MS = 24L * 60L * 60L * 1000L
        private const val MESSAGE_RETENTION_MS = 90L * 24L * 60L * 60L * 1000L
        private const val CACHE_RETENTION_MS = 30L * 24L * 60L * 60L * 1000L
        private const val MAX_STORED_MESSAGES = 50_000
        private const val MAX_CACHED_BEATMAPS = 500
        private const val MAX_CACHED_PROFILES = 500
    }
}
