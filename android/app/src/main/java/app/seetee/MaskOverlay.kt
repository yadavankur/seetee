package app.seetee

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import androidx.annotation.OptIn
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import kotlin.math.floor
import kotlin.math.sin

/**
 * Draws the censor patches over one kept part of the video.
 *
 * [baseUs] is where this part begins in the exported video and [sourceStart] is where it begins
 * in the original, which together turn an export time back into an original time.
 */
@OptIn(UnstableApi::class)
class MaskOverlay(
    private val project: Project,
    private val baseUs: Long,
    private val sourceStart: Double,
) : BitmapOverlay() {
    private lateinit var bitmap: Bitmap
    private lateinit var canvas: Canvas
    private var drawn: List<Pt?>? = null

    override fun configure(videoSize: Size) {
        super.configure(videoSize)
        bitmap = Bitmap.createBitmap(videoSize.width, videoSize.height, Bitmap.Config.ARGB_8888)
        canvas = Canvas(bitmap)
        drawn = null
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        // Judge a frame by the last instant it is on screen, so a nudge or start time set
        // anywhere within a frame applies to that frame.
        val t = (presentationTimeUs - baseUs) / 1e6 + sourceStart + 1 / project.fps - 0.001
        val now = project.polygons.map { if (it.showing(t)) it.offset(t) else null }
        // The bitmap is only uploaded again when it changes, which keeps exports quick.
        if (now != drawn) {
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            canvas.save()
            canvas.scale((bitmap.width / project.width).toFloat(), (bitmap.height / project.height).toFloat())
            project.polygons.forEachIndexed { i, p -> now[i]?.let { draw(canvas, p, it) } }
            canvas.restore()
            drawn = now
        }
        return bitmap
    }

    /** Same picture as mask() in index.html. */
    private fun draw(c: Canvas, p: Polygon, o: Pt) {
        val path = Path()
        p.pts.forEachIndexed { i, q ->
            val x = (q.x + o.x).toFloat()
            val y = (q.y + o.y).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = p.color
        c.drawPath(path, paint)
        if (p.shade <= 0) return
        c.save()
        c.clipPath(path)
        paint.isAntiAlias = false
        val x0 = p.pts.minOf { it.x }
        val x1 = p.pts.maxOf { it.x }
        var y = p.pts.minOf { it.y }
        val y1 = p.pts.maxOf { it.y }
        var j = 0
        while (y < y1) {
            var x = x0
            var i = 0
            while (x < x1) {
                val h = sin(i * 127.1 + j * 311.7) * 43758.5453
                val d = ((h - floor(h)) * 2 - 1) * p.shade
                fun tone(v: Int) = floor(v + d + 0.5).toInt().coerceIn(0, 255)
                paint.color = Color.rgb(tone(Color.red(p.color)), tone(Color.green(p.color)), tone(Color.blue(p.color)))
                val l = (x + o.x).toFloat()
                val t = (y + o.y).toFloat()
                c.drawRect(l, t, (l + p.block + 1).toFloat(), (t + p.block + 1).toFloat(), paint)
                x += p.block
                i++
            }
            y += p.block
            j++
        }
        c.restore()
    }
}
