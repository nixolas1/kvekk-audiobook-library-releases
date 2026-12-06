package app.mybooks

import android.content.Intent
import android.content.ComponentName
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.mybooks.playback.AudioService
import app.mybooks.playback.SeekPreference
import java.util.concurrent.TimeUnit
import android.graphics.*
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.*
import app.mybooks.ui.PlayerCoverEntrance
import app.mybooks.ui.PlayerMotionPreview
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Real Activity/Recomposer and wall-clock motion, without the Compose test clock accelerating animations. */
class PlayerMotionCaptureTest {
    @Test fun captureNativeMotion() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as AudiobookApp
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        val args = InstrumentationRegistry.getArguments()
        args.getString("motionVariant")?.let { PlayerMotionPreview.variant = PlayerCoverEntrance.valueOf(it) }
        val captureAndRetain = args.getString("captureAndRetain") == "yes"
        val retainFixture = args.getString("retainFixture") == "yes" || captureAndRetain
        val preferences = app.preferences.state.value
        app.preferences.update(preferences.copy(theme = ThemeMode.DARK, autoSleep = false, nighttimeBlackTheme = false))
        val audio = File(app.cacheDir, "motion.wav")
        instrumentation.context.assets.open("playback-check.wav").use { input -> audio.outputStream().use(input::copyTo) }
        val art = File(app.cacheDir, "motion-cover.png")
        val bitmap = Bitmap.createBitmap(if (args.getString("portrait") == "yes") 500 else 700, 700, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(0f, 0f, 700f, 700f, Color.rgb(21, 59, 75), Color.rgb(5, 18, 39), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, 700f, 700f, paint); paint.shader = null
        paint.color = Color.rgb(222, 172, 107); canvas.drawCircle(480f, 210f, 130f, paint)
        paint.color = Color.rgb(35, 76, 88)
        canvas.drawPath(Path().apply { moveTo(0f, 560f); lineTo(210f, 270f); lineTo(450f, 560f); close() }, paint)
        paint.color = Color.WHITE; paint.textSize = 52f; paint.typeface = Typeface.create("serif", Typeface.BOLD)
        canvas.drawText("QUIET WORLDS", 95f, 610f, paint)
        paint.textSize = 22f; canvas.drawText("M O R G A N   R I V E R S", 170f, 655f, paint)
        art.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
        val latest = Book(id = "native-motion", title = "A Journey Through Quiet Worlds", author = "Morgan Rivers", coverUrl = Uri.fromFile(art).toString(),
            lastPlayedAt = 20, tracks = listOf(AudioTrack(Uri.fromFile(audio).toString(), "First passage", 4000), AudioTrack(Uri.fromFile(audio).toString(), "Second passage", 4000)))
        val marks = File(app.getExternalFilesDir(null), "native-motion-marks.txt")
        fun mark(text: String) { marks.appendText("$text ${SystemClock.elapsedRealtime()}\n") }
        fun find(description: String): AccessibilityNodeInfo? {
            fun walk(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                if (node == null) return null
                if (node.contentDescription?.toString() == description) return node
                for (i in 0 until node.childCount) walk(node.getChild(i))?.let { return it }
                return null
            }
            return walk(instrumentation.uiAutomation.rootInActiveWindow)
        }
        fun await(description: String): AccessibilityNodeInfo {
            val deadline = SystemClock.elapsedRealtime() + 15_000
            while (SystemClock.elapsedRealtime() < deadline) {
                find(description)?.let { return it }
                Thread.sleep(30)
            }
            error("Missing $description")
        }
        fun click(description: String) {
            val bounds = Rect(); await(description).getBoundsInScreen(bounds)
            val time = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, bounds.exactCenterX(), bounds.exactCenterY(), 0)
                instrumentation.sendPointerSync(event); event.recycle()
            }
        }
        fun capture(name: String) {
            val image = instrumentation.uiAutomation.takeScreenshot()
            File(app.getExternalFilesDir(null), "sheet-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
        }
        fun miniUpwardChecks() {
            fun gesture(where: String, dx: Float, dy: Float, duration: Long, cancel: Boolean = false, reverse: Boolean = false) {
                val cover = Rect(); await("Current book cover").getBoundsInScreen(cover)
                val x = when (where) {
                    "title" -> app.resources.displayMetrics.widthPixels * .42f
                    "blank" -> cover.right + 6f * app.resources.displayMetrics.density
                    else -> cover.exactCenterX()
                }
                val y = cover.exactCenterY()
                val start = SystemClock.uptimeMillis()
                fun send(action: Int, px: Float, py: Float) {
                    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, px, py, 0)
                    instrumentation.sendPointerSync(event); event.recycle()
                }
                send(MotionEvent.ACTION_DOWN, x, y)
                val steps = if (duration < 200) 4 else 20
                repeat(steps) { index ->
                    val fraction = (index + 1).toFloat() / steps
                    send(MotionEvent.ACTION_MOVE, x + dx * fraction, y + dy * fraction)
                    Thread.sleep((duration / steps).coerceAtLeast(1))
                    if (where == "title" && index == 12) capture("upward-held")
                }
                var endY = y + dy
                if (reverse) {
                    repeat(16) { index ->
                        val next = dy + (-140f - dy) * (index + 1) / 16f
                        send(MotionEvent.ACTION_MOVE, x, y + next); Thread.sleep(35)
                    }
                    endY = y - 140f
                }
                mark("mini gesture $where dy=$dy requestedMs=$duration actualMs=${SystemClock.uptimeMillis() - start}")
                send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, x + dx, endY)
            }
            fun collapsed(label: String) {
                await("Current book cover")
                check(find("Close player") == null) { "$label unexpectedly expanded" }
                mark("upward $label stayed mini")
            }
            gesture("cover", 0f, -180f, 650); collapsed("short drag")
            gesture("cover", 350f, -10f, 650); collapsed("horizontal drag")
            gesture("cover", 0f, 130f, 650); collapsed("downward drag")
            gesture("cover", 0f, -650f, 650, cancel = true); collapsed("cancel")
            gesture("cover", 0f, -700f, 650, reverse = true); collapsed("reverse")
            gesture("title", 0f, -850f, 850)
            await("Close player"); capture("upward-expanded"); mark("upward title opened")
            click("Close player"); collapsed("title closed")
            mark("native fling probe unverified; velocity boundary covered by JVM")
            gesture("blank", 0f, -850f, 850)
            await("Close player"); mark("upward blank opened")
            click("Close player"); collapsed("blank closed")
            val future = MediaController.Builder(app, SessionToken(app, ComponentName(app, AudioService::class.java))).buildAsync()
            val controller = future.get(10, TimeUnit.SECONDS)
            fun mediaAwait(label: String, condition: MediaController.() -> Boolean) {
                val deadline = SystemClock.elapsedRealtime() + 5000
                while (SystemClock.elapsedRealtime() < deadline) {
                    var passed = false
                    instrumentation.runOnMainSync { passed = controller.condition() }
                    if (passed) return
                    Thread.sleep(25)
                }
                error("Real playback did not $label")
            }
            try {
                instrumentation.runOnMainSync { controller.repeatMode = Player.REPEAT_MODE_ALL }
                click("Play"); mediaAwait("start from mini") { isPlaying && currentPosition > 100 }
                check(find("Close player") == null)
                click("Pause"); mediaAwait("pause from mini") { !isPlaying }
                val rewindDescription = "Rewind ${SeekPreference.get(app).state.value.backSeconds} seconds"
                click(rewindDescription); mediaAwait("rewind while paused") { !isPlaying && currentPosition < 100 }
                collapsed("play pause rewind taps")
                click("Current book cover"); await("Close player"); mark("upward cover tap still opens")
                click("Close player"); collapsed("cover tap closed")
            } finally {
                instrumentation.runOnMainSync { controller.repeatMode = Player.REPEAT_MODE_OFF; controller.pause(); MediaController.releaseFuture(future) }
            }
        }
        var miniTop = app.resources.displayMetrics.heightPixels * .8f
        fun dragToMini() {
            val bounds = Rect(); await("Close player").getBoundsInScreen(bounds)
            val time = SystemClock.uptimeMillis()
            val x = bounds.exactCenterX(); val y = bounds.exactCenterY()
            fun send(action: Int, at: Float) {
                val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x, at, 0)
                instrumentation.sendPointerSync(event); event.recycle()
            }
            send(MotionEvent.ACTION_DOWN, y)
            var delta = 0f
            fun move(to: Float) {
                val from = delta
                val steps = kotlin.math.ceil(kotlin.math.abs(to - from) / 40f).toInt().coerceAtLeast(1)
                repeat(steps) { index ->
                    send(MotionEvent.ACTION_MOVE, y + from + (to - from) * (index + 1) / steps)
                    Thread.sleep(35)
                }
                delta = to
            }
            if (args.getString("settleCapture") == "yes") {
                move(700f)
                mark("auto settle released")
            } else if (args.getString("lateFrames") == "yes") {
                move(400f)
                val image = instrumentation.uiAutomation.takeScreenshot()
                val base = image.getPixel(20, 200)
                val top = (220 until image.height - 400).firstOrNull { row ->
                    val pixel = image.getPixel(20, row)
                    kotlin.math.abs(Color.red(pixel) - Color.red(base)) +
                        kotlin.math.abs(Color.green(pixel) - Color.green(base)) +
                        kotlin.math.abs(Color.blue(pixel) - Color.blue(base)) > 2
                } ?: 320
                image.recycle()
                val slop = 400f - top
                mark("drag calibration top=$top travel=$miniTop slop=$slop")
                for (percent in listOf(60, 80, 95, 99)) {
                    move(slop + miniTop * percent / 100f)
                    capture("collapse-$percent")
                }
                for (percent in listOf(80, 60)) {
                    move(slop + miniTop * percent / 100f)
                    capture("reverse-$percent")
                }
                move(slop + miniTop * .99f)
            } else {
                repeat(48) { index ->
                    move((index + 1) * 40f)
                    when (index) {
                        9 -> capture("early-drag")
                        20 -> capture("mid-drag")
                        39 -> capture("late-drag")
                    }
                }
            }
            capture("half-drag")
            send(MotionEvent.ACTION_UP, y + delta)
        }
        try {
            runBlocking {
                if (!retainFixture) app.library.dao.allBooks().forEach { app.library.dao.removeBook(it) }
                repeat(args.getString("librarySize")?.toInt() ?: 0) { index ->
                    app.library.dao.save(Book(id = "native-large-$index", title = "Quiet Worlds Volume $index", author = "Author ${index % 80}", series = "Series ${index % 140}"))
                }
                app.library.dao.save(latest)
            }
            if (retainFixture && !captureAndRetain) {
                // Explicit local handoff keeps only the isolated QA sample available to the user.
                ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java))
                await("Close player")
                return
            }
            marks.writeText("")
            File(app.getExternalFilesDir(null), "native-motion-ready").writeText("ready")
            Thread.sleep(900)
            mark("activity launch")
            ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use {
                await("Close player"); mark("player accessible")
                Thread.sleep(1400)
                if (args.getString("lateFrames") == "yes") {
                    click("Close player")
                    val mini = Rect(); await("Current book cover").getBoundsInScreen(mini)
                    miniTop = mini.top - 11f * app.resources.displayMetrics.density
                    click("Current book cover"); await("Close player"); Thread.sleep(700)
                }
                capture("expanded"); mark("minimize requested"); dragToMini()
                await("Current book cover"); mark("library accessible"); capture("mini-library")
                if (args.getString("miniExpandChecks") == "yes") miniUpwardChecks()
                if (args.getString("settleCapture") == "yes") {
                    repeat(2) {
                        Thread.sleep(450)
                        click("Current book cover"); await("Close player"); Thread.sleep(450)
                        dragToMini(); await("Current book cover"); mark("repeated settle accessible")
                    }
                }
                Thread.sleep(1000)
                mark("reopen requested"); click("Current book cover")
                await("Close player"); Thread.sleep(1000)
                mark("second minimize requested"); instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                await("Current book cover"); Thread.sleep(700)
            }
        } finally {
            if (!retainFixture) {
                runBlocking { app.library.dao.allBooks().forEach { app.library.dao.removeBook(it) } }
                app.preferences.update(preferences); audio.delete(); art.delete()
            }
        }
    }
}
