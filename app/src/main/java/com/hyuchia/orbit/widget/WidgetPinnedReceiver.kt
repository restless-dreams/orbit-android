package com.hyuchia.orbit.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import com.hyuchia.orbit.Logs
import com.hyuchia.orbit.OrbitApplication
import com.hyuchia.orbit.container
import com.hyuchia.orbit.data.MapSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The map a widget put on the home screen from a map's menu shows. */
private const val EXTRA_WIDGET_MAP = "widget_map"

/** Whether the launcher can put a widget on the home screen when asked, rather than only from its own list of widgets. */
fun canPinMapWidget(context: Context): Boolean =
    AppWidgetManager.getInstance(context).isRequestPinAppWidgetSupported

/**
 * Asks the launcher to put a widget showing `map` on the home screen. The
 * launcher shows the widget as it will look and lets the person decide; once
 * it's placed, [WidgetPinnedReceiver] tells it which map to show.
 */
suspend fun pinMapWidget(context: Context, map: MapSummary): Boolean {
    val placed = Intent(context, WidgetPinnedReceiver::class.java).putExtra(EXTRA_WIDGET_MAP, map.id)
    // Mutable, so the launcher can add the new widget's id to it.
    val callback = PendingIntent.getBroadcast(
        context,
        map.id.hashCode(),
        placed,
        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    return GlanceAppWidgetManager(context).requestPinGlanceAppWidget(
        receiver = MapWidgetReceiver::class.java,
        preview = mapWidgetPreview(context, map),
        previewSize = MapWidgetPreviewSize,
        successCallback = callback,
    )
}

/** Hears from the launcher once a widget asked for by [pinMapWidget] is on the home screen, and gives it its map. */
class WidgetPinnedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val mapId = intent.getStringExtra(EXTRA_WIDGET_MAP)

        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID || mapId == null) {
            return
        }

        val pending = goAsync()

        context.container.applicationScope.launch {
            try {
                showOnWidget(context, appWidgetId, mapId)
            } finally {
                pending.finish()
            }
        }
    }
}

/** What giving a widget its map came to ([giveWidgetItsMap]). */
internal enum class WidgetGiven {
    /** It shows the map. */
    Shown,

    /** It keeps the map, but couldn't be drawn with it yet: it's drawn again, as the widgets are after a drawing that failed. */
    Kept,

    /** It couldn't keep the map, as when the device's storage is full: it shows what it did, never a private map it wasn't given. */
    NotKept,
}

/**
 * Gives a widget its map with `keep`, then draws it with `draw`: as its
 * settings do once a map is chosen, and as one put on the home screen from
 * a map's menu is told. A step that fails is logged, never thrown, as the
 * widgets' other drawings are ([updateMapWidgets]): it's what this says.
 */
internal suspend fun giveWidgetItsMap(keep: suspend () -> Unit, draw: suspend () -> Unit): WidgetGiven {
    try {
        keep()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failed: Exception) {
        Logs.warn("Widgets", "Couldn't keep the map a widget shows", failed)
        return WidgetGiven.NotKept
    }

    return if (updateMapWidgets(draw)) WidgetGiven.Shown else WidgetGiven.Kept
}

/** Gives the widget `appWidgetId` map `mapId` to show ([giveWidgetItsMap]); one that couldn't be drawn with it is drawn again until it is. */
internal suspend fun showOnWidget(context: Context, appWidgetId: Int, mapId: String): WidgetGiven {
    val widgets = GlanceAppWidgetManager(context)

    val given = giveWidgetItsMap(
        keep = { updateAppWidgetState(context, widgets.getGlanceIdBy(appWidgetId)) { it[WidgetMapKey] = mapId } },
        draw = { MapWidget().update(context, widgets.getGlanceIdBy(appWidgetId)) },
    )

    if (given == WidgetGiven.Kept) {
        (context.applicationContext as OrbitApplication).redrawWidgets()
    }

    return given
}
