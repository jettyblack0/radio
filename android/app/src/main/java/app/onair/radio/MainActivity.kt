package app.onair.radio

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONObject

/**
 * 라디오 웹 앱(깃허브 페이지)을 그대로 띄우는 화면.
 * 웹 화면을 고치면 이 앱은 다시 설치하지 않아도 바로 바뀐다.
 * 소리는 웹이 아니라 RadioService(폰 재생기)가 낸다.
 */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private var pageReady = false
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var pendingPlay: (() -> Unit)? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#FF5A4E")

        web = WebView(this)
        setContentView(web)
        web.setBackgroundColor(Color.parseColor("#1C1220"))
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
        }
        web.addJavascriptInterface(Bridge(), "AndroidRadio")
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                pageReady = true
                sendState()
            }
            // 앱 주소 밖의 링크는 크롬으로 열기
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url ?: return false
                if (u.host == HOST) return false
                try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (_: Exception) {}
                return true
            }
        }
        web.loadUrl(URL)
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, RadioService::class.java))
        val f = MediaController.Builder(this, token).buildAsync()
        controllerFuture = f
        f.addListener({
            val c = try { f.get() } catch (_: Exception) { return@addListener }
            controller = c
            c.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) = sendState()
                override fun onPlaybackStateChanged(state: Int) = sendState()
                override fun onPlayerError(error: PlaybackException) {
                    js("window.onNativeError&&onNativeError()")
                }
            })
            pendingPlay?.invoke()
            pendingPlay = null
            sendState()
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onStop() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        controller = null
        super.onStop()
    }

    /** 지금 재생 중인지 웹 화면에 알려 줌 (화면을 다시 켰을 때도) */
    private fun sendState() {
        val c = controller ?: return
        val on = c.playWhenReady && c.mediaItemCount > 0 && c.playbackState != Player.STATE_IDLE
        js("window.onNativeState&&onNativeState($on)")
    }

    private fun js(code: String) {
        if (pageReady) web.evaluateJavascript(code, null)
    }

    private fun startPlay(url: String, name: String, country: String) {
        val c = controller
        if (c == null) { pendingPlay = { startPlay(url, name, country) }; return }
        val item = MediaItem.Builder()
            .setUri(Uri.parse(url))
            .apply { if (Regex("\\.m3u8(\\?|$)", RegexOption.IGNORE_CASE).containsMatchIn(url)) setMimeType(MimeTypes.APPLICATION_M3U8) }
            .setMediaMetadata(MediaMetadata.Builder().setTitle(name).setArtist(country.ifEmpty { "온에어 라디오" }).build())
            .build()
        c.setMediaItem(item)
        c.prepare()
        c.play()
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else moveTaskToBack(true) // 뒤로 가기로 나가도 라디오는 계속
    }

    /** 웹 화면(자바스크립트)에서 부르는 기능: window.AndroidRadio */
    inner class Bridge {
        @JavascriptInterface
        fun play(url: String, name: String, country: String) {
            runOnUiThread {
                askNotificationPermission()
                startPlay(url, name, country)
            }
        }

        @JavascriptInterface
        fun stop() {
            runOnUiThread {
                pendingPlay = null
                controller?.run { stop(); clearMediaItems() }
            }
        }

        @JavascriptInterface
        fun info(): String = JSONObject().put("app", "android").put("version", BuildConfigVersion.name(this@MainActivity)).toString()
    }

    companion object {
        private const val HOST = "jettyblack0.github.io"
        private const val URL = "https://jettyblack0.github.io/radio/"
    }
}

/** 설치된 앱 버전 (웹 화면에서 필요하면 확인용) */
object BuildConfigVersion {
    fun name(a: Activity): String = try {
        a.packageManager.getPackageInfo(a.packageName, 0).versionName ?: ""
    } catch (_: Exception) { "" }
}
