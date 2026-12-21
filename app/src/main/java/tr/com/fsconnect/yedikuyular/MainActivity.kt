package tr.com.fsconnect.yedikuyular

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.ui.PlayerView
import com.google.android.material.button.MaterialButton
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.cert.CertPathValidatorException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import javax.net.ssl.SSLHandshakeException

@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {

    private data class CameraItem(
        val name: String,
        val url: String
    )

    private var player: ExoPlayer? = null
    private var cameras: List<CameraItem> = DEFAULT_CAMERAS
    private var currentStreamUrl: String = DEFAULT_CAMERAS.first().url
    private var isFullscreen: Boolean = false
    private var hasPlaybackError: Boolean = false
    private var hasCachedList: Boolean = false

    private val cameraButtons = mutableListOf<Pair<CameraItem, MaterialButton>>()
    private val networkExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var isFetchingCameras: Boolean = false

    @Volatile
    private var pendingReloadAfterFetch: Boolean = false

    private var insetLeft = 0
    private var insetTop = 0
    private var insetRight = 0
    private var insetBottom = 0

    private lateinit var rootLayout: LinearLayout
    private lateinit var headerSection: LinearLayout
    private lateinit var playerContainer: FrameLayout
    private lateinit var playerView: PlayerView
    private lateinit var loadingIndicator: ProgressBar
    private lateinit var errorOverlay: LinearLayout
    private lateinit var tvError: TextView
    private lateinit var btnRetry: MaterialButton
    private lateinit var btnExitFullscreen: MaterialButton
    private lateinit var controlsSection: ScrollView
    private lateinit var tvStatus: TextView
    private lateinit var cameraButtonsContainer: LinearLayout
    private lateinit var btnRefresh: MaterialButton
    private lateinit var btnFullscreen: MaterialButton
    private lateinit var tvListInfo: TextView

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    if (!hasPlaybackError) {
                        showLoading(true)
                        tvStatus.text = "Yayın bağlanıyor: ${getCameraName(currentStreamUrl)}"
                    }
                }
                Player.STATE_READY -> {
                    showLoading(false)
                    hideError()
                    val readyText = if (player?.playWhenReady == true) "Canlı" else "Duraklatıldı"
                    tvStatus.text = "$readyText: ${getCameraName(currentStreamUrl)}"
                }
                Player.STATE_ENDED -> {
                    showLoading(false)
                    hasPlaybackError = true
                    showError("Canlı yayın akışı sona erdi. Tekrar bağlanmak için Yenile'ye dokunun.")
                }
                Player.STATE_IDLE -> {
                    showLoading(false)
                }
            }
            updateKeepScreenOn()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (player?.playbackState == Player.STATE_READY) {
                val stateLabel = if (playWhenReady) "Canlı" else "Duraklatıldı"
                tvStatus.text = "$stateLabel: ${getCameraName(currentStreamUrl)}"
            }
            updateKeepScreenOn()
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "Yayın hatası (${currentStreamUrl})", error)
            hasPlaybackError = true
            showLoading(false)
            showError(formatErrorMessage(error))
            updateKeepScreenOn()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        setContentView(R.layout.activity_main)

        bindViews()
        setupInsets()
        setupBackNavigation()
        setupButtons()

        loadInitialCameras()

        val savedUrl = savedInstanceState?.getString(KEY_STREAM_URL)
        currentStreamUrl = if (!savedUrl.isNullOrBlank() && cameras.any { it.url == savedUrl }) {
            savedUrl
        } else {
            cameras.first().url
        }

        isFullscreen = savedInstanceState?.getBoolean(KEY_FULLSCREEN)
            ?: (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)

        renderCameraButtons()
        applyFullscreenUi(isFullscreen)
    }

    override fun onStart() {
        super.onStart()
        initializePlayer()
        fetchCamerasFromGitHub(reloadPlayerAfterUpdate = false)
    }

    override fun onStop() {
        super.onStop()
        releasePlayer()
    }

    override fun onDestroy() {
        networkExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_STREAM_URL, currentStreamUrl)
        outState.putBoolean(KEY_FULLSCREEN, isFullscreen)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val isLandscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (isLandscape != isFullscreen) {
            applyFullscreenUi(isLandscape)
        }
    }

    private fun bindViews() {
        rootLayout = findViewById(R.id.rootLayout)
        headerSection = findViewById(R.id.headerSection)
        playerContainer = findViewById(R.id.playerContainer)
        playerView = findViewById(R.id.playerView)
        loadingIndicator = findViewById(R.id.loadingIndicator)
        errorOverlay = findViewById(R.id.errorOverlay)
        tvError = findViewById(R.id.tvError)
        btnRetry = findViewById(R.id.btnRetry)
        btnExitFullscreen = findViewById(R.id.btnExitFullscreen)
        controlsSection = findViewById(R.id.controlsSection)
        tvStatus = findViewById(R.id.tvStatus)
        cameraButtonsContainer = findViewById(R.id.cameraButtonsContainer)
        btnRefresh = findViewById(R.id.btnRefresh)
        btnFullscreen = findViewById(R.id.btnFullscreen)
        tvListInfo = findViewById(R.id.tvListInfo)
    }

    private fun setupInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { _, windowInsets ->
            val systemBars = windowInsets.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars()
            )
            val cutout = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
            insetLeft = maxOf(systemBars.left, cutout.left)
            insetTop = maxOf(systemBars.top, cutout.top)
            insetRight = maxOf(systemBars.right, cutout.right)
            insetBottom = maxOf(systemBars.bottom, cutout.bottom)
            updateRootPadding()
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun updateRootPadding() {
        if (isFullscreen) {
            rootLayout.setPadding(0, 0, 0, 0)
            val exitLp = btnExitFullscreen.layoutParams as FrameLayout.LayoutParams
            exitLp.topMargin = maxOf(dpToPx(12), insetTop)
            exitLp.marginEnd = maxOf(dpToPx(12), insetRight)
            btnExitFullscreen.layoutParams = exitLp
        } else {
            val pad = dpToPx(16)
            rootLayout.setPadding(
                insetLeft + pad,
                insetTop + pad,
                insetRight + pad,
                insetBottom + pad
            )
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isFullscreen) {
                    exitFullscreen()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun setupButtons() {
        btnRefresh.setOnClickListener {
            refreshListAndStream()
        }
        btnRetry.setOnClickListener {
            refreshListAndStream()
        }
        btnFullscreen.setOnClickListener { enterFullscreen() }
        btnExitFullscreen.setOnClickListener { exitFullscreen() }
    }

    private fun refreshListAndStream() {
        hasPlaybackError = false
        hideError()
        showLoading(true)
        tvStatus.text = "Kamera listesi kontrol ediliyor..."
        fetchCamerasFromGitHub(reloadPlayerAfterUpdate = true)
    }

    private fun loadInitialCameras() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cachedJson = prefs.getString(KEY_CACHED_JSON, null)
        val parsedCache = if (!cachedJson.isNullOrBlank()) parseCameraList(cachedJson) else emptyList()

        if (parsedCache.isNotEmpty()) {
            cameras = parsedCache
            hasCachedList = true
            tvListInfo.text = "Liste: Önbellek • ${cameras.size} kamera"
        } else {
            cameras = DEFAULT_CAMERAS
            hasCachedList = false
            tvListInfo.text = "Liste: Varsayılan • ${cameras.size} kamera"
        }
    }

    private fun saveCachedJson(rawJson: String) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CACHED_JSON, rawJson)
            .apply()
        hasCachedList = true
    }

    private fun fetchCamerasFromGitHub(reloadPlayerAfterUpdate: Boolean) {
        if (isFetchingCameras) {
            if (reloadPlayerAfterUpdate) {
                pendingReloadAfterFetch = true
                btnRefresh.isEnabled = false
                btnRetry.isEnabled = false
            }
            return
        }

        if (networkExecutor.isShutdown) {
            if (reloadPlayerAfterUpdate) {
                playStream(currentStreamUrl, forceReload = true)
            }
            return
        }

        isFetchingCameras = true
        pendingReloadAfterFetch = reloadPlayerAfterUpdate
        tvListInfo.text = "GitHub kamera listesi kontrol ediliyor..."
        if (reloadPlayerAfterUpdate) {
            btnRefresh.isEnabled = false
            btnRetry.isEnabled = false
        }

        networkExecutor.execute {
            var fetchedCameras: List<CameraItem>? = null
            var rawJson: String? = null

            try {
                val requestUrl = URL("$CAMERA_LIST_URL?t=${System.currentTimeMillis()}")
                val connection = (requestUrl.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 6_000
                    readTimeout = 6_000
                    useCaches = false
                    setRequestProperty("Cache-Control", "no-cache, no-store, must-revalidate")
                    setRequestProperty("Pragma", "no-cache")
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", "YedikuyularCanli/1.1")
                }

                try {
                    val responseCode = connection.responseCode
                    if (responseCode in 200..299) {
                        val body = connection.inputStream
                            .bufferedReader(Charsets.UTF_8)
                            .use { it.readText() }
                        val parsed = parseCameraList(body)
                        if (parsed.isNotEmpty()) {
                            fetchedCameras = parsed
                            rawJson = body
                        } else {
                            Log.w(TAG, "kameralar.json boş veya geçersiz")
                        }
                    } else {
                        Log.w(TAG, "kameralar.json HTTP hata: $responseCode")
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (e: Exception) {
                Log.w(TAG, "kameralar.json indirilemedi", e)
            }

            runOnUiThread {
                val shouldReload = pendingReloadAfterFetch
                pendingReloadAfterFetch = false
                isFetchingCameras = false

                if (isFinishing || isDestroyed) return@runOnUiThread

                btnRefresh.isEnabled = true
                btnRetry.isEnabled = true

                val newCameras = fetchedCameras
                val validJson = rawJson

                if (newCameras != null && validJson != null) {
                    saveCachedJson(validJson)
                    val previousList = cameras
                    cameras = newCameras
                    val currentStillExists = cameras.any { it.url == currentStreamUrl }
                    val listChanged = cameras != previousList

                    if (!currentStillExists) {
                        currentStreamUrl = cameras.first().url
                    }

                    if (listChanged || cameraButtons.isEmpty()) {
                        renderCameraButtons()
                    } else {
                        updateCameraButtonStyles()
                    }

                    val timeText = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
                    tvListInfo.text = "Liste: GitHub güncel • ${cameras.size} kamera ($timeText)"

                    if (!currentStillExists || shouldReload) {
                        playStream(currentStreamUrl, forceReload = true)
                    }
                } else {
                    val sourceLabel = if (hasCachedList) "önbellek" else "varsayılan"
                    tvListInfo.text = "Liste güncellenemedi ($sourceLabel kullanılıyor)"
                    if (shouldReload) {
                        playStream(currentStreamUrl, forceReload = true)
                    }
                }
            }
        }
    }

    private fun parseCameraList(jsonText: String): List<CameraItem> {
        val cleaned = jsonText.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) return emptyList()

        return try {
            val jsonArray = if (cleaned.startsWith("[")) {
                JSONArray(cleaned)
            } else {
                JSONObject(cleaned).optJSONArray("cameras") ?: return emptyList()
            }

            val result = mutableListOf<CameraItem>()
            val seenUrls = mutableSetOf<String>()

            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.optJSONObject(i) ?: continue
                val url = obj.optString("url", "").trim()
                val isValidUrl = url.startsWith("https://", ignoreCase = true) ||
                    url.startsWith("http://", ignoreCase = true)
                if (!isValidUrl || !seenUrls.add(url)) continue

                val rawName = obj.optString("name", "").trim()
                val name = if (rawName.isNotEmpty()) rawName else "Kamera ${result.size + 1}"
                result.add(CameraItem(name = name, url = url))
            }

            result
        } catch (e: Exception) {
            Log.w(TAG, "JSON ayrıştırma hatası", e)
            emptyList()
        }
    }

    private fun renderCameraButtons() {
        cameraButtonsContainer.removeAllViews()
        cameraButtons.clear()

        cameras.forEachIndexed { index, camera ->
            val button = MaterialButton(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (index > 0) {
                        topMargin = dpToPx(8)
                    }
                }
                gravity = Gravity.CENTER
                isAllCaps = false
                textSize = 15f
                cornerRadius = dpToPx(12)
                insetTop = 0
                insetBottom = 0
                minHeight = dpToPx(48)
                setPadding(dpToPx(16), dpToPx(12), dpToPx(16), dpToPx(12))
                setOnClickListener {
                    playStream(camera.url)
                }
            }
            cameraButtonsContainer.addView(button)
            cameraButtons.add(camera to button)
        }

        updateCameraButtonStyles()
    }

    private fun initializePlayer() {
        if (player != null) return

        val exoPlayer = ExoPlayer.Builder(this).build().also {
            it.addListener(playerListener)
        }
        player = exoPlayer
        playerView.player = exoPlayer

        playStream(currentStreamUrl, forceReload = true)
    }

    private fun releasePlayer() {
        player?.let {
            it.removeListener(playerListener)
            it.release()
        }
        player = null
        playerView.player = null
        playerView.keepScreenOn = false
    }

    private fun playStream(url: String, forceReload: Boolean = false) {
        val isSameStream = url == currentStreamUrl
        currentStreamUrl = url
        updateCameraButtonStyles()

        val exoPlayer = player ?: run {
            initializePlayer()
            return
        }

        if (isSameStream && !forceReload && !hasPlaybackError && exoPlayer.playbackState != Player.STATE_IDLE) {
            return
        }

        hasPlaybackError = false
        hideError()
        showLoading(true)
        tvStatus.text = "Yayın bağlanıyor: ${getCameraName(url)}"

        exoPlayer.setMediaSource(buildHlsMediaSource(url))
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
        updateKeepScreenOn()
    }

    private fun buildHlsMediaSource(url: String): HlsMediaSource {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("Mozilla/5.0 (Linux; Android) YedikuyularCanli/1.1")
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(15_000)
            .setAllowCrossProtocolRedirects(true)

        val mediaItem = MediaItem.Builder()
            .setUri(url)
            .setMimeType(MimeTypes.APPLICATION_M3U8)
            .build()

        return HlsMediaSource.Factory(httpFactory).createMediaSource(mediaItem)
    }

    private fun enterFullscreen() {
        applyFullscreenUi(true)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    private fun exitFullscreen() {
        applyFullscreenUi(false)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }

    private fun applyFullscreenUi(fullscreen: Boolean) {
        isFullscreen = fullscreen
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        val params = playerContainer.layoutParams as LinearLayout.LayoutParams
        if (fullscreen) {
            headerSection.visibility = View.GONE
            controlsSection.visibility = View.GONE
            btnExitFullscreen.visibility = View.VISIBLE

            params.height = ViewGroup.LayoutParams.MATCH_PARENT
            params.weight = 1f
            playerContainer.layoutParams = params

            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            headerSection.visibility = View.VISIBLE
            controlsSection.visibility = View.VISIBLE
            btnExitFullscreen.visibility = View.GONE

            params.height = dpToPx(230)
            params.weight = 0f
            playerContainer.layoutParams = params

            controller.show(WindowInsetsCompat.Type.systemBars())
        }

        updateRootPadding()
        ViewCompat.requestApplyInsets(rootLayout)
    }

    private fun updateCameraButtonStyles() {
        cameraButtons.forEach { (camera, button) ->
            val isActive = camera.url == currentStreamUrl
            applyCameraButtonStyle(button, camera.name, isActive)
        }
    }

    private fun applyCameraButtonStyle(button: MaterialButton, title: String, isActive: Boolean) {
        if (isActive) {
            button.text = "● $title"
            button.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#1E88E5"))
            button.setTextColor(Color.WHITE)
            button.strokeWidth = 0
        } else {
            button.text = title
            button.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#242424"))
            button.setTextColor(Color.parseColor("#E0E0E0"))
            button.strokeColor = ColorStateList.valueOf(Color.parseColor("#424242"))
            button.strokeWidth = dpToPx(1)
        }
    }

    private fun updateKeepScreenOn() {
        val exo = player
        playerView.keepScreenOn = exo != null &&
            exo.playWhenReady &&
            (exo.playbackState == Player.STATE_READY || exo.playbackState == Player.STATE_BUFFERING)
    }

    private fun showLoading(visible: Boolean) {
        loadingIndicator.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun showError(message: String) {
        tvError.text = message
        errorOverlay.visibility = View.VISIBLE
        tvStatus.text = "Bağlantı hatası: ${getCameraName(currentStreamUrl)}"
    }

    private fun hideError() {
        errorOverlay.visibility = View.GONE
    }

    private fun getCameraName(url: String): String =
        cameras.firstOrNull { it.url == url }?.name ?: "Kamera"

    private fun formatErrorMessage(error: PlaybackException): String {
        val httpError = findCause(error, HttpDataSource.InvalidResponseCodeException::class.java)
        if (httpError != null) {
            return "Yayın sunucusu hata döndürdü (HTTP ${httpError.responseCode})."
        }

        if (findCause(error, SSLHandshakeException::class.java) != null ||
            findCause(error, CertPathValidatorException::class.java) != null
        ) {
            return "Sunucu SSL sertifikası doğrulanamadı."
        }

        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                "İnternet bağlantısı kurulamadı veya sunucu zaman aşımına uğradı."
            PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED ->
                "Yayın şifresiz (HTTP) adrese yönlendirildiği için güvenlik politikası tarafından engellendi."
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ->
                "Yayın listesi (.m3u8) okunamadı. Kamera geçici olarak kapalı olabilir."
            else ->
                "Yayın açılamadı (${error.errorCodeName})."
        }
    }

    private fun <T : Throwable> findCause(throwable: Throwable?, target: Class<T>): T? {
        var current = throwable
        while (current != null) {
            if (target.isInstance(current)) {
                return target.cast(current)
            }
            current = current.cause
        }
        return null
    }

    private fun dpToPx(dp: Int): Int =
        (dp * resources.displayMetrics.density).toInt()

    private companion object {
        const val TAG = "YedikuyularCam"
        const val KEY_STREAM_URL = "key_stream_url"
        const val KEY_FULLSCREEN = "key_fullscreen"

        const val PREFS_NAME = "yedikuyular_prefs"
        const val KEY_CACHED_JSON = "cached_cameras_json"

        const val CAMERA_LIST_URL =
            "https://raw.githubusercontent.com/fatih-bey/yedikuyular-canli/main/kameralar.json"

        val DEFAULT_CAMERAS = listOf(
            CameraItem(
                name = "Kayak Merkezi (Merkez)",
                url = "https://camstream.kahramanmaras.bel.tr/live/yedikuyular.stream/playlist.m3u8"
            ),
            CameraItem(
                name = "Kayak Merkezi Zirve",
                url = "https://camstream.kahramanmaras.bel.tr/live/yedikuyularzirve.stream/playlist.m3u8"
            )
        )
    }
}
