package com.greywolf.snooplog

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import com.greywolf.snooplog.capture.Live
import com.greywolf.snooplog.core.LogParser
import com.greywolf.snooplog.ui.CloudActivity
import com.greywolf.snooplog.ui.FiltersActivity
import com.greywolf.snooplog.ui.HomeActivity
import com.greywolf.snooplog.ui.LogActivity
import com.greywolf.snooplog.ui.QrActivity
import com.greywolf.snooplog.ui.SessionsActivity
import com.greywolf.snooplog.ui.SetupActivity
import com.greywolf.snooplog.ui.UpdatesActivity
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

/** Renders the main screens on a round Galaxy Watch4 screen (44 mm: 450 px; 40 mm: 396 px). Grey = outside the glass. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class ShotsBase(private val px: Int) {
    private val ctx get() = RuntimeEnvironment.getApplication()

    private fun save(a: Activity, name: String, scrollY: Int = 0) {
        ShadowLooper.idleMainLooper()
        val v: View = a.window.decorView
        v.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, px, px)
        if (scrollY != 0) { (a as? com.greywolf.snooplog.ui.Screen)?.scroll?.scrollTo(0, scrollY) }
        ShadowLooper.idleMainLooper()
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(Color.BLACK); v.draw(c)
        val mask = Path().apply {
            addRect(0f, 0f, px.toFloat(), px.toFloat(), Path.Direction.CW)
            addCircle(px / 2f, px / 2f, px / 2f, Path.Direction.CCW)
        }
        c.drawPath(mask, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3A3A3A.toInt() })
        val dir = File(System.getProperty("snooplog.shots") ?: "build/shots", "$px").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private inline fun <reified T : Activity> open(intent: Intent? = null): T {
        val i = intent ?: Intent(ctx, T::class.java)
        return Robolectric.buildActivity(T::class.java, i).setup().get()
    }

    private val sample = """
        12-30 18:50:01.101  1201  1201 I ActivityManager: Start proc 4321:com.greywolf.relay/u0a112 for service
        12-30 18:50:01.230  4321  4340 D RelayLink: hello from phone, link=bluetooth
        12-30 18:50:01.512  4321  4321 W RelayLink: Wi-Fi link off; queueing note 12
        12-30 18:50:02.007   888   902 V WearableService: onDataChanged count=1
        12-30 18:50:02.411  4321  4321 E AndroidRuntime: FATAL EXCEPTION: main
        12-30 18:50:02.412  4321  4321 E AndroidRuntime: java.lang.IllegalStateException: Service not started yet, called from onStartCommand in RelayService.kt:212
        12-30 18:50:02.700  1201  1219 I ActivityManager: Process com.greywolf.relay (pid 4321) has died: fg SVC
        12-30 18:50:03.010  2034  2034 D SnooplogDemo: tapped Grab
        12-30 18:50:03.122   555   555 F libc: Fatal signal 6 (SIGABRT), code -1 in tid 555
    """.trimIndent()

    @Test fun shots() {
        val prefs = Prefs(ctx)
        prefs.setupShown = true
        prefs.syncCode = "K7QM4XPR9TWD"
        prefs.lastGrab = "Dec 30, 18:50 \u00b7 500 lines"
        val store = SessionStore(ctx)
        val s1 = Session(title = "Grab 500 \u00b7 Dec 30, 18:50", kind = "snapshot", startedAt = 1767142200000, endedAt = 1767142201000,
            lineCount = 9, filters = "All levels", cloud = CloudState.DONE)
        store.logFile(s1.id).writeText(sample + "\n"); store.save(s1)
        store.save(Session(title = "Live \u00b7 Dec 30, 17:02", kind = "live", startedAt = 1767135720000, endedAt = 1767136000000,
            lineCount = 12804, filters = "W+ \u00b7 app com.greywolf.relay", cloud = CloudState.ERROR, cloudError = "Offline? Will retry"))
        store.save(Session(title = "Grab 200 \u00b7 Dec 29, 21:14", kind = "snapshot", startedAt = 1767064440000, endedAt = 1767064441000,
            lineCount = 200, cloud = CloudState.LOCAL))

        save(open<HomeActivity>(), "01_home_setup_needed")
        save(open<SetupActivity>(), "02_setup")
        save(open<SetupActivity>(), "02b_setup_scrolled", scrollY = px)
        save(open<LogActivity>(Intent(ctx, LogActivity::class.java).putExtra(LogActivity.EXTRA_SESSION, s1.id)).also {
            Thread.sleep(300); ShadowLooper.idleMainLooper() }, "03_log_session")
        save(open<SessionsActivity>(), "04_sessions")
        prefs.minLevel = com.greywolf.snooplog.core.Level.W; prefs.tagOrPackage = "com.greywolf.relay"
        save(open<FiltersActivity>(), "05_filters")
        save(open<CloudActivity>(), "06_cloud")
        save(open<QrActivity>(), "07_qr")
        save(open<UpdatesActivity>(), "08_updates")

        // live capture in progress
        Live.begin("live-demo")
        sample.lines().forEach { Live.add(LogParser.parse(it)) }
        save(open<HomeActivity>(), "09_home_live")
        save(open<LogActivity>(Intent(ctx, LogActivity::class.java).putExtra(LogActivity.EXTRA_LIVE, true)), "10_log_live")
        Live.end()
    }
}

@Config(sdk = [35], qualifiers = "w225dp-h225dp-round-xhdpi")
class Shots450 : ShotsBase(450)

@Config(sdk = [35], qualifiers = "w198dp-h198dp-round-xhdpi")
class Shots396 : ShotsBase(396)
