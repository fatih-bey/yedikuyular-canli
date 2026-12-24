package tr.com.fsconnect.yedikuyular

import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.google.android.material.button.MaterialButton
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

@UnstableApi
class MainActivity : AppCompatActivity() {

    private lateinit var playerView: PlayerView
    private lateinit var loadingIndicator: ProgressBar
    private lateinit var errorOverlay: LinearLayout
    private lateinit var tvError: TextView
    private lateinit var btnRetry: MaterialButton
    private lateinit var tvStatus: TextView
    private lateinit var tvListInfo: TextView
    private lateinit var cameraButtonsContainer: LinearLayout
    private lateinit var btnRefresh: MaterialButton
    private lateinit var btnZoomControls: MaterialButton
    private lateinit var btnFullscreen: MaterialButton
    private lateinit var fullscreenTopBar: LinearLayout
    private lateinit var btnZoom: MaterialButton
    private lateinit var btnExitFullscreen: MaterialButton
    private lateinit var tvZoomHint: TextView

    private var player: ExoPlayer? = null
    private var currentUrl: String = MERKEZ_URL
    private var useSoftwareDecoder: Boolean = false
    private var softwareFallbackAttempted: Boolean = false

    private var isFullscreen: Boolean = false
    private var zoomIndex: Int = 0
    private val zoomModes = listOf(
        "Zoom: 1x" to 1.0f,
        "Zoom: 1.5x" to 1.5f,
        "Zoom: 2x" to 2.0f,
        "Zoom: Doldur" to -1.0f // RESIZE_MODE_ZOOM
    )

    private var savedPlayerParent: ViewGroup? = null
    private var savedPlayerIndex: Int = -1
    private var savedPlayerParams: ViewGroup.LayoutParams? = null
    private val hiddenViewsInFullscreen = mutableListOf<Pair<View, Int>>()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val networkExecutor = Executors.newSingleThreadExecutor()
    private var isKeepAliveActive: Boolean = false

    private val keepAliveRunnable = object : Runnable {
        override fun run() {
            if (!isKeepAliveActive || currentUrl != MERKEZ_URL || isFinishing || isDestroyed) {
                return
            }
            sendMerkezKeepAlivePing()
            mainHandler.postDelayed(this, KEEP_ALIVE_INTERVAL_MS)
        }
    }

    companion object {
        private const val TAG = "YedikuyularCam"
        private const val MERKEZ_URL = "https://fsconnect.com.tr/hls/yedikuyular/playlist.m3u8"
        private const val MERKEZ_START_URL = "https://kumanda.fsconnect.com.tr/yedikuyular/baslat"
        private const val KUMANDA_TOKEN = "b10e0502ab92172d6c6f85256c320c5174d0e7a7195e8101"
        private const val ZIRVE_URL = "https://camstream.kahramanmaras.bel.tr/live/yedikuyularzirve.stream/playlist.m3u8"
        private const val KEEP_ALIVE_INTERVAL_MS = 60_000L
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        playerView = findViewById(R.id.playerView)
        loadingIndicator = findViewById(R.id.loadingIndicator)
        errorOverlay = findViewById(R.id.errorOverlay)
        tvError = findViewById(R.id.tvError)
        btnRetry = findViewById(R.id.btnRetry)
        tvStatus = findViewById(R.id.tvStatus)
        tvListInfo = findViewById(R.id.tvListInfo)
        cameraButtonsContainer = findViewById(R.id.cameraButtonsContainer)
        btnRefresh = findViewById(R.id.btnRefresh)
        btnZoomControls = findViewById(R.id.btnZoomControls)
        btnFullscreen = findViewById(R.id.btnFullscreen)
        fullscreenTopBar = findViewById(R.id.fullscreenTopBar)
        btnZoom = findViewById(R.id.btnZoom)
        btnExitFullscreen = findViewById(R.id.btnExitFullscreen)
        tvZoomHint = findViewById(R.id.tvZoomHint)

        buildCameraButtons()
        setupControls()
        applyFocusStylingToAllButtons()

        tvListInfo.text = "2 kamera hazır (Merkez / Zirve)"
        startStream(currentUrl)
    }

    private fun startKeepAlive() {
        stopKeepAlive()
        isKeepAliveActive = true
        mainHandler.postDelayed(keepAliveRunnable, KEEP_ALIVE_INTERVAL_MS)
        Log.i(TAG, "Merkez keep-alive ping başlatıldı (60 sn aralıkla).")
    }

    private fun stopKeepAlive() {
        isKeepAliveActive = false
        mainHandler.removeCallbacks(keepAliveRunnable)
    }

    private fun sendMerkezKeepAlivePing() {
        networkExecutor.execute {
            try {
                val conn = (URL(MERKEZ_START_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("X-Kumanda-Token", KUMANDA_TOKEN)
                }
                val code = conn.responseCode
                Log.i(TAG, "Merkez keep-alive ping yanıtı: HTTP $code")
                conn.disconnect()
            } catch (e: Exception) {
                Log.e(TAG, "Merkez keep-alive ping hatası", e)
            }
        }
    }

    private fun setupControls() {
        btnRetry.setOnClickListener {
            useSoftwareDecoder = false
            softwareFallbackAttempted = false
            startStream(currentUrl)
        }

        btnRefresh.setOnClickListener {
            useSoftwareDecoder = false
            softwareFallbackAttempted = false
            startStream(currentUrl)
        }

        btnFullscreen.setOnClickListener { enterFullscreen() }
        btnExitFullscreen.setOnClickListener { exitFullscreen() }

        btnZoomControls.setOnClickListener { cycleZoom() }
        btnZoom.setOnClickListener { cycleZoom() }

        applyZoomState()
    }

    private fun cycleZoom() {
        zoomIndex = (zoomIndex + 1) % zoomModes.size
        applyZoomState()
    }

    private fun applyZoomState() {
        val (label, scale) = zoomModes[zoomIndex]
        btnZoomControls.text = label
        btnZoom.text = label

        if (scale < 0f) {
            playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            playerView.scaleX = 1.0f
            playerView.scaleY = 1.0f
        } else {
            playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            playerView.scaleX = scale
            playerView.scaleY = scale
        }

        if (isFullscreen) {
            tvZoomHint.text = label
            tvZoomHint.visibility = View.VISIBLE
            mainHandler.removeCallbacks(hideZoomHintRunnable)
            mainHandler.postDelayed(hideZoomHintRunnable, 1800)
        }
    }

    private val hideZoomHintRunnable = Runnable {
        tvZoomHint.visibility = View.GONE
    }

    private fun enterFullscreen() {
        if (isFullscreen) return
        isFullscreen = true

        val root = findViewById<ViewGroup>(android.R.id.content)
        val topLayout = root.getChildAt(0) as? ViewGroup ?: return

        hiddenViewsInFullscreen.clear()
        for (i in 0 until topLayout.childCount) {
            val child = topLayout.getChildAt(i)
            if (child !== fullscreenTopBar && child !== tvZoomHint && !containsView(child, playerView)) {
                hiddenViewsInFullscreen.add(child to child.visibility)
                child.visibility = View.GONE
            }
        }

        val currentParent = playerView.parent as? ViewGroup
        if (currentParent != null && currentParent !== root) {
            savedPlayerParent = currentParent
            savedPlayerIndex = currentParent.indexOfChild(playerView)
            savedPlayerParams = playerView.layoutParams
            currentParent.removeView(playerView)
            val fullParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            root.addView(playerView, fullParams)
        }

        fullscreenTopBar.bringToFront()
        fullscreenTopBar.visibility = View.VISIBLE
        tvZoomHint.bringToFront()

        hideSystemBars()
        applyZoomState()
        btnZoom.requestFocus()
    }

    private fun exitFullscreen() {
        if (!isFullscreen) return
        isFullscreen = false

        fullscreenTopBar.visibility = View.GONE
        tvZoomHint.visibility = View.GONE

        val root = findViewById<ViewGroup>(android.R.id.content)
        if (savedPlayerParent != null && playerView.parent === root) {
            root.removeView(playerView)
            val targetIndex = savedPlayerIndex.coerceIn(0, savedPlayerParent!!.childCount)
            savedPlayerParent!!.addView(playerView, targetIndex, savedPlayerParams)
            savedPlayerParent = null
        }

        hiddenViewsInFullscreen.forEach { (view, visibility) ->
            view.visibility = visibility
        }
        hiddenViewsInFullscreen.clear()

        showSystemBars()
        btnFullscreen.requestFocus()
    }

    private fun containsView(container: View, target: View): Boolean {
        if (container === target) return true
        if (container is ViewGroup) {
            for (i in 0 until container.childCount) {
                if (containsView(container.getChildAt(i), target)) return true
            }
        }
        return false
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                )
        }
    }

    private fun showSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.show(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && isFullscreen) {
            exitFullscreen()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun applyFocusStylingToAllButtons() {
        val allButtons = listOf(
            btnRetry,
            btnRefresh,
            btnZoomControls,
            btnFullscreen,
            btnZoom,
            btnExitFullscreen
        )
        allButtons.forEach { applyTvFocusStyle(it) }
    }

    private fun applyTvFocusStyle(button: MaterialButton) {
        val dp = resources.displayMetrics.density
        val normalBg = ColorStateList.valueOf(Color.parseColor("#1E293B"))
        val focusedBg = ColorStateList.valueOf(Color.parseColor("#0284C7"))
        val normalStroke = ColorStateList.valueOf(Color.parseColor("#475569"))
        val focusedStroke = ColorStateList.valueOf(Color.parseColor("#FFFFFF"))

        button.isFocusable = true
        button.isFocusableInTouchMode = true
        button.setTextColor(Color.WHITE)
        button.backgroundTintList = normalBg
        button.strokeColor = normalStroke
        button.strokeWidth = (1.5f * dp).toInt()

        button.setOnFocusChangeListener { v, hasFocus ->
            val btn = v as MaterialButton
            if (hasFocus) {
                btn.backgroundTintList = focusedBg
                btn.strokeColor = focusedStroke
                btn.strokeWidth = (3f * dp).toInt()
                btn.animate().scaleX(1.03f).scaleY(1.03f).setDuration(120).start()
            } else {
                btn.backgroundTintList = normalBg
                btn.strokeColor = normalStroke
                btn.strokeWidth = (1.5f * dp).toInt()
                btn.animate().scaleX(1.0f).scaleY(1.0f).setDuration(120).start()
            }
        }
    }

    private fun buildCameraButtons() {
        cameraButtonsContainer.removeAllViews()
        val cameras = listOf(
            "Merkez" to MERKEZ_URL,
            "Zirve" to ZIRVE_URL
        )

        cameras.forEach { (name, url) ->
            val button = MaterialButton(this).apply {
                text = name
                isAllCaps = false
                setOnClickListener { switchCamera(url, name) }
            }
            applyTvFocusStyle(button)
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * resources.displayMetrics.density).toInt()
            }
            cameraButtonsContainer.addView(button, params)
        }
    }

    private fun switchCamera(url: String, name: String) {
        currentUrl = url
        useSoftwareDecoder = false
        softwareFallbackAttempted = false
        tvStatus.text = "$name yükleniyor..."
        startStream(url)
    }

    private fun startStream(url: String) {
        if (url == MERKEZ_URL) {
            stopKeepAlive()
            releasePlayer()
            errorOverlay.visibility = View.GONE
            loadingIndicator.visibility = View.VISIBLE
            tvStatus.text = "Merkez yayın sunucusu uyandırılıyor..."

            networkExecutor.execute {
                var ok = false
                try {
                    val conn = (URL(MERKEZ_START_URL).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 5000
                        readTimeout = 5000
                        setRequestProperty("X-Kumanda-Token", KUMANDA_TOKEN)
                    }
                    val code = conn.responseCode
                    ok = code in 200..299
                    Log.i(TAG, "Merkez HLS tetikleme yanıtı: HTTP $code")
                    conn.disconnect()
                } catch (e: Exception) {
                    Log.e(TAG, "Merkez HLS tetikleme hatası", e)
                }

                // FFmpeg'in ilk .ts segmentini üretmesi için 5 saniye bekle
                Thread.sleep(5000)

                mainHandler.post {
                    if (currentUrl == MERKEZ_URL && !isFinishing && !isDestroyed) {
                        if (!ok) {
                            tvStatus.text = "Sunucu yanıt vermedi, yine de deneniyor..."
                        }
                        initializePlayer(url)
                        startKeepAlive()
                    }
                }
            }
        } else {
            stopKeepAlive()
            initializePlayer(url)
        }
    }

    private fun initializePlayer(url: String) {
        releasePlayer()
        errorOverlay.visibility = View.GONE
        loadingIndicator.visibility = View.VISIBLE

        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)

        if (useSoftwareDecoder) {
            Log.i(TAG, "Yazılımsal çözücü modu aktif: yalnızca c2.android / OMX.google seçilecek.")
            renderersFactory.setMediaCodecSelector { mimeType, requiresSecure, requiresTunneling ->
                val decoders = MediaCodecUtil.getDecoderInfos(
                    mimeType,
                    requiresSecure,
                    requiresTunneling
                )
                val softwareOnly = decoders.filter { decoder ->
                    decoder.name.startsWith("c2.android.") ||
                        decoder.name.startsWith("OMX.google.")
                }
                if (softwareOnly.isNotEmpty()) {
                    Log.i(TAG, "Seçilen yazılımsal çözücüler ($mimeType): ${softwareOnly.map { it.name }}")
                    softwareOnly
                } else {
                    Log.w(TAG, "Yazılımsal çözücü bulunamadı ($mimeType), varsayılan liste kullanılıyor: ${decoders.map { it.name }}")
                    decoders
                }
            }
        }

        player = ExoPlayer.Builder(this, renderersFactory).build().also { exoPlayer ->
            playerView.player = exoPlayer
            applyZoomState()

            val mediaItem = MediaItem.Builder()
                .setUri(Uri.parse(url))
                .setMimeType(MimeTypes.APPLICATION_M3U8)
                .build()

            exoPlayer.setMediaItem(mediaItem)
            exoPlayer.playWhenReady = true
            exoPlayer.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    when (playbackState) {
                        Player.STATE_BUFFERING -> {
                            loadingIndicator.visibility = View.VISIBLE
                            errorOverlay.visibility = View.GONE
                        }
                        Player.STATE_READY -> {
                            loadingIndicator.visibility = View.GONE
                            errorOverlay.visibility = View.GONE
                            val modeLabel = if (useSoftwareDecoder) "Yazılım (SW)" else "Donanım (HW)"
                            tvStatus.text = "Yayın aktif ($modeLabel)"
                        }
                        Player.STATE_ENDED, Player.STATE_IDLE -> {
                            loadingIndicator.visibility = View.GONE
                        }
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    Log.e(TAG, "Yayın hatası ($url), softwareMode=$useSoftwareDecoder", error)
                    loadingIndicator.visibility = View.GONE

                    if (!useSoftwareDecoder && !softwareFallbackAttempted) {
                        softwareFallbackAttempted = true
                        useSoftwareDecoder = true
                        Log.w(TAG, "Donanım çözücü başarısız, yazılımsal çözücüye geçiliyor...")
                        tvStatus.text = "Yazılımsal çözücü ile yeniden deneniyor..."
                        Toast.makeText(
                            this@MainActivity,
                            "Donanım çözücü desteklemiyor, yazılımsal çözücü deneniyor...",
                            Toast.LENGTH_SHORT
                        ).show()
                        initializePlayer(url)
                    } else {
                        errorOverlay.visibility = View.VISIBLE
                        tvError.text = "Yayın açılamadı: ${error.errorCodeName}"
                        tvStatus.text = "Yayın açılamadı: ${error.errorCodeName}"
                    }
                }
            })

            exoPlayer.prepare()
        }
    }

    private fun releasePlayer() {
        player?.let {
            it.stop()
            it.release()
        }
        player = null
    }

    override fun onStop() {
        super.onStop()
        stopKeepAlive()
        releasePlayer()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopKeepAlive()
        mainHandler.removeCallbacks(hideZoomHintRunnable)
        networkExecutor.shutdownNow()
        releasePlayer()
    }
}
