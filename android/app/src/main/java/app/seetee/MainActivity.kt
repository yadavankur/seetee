package app.seetee

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject

/** Shows the bundled editor page and hands its exports to [ExportService]. */
class MainActivity : ComponentActivity() {
    lateinit var web: WebView
        private set
    private var waiting: ValueCallback<Array<Uri>>? = null
    private var waitingVideo = false
    private var video: Uri? = null

    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && waitingVideo) {
            // Not every provider offers a lasting grant. The normal one is enough for now.
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            video = uri
        }
        waiting?.onReceiveValue(if (uri == null) null else arrayOf(uri))
        waiting = null
    }
    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val assets = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        web = WebView(this)
        web.setBackgroundColor(getColor(R.color.bg))
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                assets.shouldInterceptRequest(request.url)

            // The page never links anywhere, so nothing else may load beside the bridge.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams,
            ): Boolean {
                waiting?.onReceiveValue(null)
                waiting = callback
                waitingVideo = params.acceptTypes.any { it.startsWith("video") }
                // Phones often do not label .json files as JSON, so show every file for those.
                pick.launch(arrayOf(if (waitingVideo) "video/*" else "*/*"))
                return true
            }
        }
        web.addJavascriptInterface(Bridge(), "Native")
        setContentView(web)
        web.loadUrl("https://appassets.androidplatform.net/assets/index.html")

        ExportService.onProgress = { call("nativeProgress", it.toString()) }
        ExportService.onResult = { call("nativeResult", JSONObject.quote(it)) }

        // Back keeps the edits on screen for next time, like the Home button.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { moveTaskToBack(true) }
        })
    }

    override fun onDestroy() {
        if (isFinishing || !isChangingConfigurations) {
            ExportService.onProgress = null
            ExportService.onResult = null
        }
        web.destroy()
        super.onDestroy()
    }

    private fun call(name: String, arg: String) = web.evaluateJavascript("$name($arg)", null)
    private fun result(text: String) = call("nativeResult", JSONObject.quote(text))

    private fun begin(json: String) {
        val uri = video ?: return result("Choose the video again, then export.")
        if (ExportService.running) return result("Another export is still running. Check your notifications.")
        val project = try { Project.parse(json) } catch (e: Exception) { return result("Export failed: ${e.message}") }
        // Guards against ever censoring a different file from the one on screen.
        val size = contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
        if (size != null && size != project.size) return result("That video has changed. Choose it again, then export.")
        if (Build.VERSION.SDK_INT >= 33) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        ExportService.pending = ExportService.Companion.Job(project, uri)
        ContextCompat.startForegroundService(this, Intent(this, ExportService::class.java))
    }

    /** What the page can ask the app to do. Calls arrive on a background thread. */
    private inner class Bridge {
        @JavascriptInterface
        fun startExport(json: String) = runOnUiThread { begin(json) }

        @JavascriptInterface
        fun cancelExport() = runOnUiThread {
            startService(Intent(this@MainActivity, ExportService::class.java).setAction(ExportService.CANCEL))
        }

        @JavascriptInterface
        fun saveProject(name: String, text: String): String = try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/json")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("no storage")
            contentResolver.openOutputStream(uri)!!.use { it.write(text.toByteArray()) }
            "Project file saved to Downloads. It holds your edits, not the video."
        } catch (e: Exception) {
            "Could not save the project file: ${e.message}"
        }
    }
}
