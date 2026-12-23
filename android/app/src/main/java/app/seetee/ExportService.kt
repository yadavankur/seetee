package app.seetee

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.io.File
import kotlin.concurrent.thread

/** Keeps an export going while the app is in the background, then saves it to the gallery. */
class ExportService : Service() {
    /** One export at a time, shared with the screen inside this process. */
    companion object {
        class Job(val project: Project, val video: Uri)

        var pending: Job? = null
        var running = false
            private set
        var onProgress: ((Int) -> Unit)? = null
        var onResult: ((String) -> Unit)? = null
        var lastSaved: Uri? = null
            private set
        const val CANCEL = "app.seetee.CANCEL"
        private const val CHANNEL = "export"
        private const val WORKING = 1
        private const val DONE = 2
    }

    private val main = Handler(Looper.getMainLooper())
    private val notes by lazy { getSystemService(NotificationManager::class.java) }
    private var exporter: Exporter? = null
    private var wake: PowerManager.WakeLock? = null
    private var saving = false
    private lateinit var temp: File

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) {
            if (running && !saving) {
                exporter?.cancel()
                finish("Export cancelled.")
            } else if (!running) stopSelf()
            return START_NOT_STICKY
        }
        val job = pending
        pending = null
        if (job == null || running) {
            if (!running) stopSelf()
            return START_NOT_STICKY
        }
        running = true
        notes.createNotificationChannel(NotificationChannel(CHANNEL, "Exports", NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(this, WORKING, working(0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "seetee:export").apply { acquire(6 * 60 * 60 * 1000L) }

        temp = File(cacheDir, "export.mp4").apply { delete() }
        val e = Exporter(this)
        exporter = e
        try {
            e.start(job.project, job.video, temp, { n ->
                notes.notify(WORKING, working(n))
                onProgress?.invoke(n)
            }) { err ->
                if (err != null) finish("Export failed: ${err.cause?.message ?: err.message}") else save(job.project)
            }
        } catch (x: Exception) {
            e.cancel()
            finish("Export failed: ${x.message}")
        }
        return START_NOT_STICKY
    }

    private fun save(p: Project) {
        saving = true
        thread {
            val result = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, p.name.substringBeforeLast('.') + "-censored.mp4")
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Polygon Censor")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values,
                ) ?: error("no storage")
                try {
                    contentResolver.openOutputStream(uri)!!.use { o -> temp.inputStream().use { it.copyTo(o) } }
                    contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
                } catch (x: Exception) {
                    contentResolver.delete(uri, null, null)
                    throw x
                }
                uri
            }
            main.post {
                lastSaved = result.getOrNull()
                finish(
                    result.fold({ "Done. Saved to Movies/Polygon Censor." }, { "Could not save the video: ${it.message}" }),
                    result.getOrNull(),
                )
            }
        }
    }

    private fun finish(text: String, saved: Uri? = null) {
        exporter = null
        saving = false
        running = false
        temp.delete()
        wake?.let { if (it.isHeld) it.release() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        val open = if (saved == null) openApp() else PendingIntent.getActivity(
            this, 1,
            Intent(Intent.ACTION_VIEW).setDataAndType(saved, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (text != "Export cancelled.") notes.notify(
            DONE,
            NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(getString(R.string.app_name)).setContentText(text)
                .setContentIntent(open).setAutoCancel(true).build(),
        )
        onResult?.invoke(text)
        stopSelf()
    }

    override fun onDestroy() {
        exporter?.cancel()
        if (running) {
            running = false
            temp.delete()
            wake?.let { if (it.isHeld) it.release() }
        }
        super.onDestroy()
    }

    private fun openApp() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun working(n: Int): Notification = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_stat)
        .setContentTitle("Exporting video")
        .setContentText("$n%")
        .setProgress(100, n, false)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(openApp())
        .addAction(
            0, "Cancel",
            PendingIntent.getService(
                this, 2, Intent(this, ExportService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        .build()
}
