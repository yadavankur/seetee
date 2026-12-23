package app.seetee

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * The test clips are 10 s at 30 fps, and their grey level goes up by 20 each second, so a frame
 * shows which second of the original it came from. rotated.mp4 is stored sideways like phone video.
 */
@RunWith(AndroidJUnit4::class)
class ExportTest {
    @get:Rule val notify: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext

    private fun clip(name: String): File = File(app.cacheDir, name).also { f ->
        inst.context.assets.open(name).use { i -> f.outputStream().use { i.copyTo(it) } }
    }

    private fun json(f: File, w: Int, h: Int, polys: String, segs: String) =
        """{"video":{"name":"${f.name}","size":${f.length()},"duration":10,"width":$w,"height":$h},
            "fps":30,"polygons":[$polys],"segments":[$segs]}"""

    private fun box(x: Int, y: Int, w: Int, h: Int, keys: String, start: Double, end: String, col: String, smooth: String = "") =
        """{"pts":[{"x":$x,"y":$y},{"x":${x + w},"y":$y},{"x":${x + w},"y":${y + h}},{"x":$x,"y":${y + h}}],
            "keys":[$keys],"start":$start,"end":$end,"col":"$col","block":20,"shade":12,"smooth":"$smooth"}"""

    private fun export(json: String, f: File): File {
        val out = File(app.cacheDir, "out-${f.name}").apply { delete() }
        val done = CountDownLatch(1)
        var error: Exception? = null
        inst.runOnMainSync {
            Exporter(app).start(Project.parse(json), Uri.fromFile(f), out, {}) { error = it; done.countDown() }
        }
        assertTrue("export timed out", done.await(180, TimeUnit.SECONDS))
        error?.let { throw it }
        return out
    }

    private class Frames(val list: List<Bitmap>)

    private fun frames(set: (MediaMetadataRetriever) -> Unit): Frames {
        val r = MediaMetadataRetriever()
        set(r)
        val n = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)!!.toInt()
        val list = (0 until n).map { r.getFrameAtIndex(it)!! }
        r.release()
        return Frames(list)
    }

    private fun second(b: Bitmap, x: Int, y: Int): Double = (Color.green(b.getPixel(x, y))) / 20.0
    private fun isColor(b: Bitmap, x: Int, y: Int, c: Int): Boolean {
        val p = b.getPixel(x, y)
        return abs(Color.red(p) - Color.red(c)) < 40 && abs(Color.green(p) - Color.green(c)) < 40 &&
            abs(Color.blue(p) - Color.blue(c)) < 40
    }

    private val red = Color.parseColor("#d02020")
    private val green = Color.parseColor("#20c020")

    @Test
    fun trimsCutsNudgesAndTwoPolygons() {
        val f = clip("wide.mp4")
        // Times are mid-frame, as the page's step buttons leave them.
        val h = 0.5 / 30
        val a = box(64, 36, 128, 108, """{"t":${1.5 + h},"x":0,"y":0},{"t":${3.5 + h},"x":160,"y":0}""", 1.5 + h, "${4.5 + h}", "#d02020")
        val b = box(384, 180, 192, 144, """{"t":${7.5 + h},"x":0,"y":0}""", 7.5 + h, "null", "#20c020")
        val got = frames { r ->
            r.setDataSource(export(json(f, 640, 360, "$a,$b", """{"a":${1 + h},"b":${5 + h}},{"a":${7 + h},"b":${8 + h}}"""), f).path)
        }.list
        assertEquals(640, got[0].width)
        assertEquals(360, got[0].height)
        fun first(x: Int, y: Int, c: Int) = got.indexOfFirst { isColor(it, x, y, c) }
        fun last(x: Int, y: Int, c: Int) = got.indexOfLast { isColor(it, x, y, c) }
        val note = "frames ${got.size}; red ${first(80, 90, red)}..${last(80, 90, red)}, moved ${first(330, 90, red)}..${last(330, 90, red)}, " +
            "green ${first(480, 250, green)}..${last(480, 250, green)}, seconds ${got.filterIndexed { i, _ -> i % 10 == 0 }.map { second(it, 600, 20) }}"
        Log.i("SeeteeTest", note)
        // Kept: original frames 30..149 and 210..239.
        assertEquals(note, 150, got.size)
        // A patch appears one frame early on purpose (see showing()), so nothing slips out before it.
        assertEquals(note, 14, first(80, 90, red))
        assertEquals(note, 74, last(80, 90, red))
        assertEquals(note, 75, first(330, 90, red))
        assertEquals(note, 104, last(330, 90, red))
        assertEquals(note, 134, first(480, 250, green))
        assertEquals(note, 149, last(480, 250, green))
        // Nothing from the removed seconds 5 and 6 is in the export.
        val levels = got.map { Color.green(it.getPixel(600, 20)) }
        val jump = levels[120] - levels[119]
        assertTrue("$note jump $jump", jump > 45)
        assertTrue(note, (100..118).all { abs(levels[it] - levels[119]) < 30 } && (121..149).all { abs(levels[it] - levels[120]) < 8 })
    }

    @Test
    fun rotatedPhoneVideoKeepsMaskInPlace() {
        val f = clip("rotated.mp4")
        // Shown upright this clip is 360 wide and 640 high. The patch goes near the top left.
        val a = box(20, 40, 100, 160, """{"t":0,"x":0,"y":0}""", 0.0, "null", "#d02020")
        val got = frames { it.setDataSource(export(json(f, 360, 640, a, """{"a":0,"b":null}"""), f).path) }.list
        val b = got[got.size / 2]
        assertEquals("size", "360x640", "${b.width}x${b.height}")
        assertTrue("frames ${got.size}", got.size in 299..300)
        assertTrue("every frame covered", got.all { isColor(it, 70, 120, red) && isColor(it, 30, 50, red) && isColor(it, 110, 190, red) })
        assertTrue("only that area", listOf(130 to 120, 70 to 210, 300 to 600, 10 to 30).none { (x, y) -> isColor(b, x, y, red) })
    }

    /** The whole app: pick a video in the page, add a polygon and a cut, export, read the gallery copy. */
    @Test
    fun wholeApp() {
        val f = clip("wide.mp4")
        val src = app.contentResolver.insert(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply { put(MediaStore.Video.Media.DISPLAY_NAME, "holiday.mp4"); put(MediaStore.Video.Media.MIME_TYPE, "video/mp4") },
        )!!
        app.contentResolver.openOutputStream(src)!!.use { o -> f.inputStream().use { it.copyTo(o) } }

        Intents.init()
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            Intents.intending(hasAction(Intent.ACTION_OPEN_DOCUMENT))
                .respondWith(Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(src)))
            fun js(code: String): String {
                val done = CountDownLatch(1)
                var out = ""
                s.onActivity { it.web.evaluateJavascript(code) { v -> out = v ?: "null"; done.countDown() } }
                assertTrue("page did not answer", done.await(20, TimeUnit.SECONDS))
                return out
            }
            fun wait(code: String, secs: Int) {
                val stop = SystemClock.uptimeMillis() + secs * 1000
                while (js("(()=>{try{return !!($code)}catch(e){return false}})()") != "true") {
                    if (SystemClock.uptimeMillis() > stop) fail("never happened: $code. Page says: ${js("document.getElementById('msg').textContent")}")
                    SystemClock.sleep(300)
                }
            }
            wait("typeof exportNative === 'function' && window.Native", 30)
            // The file picker needs a real tap.
            js("\$('file').scrollIntoView({block:'center'})")
            SystemClock.sleep(500)
            val at = js("(()=>{const r=\$('file').getBoundingClientRect();return (r.left+40)*devicePixelRatio+','+(r.top+r.height/2)*devicePixelRatio})()")
                .trim('"').split(",").map { it.toFloat() }
            var x = 0f
            var y = 0f
            s.onActivity { val o = IntArray(2); it.web.getLocationOnScreen(o); x = o[0] + at[0]; y = o[1] + at[1] }
            js("addEventListener('pointerdown', e => window.tapped = e.target.id + ' ' + e.clientX + ',' + e.clientY)")
            val down = SystemClock.uptimeMillis()
            fun touch(action: Int, at: Long) = MotionEvent.obtain(down, at, action, x, y, 0).also {
                it.source = InputDevice.SOURCE_TOUCHSCREEN
                inst.uiAutomation.injectInputEvent(it, true)
            }
            touch(MotionEvent.ACTION_DOWN, down)
            touch(MotionEvent.ACTION_UP, down + 60)
            SystemClock.sleep(2000)
            Log.i("SeeteeTest", "tap $x,$y landed on ${js("window.tapped")}; intents ${Intents.getIntents()}; page ${js("\$('msg').textContent + ' ' + \$('file').files.length + ' ' + v.readyState + ' ' + (v.error && v.error.message)")}")
            wait("ready && fpsNote !== 'detecting'", 60)
            Log.i("SeeteeTest", "page: ${js("\$('msg').textContent")} ${js("navigator.userAgent")}")
            js("""polys.push({pts:[{x:64,y:36},{x:192,y:36},{x:192,y:144},{x:64,y:144}],keys:[{t:0,x:0,y:0}],start:0,end:Infinity,
                col:'#d02020',block:20,shade:12,smooth:'',hist:[]}); sel=0; cuts.push({a:3,b:8}); refresh()""")
            assertTrue("saves project", js("Native.saveProject('t.censor.json','{}')").contains("Downloads"))
            js("\$('export').click()")
            wait("/^(Done|Export failed|Could not|That video|Choose)/.test(\$('msg').textContent)", 180)
            val msg = js("\$('msg').textContent")
            Log.i("SeeteeTest", "page after export: $msg")
            assertTrue(msg, msg.contains("Done."))
            assertEquals("true", js("!exporting && \$('cancel').disabled && !\$('export').disabled"))

            val saved = ExportService.lastSaved!!
            val got = frames { it.setDataSource(app, saved) }.list
            Log.i("SeeteeTest", "saved frames ${got.size}")
            assertTrue("frames ${got.size}", got.size in 148..152)
            assertTrue("covered", got.all { isColor(it, 128, 90, red) })
            val tracks = MediaExtractor().run {
                setDataSource(app, saved, null)
                (0 until trackCount).map { getTrackFormat(it).getString(MediaFormat.KEY_MIME) }
            }
            assertTrue("$tracks", tracks.containsAll(listOf("video/avc", "audio/mp4a-latm")))

            // Cancelling hands the page back.
            js("cuts.length = 0; \$('export').click()")
            SystemClock.sleep(700)
            js("\$('cancel').click()")
            wait("!exporting", 20)
            Log.i("SeeteeTest", "after cancel: ${js("\$('msg').textContent")}")
        }
        Intents.release()
    }
}
