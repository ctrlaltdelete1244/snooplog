package com.greywolf.snooplog.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import com.greywolf.snooplog.Prefs
import com.greywolf.snooplog.capture.Live
import com.greywolf.snooplog.core.Fmt

object TileUpdates {
    fun request(ctx: Context) {
        runCatching { TileService.getUpdater(ctx).requestUpdate(GrabTileService::class.java) }
    }
}

/** Tile target: opens the log screen and grabs right away. */
class GrabActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(this, LogActivity::class.java).putExtra(LogActivity.EXTRA_GRAB, true))
        finish()
    }
}

/** "Grab logs" in one tap from the watch face. */
class GrabTileService : TileService() {
    private fun <T> done(v: T): ListenableFuture<T> = CallbackToFutureAdapter.getFuture { it.set(v); "snooplog-tile" }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = LayoutElementBuilders.Text.Builder()
        .setText(s).setMaxLines(2)
        .setFontStyle(LayoutElementBuilders.FontStyle.Builder().setSize(sp(size)).setColor(argb(color))
            .setWeight(if (bold) LayoutElementBuilders.FONT_WEIGHT_BOLD else LayoutElementBuilders.FONT_WEIGHT_NORMAL).build())
        .build()

    private fun spacer(h: Float) = LayoutElementBuilders.Spacer.Builder().setHeight(dp(h)).build()

    private fun launch(id: String, cls: Class<*>) = ModifiersBuilders.Clickable.Builder().setId(id)
        .setOnClick(ActionBuilders.LaunchAction.Builder().setAndroidActivity(
            ActionBuilders.AndroidActivity.Builder().setPackageName(packageName).setClassName(cls.name).build()).build())
        .build()

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        val prefs = Prefs(this)
        val button = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(92f)).setHeight(dp(92f))
            .setModifiers(ModifiersBuilders.Modifiers.Builder()
                .setClickable(launch("grab", GrabActivity::class.java))
                .setBackground(ModifiersBuilders.Background.Builder().setColor(argb(Kit.ACCENT))
                    .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(46f)).build()).build())
                .build())
            .addContent(LayoutElementBuilders.Column.Builder()
                .addContent(text("Grab", 17f, Kit.ACCENT_INK, bold = true))
                .addContent(text("${prefs.grabLines} lines", 11f, 0xCC04150B.toInt()))
                .build())
            .build()
        val status = when {
            Live.running -> "\u25CF Live \u00b7 ${Fmt.count(Live.lines.toLong())} lines"
            prefs.lastGrab.isNotBlank() -> "Last: ${prefs.lastGrab}"
            else -> "Saves and uploads"
        }
        val column = LayoutElementBuilders.Column.Builder()
            .addContent(text("Snooplog", 13f, Kit.DIM, bold = true))
            .addContent(spacer(8f))
            .addContent(button)
            .addContent(spacer(8f))
            .addContent(LayoutElementBuilders.Box.Builder()
                .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(launch("open", HomeActivity::class.java)).build())
                .addContent(text(status, 11.5f, if (Live.running) Kit.DANGER else Kit.DIM)).build())
            .build()
        val root = LayoutElementBuilders.Box.Builder().setWidth(expand()).setHeight(expand()).addContent(column).build()
        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion("1")
            .setFreshnessIntervalMillis(if (Live.running) 60_000 else 0)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root))
            .build()
        return done(tile)
    }

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        done(ResourceBuilders.Resources.Builder().setVersion("1").build())
}
