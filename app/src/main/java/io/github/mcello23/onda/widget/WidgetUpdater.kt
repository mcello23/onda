package io.github.mcello23.onda.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import io.github.mcello23.onda.R
import io.github.mcello23.onda.playback.ArtworkProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object WidgetUpdater {
    private const val PREFS = "onda_widget"
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var cachedArtUri: String? = null

    @Volatile
    private var cachedArtBitmap: Bitmap? = null

    data class Snapshot(
        val title: String,
        val subtitle: String,
        val isPlaying: Boolean,
        val currentStationUuid: String?,
        val artUri: String?,
    )

    @Volatile
    private var lastPushedSnapshot: Snapshot? = null

    fun trimMemory() {
        cachedArtUri = null
        cachedArtBitmap = null
    }

    fun readSnapshot(context: Context): Snapshot {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Snapshot(
            title = prefs.getString("title", null) ?: context.getString(R.string.widget_idle_title),
            subtitle = prefs.getString("subtitle", null) ?: context.getString(R.string.widget_idle_subtitle),
            isPlaying = prefs.getBoolean("playing", false),
            currentStationUuid = prefs.getString("currentUuid", null),
            artUri = prefs.getString("artUri", null),
        )
    }

    private fun activeWidgetIds(context: Context): Pair<IntArray, IntArray> {
        val manager = AppWidgetManager.getInstance(context)
        val favIds = runCatching {
            manager.getAppWidgetIds(ComponentName(context, OndaWidgetProvider::class.java))
        }.getOrDefault(IntArray(0))
        val compactIds = runCatching {
            manager.getAppWidgetIds(ComponentName(context, OndaCompactWidgetProvider::class.java))
        }.getOrDefault(IntArray(0))
        return favIds to compactIds
    }

    fun updateAll(
        context: Context,
        title: String,
        subtitle: String,
        isPlaying: Boolean,
        currentStationUuid: String?,
        artUri: Uri?,
        refreshFavoritesGrid: Boolean = false,
    ) {
        val app = context.applicationContext
        val (favIds, compactIds) = activeWidgetIds(app)
        if (favIds.isEmpty() && compactIds.isEmpty()) return

        val nextSnap = Snapshot(
            title = title,
            subtitle = subtitle,
            isPlaying = isPlaying,
            currentStationUuid = currentStationUuid,
            artUri = artUri?.toString(),
        )
        if (!refreshFavoritesGrid && nextSnap == lastPushedSnapshot) return
        lastPushedSnapshot = nextSnap

        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("title", nextSnap.title)
            .putString("subtitle", nextSnap.subtitle)
            .putBoolean("playing", nextSnap.isPlaying)
            .putString("currentUuid", nextSnap.currentStationUuid)
            .putString("artUri", nextSnap.artUri)
            .apply()

        pushToLaunchers(app, refreshFavoritesGrid, favIds, compactIds)
    }

    fun notifyFavoritesChanged(context: Context) {
        val app = context.applicationContext
        pushToLaunchers(app, refreshFavoritesGrid = true)
    }

    fun pushToLaunchers(
        context: Context,
        refreshFavoritesGrid: Boolean = false,
        knownFavIds: IntArray? = null,
        knownCompactIds: IntArray? = null,
    ) {
        val app = context.applicationContext
        val (favIds, compactIds) = if (knownFavIds != null && knownCompactIds != null) {
            knownFavIds to knownCompactIds
        } else {
            activeWidgetIds(app)
        }
        if (favIds.isEmpty() && compactIds.isEmpty()) return

        val manager = AppWidgetManager.getInstance(app)
        io.launch {
            val snap = readSnapshot(app)
            val uriStr = snap.artUri
            val artBitmap = when {
                uriStr.isNullOrBlank() -> null
                uriStr == cachedArtUri && cachedArtBitmap?.isRecycled == false -> cachedArtBitmap
                else -> ArtworkProvider.loadWidgetBitmap(app, Uri.parse(uriStr), sizePx = 128, cornerPx = 28f)?.also {
                    cachedArtUri = uriStr
                    cachedArtBitmap = it
                }
            }
            if (favIds.isNotEmpty()) {
                favIds.forEach { id ->
                    manager.updateAppWidget(id, OndaWidgetProvider.buildViews(app, id, snap, artBitmap))
                }
                if (refreshFavoritesGrid) {
                    @Suppress("DEPRECATION")
                    manager.notifyAppWidgetViewDataChanged(favIds, R.id.widget_fav_grid)
                }
            }
            if (compactIds.isNotEmpty()) {
                val views = OndaCompactWidgetProvider.buildViews(app, snap, artBitmap)
                compactIds.forEach { id ->
                    manager.updateAppWidget(id, views)
                }
            }
        }
    }
}
