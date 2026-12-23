package app.seetee

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.google.common.collect.ImmutableList
import java.io.File

/** Renders a project with the phone's own video encoder. Use from the main thread. */
@OptIn(UnstableApi::class)
class Exporter(private val context: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private var transformer: Transformer? = null

    fun start(p: Project, video: Uri, out: File, onProgress: (Int) -> Unit, onEnd: (Exception?) -> Unit) {
        var baseUs = 0L
        val items = p.segments.map { s ->
            val from = s.startMs(p.fps)
            val to = s.endMs(p.fps)
            val clip = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(from)
            if (to != null) clip.setEndPositionMs(to)
            val overlay: TextureOverlay = MaskOverlay(p, baseUs, from / 1000.0)
            if (to != null) baseUs += (to - from) * 1000
            EditedMediaItem.Builder(
                MediaItem.Builder().setUri(video).setClippingConfiguration(clip.build()).build(),
            ).setEffects(Effects(emptyList(), listOf<Effect>(OverlayEffect(ImmutableList.of(overlay))))).build()
        }
        val composition = Composition.Builder(listOf(EditedMediaItemSequence(items)))
            // Patches are plain colours, so HDR video is exported as standard range.
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()

        // Aim a little above the original's data rate, to hide the loss from encoding twice.
        val rate = (p.size * 8 / p.duration.coerceAtLeast(0.1) * 1.25).coerceIn(6e6, 60e6).toInt()
        val t = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(
                DefaultEncoderFactory.Builder(context)
                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(rate).build())
                    .build(),
            )
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) = end(null)
                override fun onError(composition: Composition, exportResult: ExportResult, e: ExportException) = end(e)
                private fun end(e: Exception?) {
                    transformer = null
                    handler.removeCallbacksAndMessages(null)
                    onEnd(e)
                }
            })
            .build()
        transformer = t
        t.start(composition, out.absolutePath)

        val holder = ProgressHolder()
        handler.post(object : Runnable {
            override fun run() {
                val now = transformer ?: return
                if (now.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
                handler.postDelayed(this, 500)
            }
        })
    }

    fun cancel() {
        transformer?.cancel()
        transformer = null
        handler.removeCallbacksAndMessages(null)
    }
}
