package app.seetee

import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.floor
import kotlin.math.max

/** What the page sends for an export. Times are seconds in the original video. */
class Project(
    val name: String,
    val size: Long,
    val duration: Double,
    val width: Double,
    val height: Double,
    val fps: Double,
    val polygons: List<Polygon>,
    val segments: List<Segment>,
) {
    companion object {
        fun parse(text: String): Project {
            val d = JSONObject(text)
            val v = d.getJSONObject("video")
            val fps = d.getDouble("fps")
            require(fps > 0) { "bad frame rate" }
            return Project(
                v.getString("name"), v.getLong("size"), v.getDouble("duration"),
                v.getDouble("width"), v.getDouble("height"), fps,
                d.getJSONArray("polygons").map(Polygon::parse),
                d.getJSONArray("segments").map { Segment(it.getDouble("a"), it.end("b")) },
            )
        }
    }
}

/** A part of the video that is kept. [b] is infinite when it runs to the end. */
class Segment(val a: Double, val b: Double) {
    /**
     * Clip points. Buttons store the time somewhere inside the frame on screen, so these are
     * moved to include the frame a part starts on and to leave out the frame a cut starts on.
     */
    fun startMs(fps: Double): Long = max(0.0, floor((a - 0.75 / fps) * 1000)).toLong()
    fun endMs(fps: Double): Long? = if (b.isInfinite()) null else floor((b - 0.95 / fps) * 1000).toLong()
}

data class Pt(val x: Double, val y: Double)
class Key(val t: Double, val x: Double, val y: Double)

/** Same rules as offset() and showing() in index.html. Keep them in step. */
class Polygon(
    val pts: List<Pt>,
    val keys: List<Key>,
    val start: Double,
    val end: Double,
    val color: Int,
    val block: Double,
    val shade: Double,
    val glide: Boolean,
) {
    fun showing(t: Double) = pts.size > 2 && t >= start - 0.02 && t < end

    fun offset(t: Double): Pt {
        var a = Key(0.0, 0.0, 0.0)
        var b: Key? = null
        for (k in keys) {
            if (k.t <= t + 0.001) a = k else { b = k; break }
        }
        if (glide && b != null) {
            val f = max(0.0, (t - a.t) / (b.t - a.t))
            return Pt(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f)
        }
        return Pt(a.x, a.y)
    }

    companion object {
        fun parse(o: JSONObject) = Polygon(
            o.getJSONArray("pts").map { Pt(it.getDouble("x"), it.getDouble("y")) },
            o.getJSONArray("keys").map { Key(it.getDouble("t"), it.getDouble("x"), it.getDouble("y")) },
            o.getDouble("start"), o.end("end"), Color.parseColor(o.getString("col")),
            max(1.0, o.getDouble("block")), o.getDouble("shade"), o.getString("smooth").isNotEmpty(),
        )
    }
}

private fun JSONObject.end(key: String) = if (isNull(key)) Double.POSITIVE_INFINITY else getDouble(key)
private fun <T> JSONArray.map(f: (JSONObject) -> T): List<T> = (0 until length()).map { f(getJSONObject(it)) }
