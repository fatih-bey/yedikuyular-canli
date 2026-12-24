package tr.com.fsconnect.yedikuyular

import android.annotation.SuppressLint
import android.app.UiModeManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.Log
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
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
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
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
import kotlin.math.roundToInt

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

    private var useSoftwareDecoder: Boolean = false

    private var zoomScale: Float = MIN_ZOOM
    private var panX: Float = 0f
    private var panY: Float = 0f
    private var observedVideoSurface: View? = null

    private lateinit var scaleGestureDetector: ScaleGestureDetector
    private lateinit var gestureDetector: GestureDetector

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
    private lateinit var tvZoomHint: TextView
    private lateinit var fullscreenTopBar: LinearLayout
    private lateinit var btnZoom: MaterialButton
    private lateinit var btnExitFullscreen: MaterialButton
    private lateinit var controlsSection: ScrollView
    private lateinit var tvStatus: TextView
    private lateinit var cameraButtonsContainer: LinearLayout
    private lateinit var btnRefresh: MaterialButton
    private lateinit var btnZoomControls: MaterialButton
    private lateinit var btnFullscreen: MaterialButton
    private lateinit var tvListInfo: TextView

    private val surfaceLayoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        updateZoomTransform()
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    if (!hasPlaybackError) {
                        showLoading(true)
                        val modeLabel = if (useSoftwareDecoder) " (Yazılım Modu)" else ""
                        tvStatus.text = "Yayın bağlanıyor: ${getCameraName(currentStreamUrl)}$modeLabel"
                    }
                }
                Player.STATE_READY -> {
                    showLoading(false)
                    hideError()
                    attachSurfaceLayoutListener()
                    updateZoomTransform()
                    val readyText = if (player?.playWhenReady == true) "Canlı" else "Duraklatıldı"
                    val modeLabel = if (useSoftwareDecoder) " (Yazılım)" else ""
                    tvStatus.text = "$readyText: ${getCameraName(currentStreamUrl)}$modeLabel"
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
                val modeLabel = if (useSoftwareDecoder) " (Yazılım)" else ""
                tvStatus.text = "$stateLabel: ${getCameraName(currentStreamUrl)}$modeLabel"
            }
            updateKeepScreenOn()
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "Yayın hatası (${currentStreamUrl}), softwareMode=$useSoftwareDecoder", error)

            val isDecoderError = error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED

            if (isDecoderError && !useSoftwareDecoder) {
                Log.w(TAG, "Donanım çözücü başarısız, yazılımsal çözücüye geçiliyor...")
                useSoftwareDecoder = true
                hasPlaybackError = false
                hideError()
                showLoading(true)
                tvStatus.text = "Alternatif çözücü deneniyor: ${getCameraName(currentStreamUrl)}"
                releasePlayer()
                initializePlayer()
                return
            }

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
        setupZoomBadgeStyle()
        setupInsets()
        setupBackNavigation()
        setupButtons()
        setupFocusHighlights()
        setupTouchZoom()

        playerContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateZoomTransform()
        }

        loadInitialCameras()

        val savedUrl = savedInstanceState?.getString(KEY_STREAM_URL)
        currentStreamUrl = if (!savedUrl.isNullOrBlank() && cameras.any { it.url == savedUrl }) {
            savedUrl
        } else {
            cameras.first().url
        }

        zoomScale = savedInstanceState?.getFloat(KEY_ZOOM_SCALE, MIN_ZOOM)
            ?.coerceIn(MIN_ZOOM, MAX_ZOOM) ?: MIN_ZOOM

        isFullscreen = savedInstanceState?.getBoolean(KEY_FULLSCREEN)
            ?: (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)

        renderCameraButtons()
        applyFullscreenUi(isFullscreen)
        updateZoomUi()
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
        detachSurfaceLayoutListener()
        networkExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_STREAM_URL, currentStreamUrl)
        outState.putBoolean(KEY_FULLSCREEN, isFullscreen)
        outState.putFloat(KEY_ZOOM_SCALE, zoomScale)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val isLandscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (!isTvDevice() && isLandscape != isFullscreen) {
            applyFullscreenUi(isLandscape)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val canPanWithRemote = isFullscreen &&
            zoomScale > ZOOM_ACTIVE_THRESHOLD &&
            errorOverlay.visibility != View.VISIBLE

        if (canPanWithRemote) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        panWithRemote(event.keyCode)
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER -> {
                    val focused = currentFocus
                    if (focused !== btnExitFullscreen && focused !== btnZoom && focused !== btnRetry) {
                        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                            cycleZoomPreset()
                            btnZoom.requestFocus()
                        }
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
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
        tvZoomHint = findViewById(R.id.tvZoomHint)
        fullscreenTopBar = findViewById(R.id.fullscreenTopBar)
        btnZoom = findViewById(R.id.btnZoom)
        btnExitFullscreen = findViewById(R.id.btnExitFullscreen)
        controlsSection = findViewById(R.id.controlsSection)
        tvStatus = findViewById(R.id.tvStatus)
        cameraButtonsContainer = findViewById(R.id.cameraButtonsContainer)
        btnRefresh = findViewById(R.id.btnRefresh)
        btnZoomControls = findViewById(R.id.btnZoomControls)
        btnFullscreen = findViewById(R.id.btnFullscreen)
        tvListInfo = findViewById(R.id.tvListInfo)
    }

    private fun setupZoomBadgeStyle() {
        tvZoomHint.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpToPx(16).toFloat()
            setColor(Color.parseColor("#B3000000"))
            setStroke(dpToPx(1), Color.parseColor("#55FFFFFF"))
        }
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
            val safeMargin = dpToPx(if (isTvDevice()) 24 else 12)

            val topBarLp = fullscreenTopBar.layoutParams as FrameLayout.LayoutParams
            topBarLp.topMargin = maxOf(safeMargin, insetTop)
            topBarLp.marginEnd = maxOf(safeMargin, insetRight)
            fullscreenTopBar.layoutParams = topBarLp

            val hintLp = tvZoomHint.layoutParams as FrameLayout.LayoutParams
            hintLp.topMargin = maxOf(safeMargin, insetTop)
            hintLp.marginStart = maxOf(safeMargin, insetLeft)
            tvZoomHint.layoutParams = hintLp
        } else {
            val pad = dpToPx(16)
            rootLayout.setPadding(
                insetLeft + pad,
                insetTop + pad,
                insetRight + pad,
                insetBottom + pad
            )

            val hintLp = tvZoomHint.layoutParams as FrameLayout.LayoutParams
            hintLp.topMargin = dpToPx(10)
            hintLp.marginStart = dpToPx(10)
            tvZoomHint.layoutParams = hintLp
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    zoomScale > ZOOM_ACTIVE_THRESHOLD -> resetZoom()
                    isFullscreen -> exitFullscreen()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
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
        btnZoom.setOnClickListener {
            cycleZoomPreset()
        }
        btnZoomControls.setOnClickListener {
            cycleZoomPreset()
        }
        btnFullscreen.setOnClickListener { enterFullscreen() }
        btnExitFullscreen.setOnClickListener { exitFullscreen() }
    }

    private fun setupFocusHighlights() {
        val standardControls = listOf(btnRefresh, btnZoomControls, btnFullscreen)
        standardControls.forEach { button ->
            button.setOnFocusChangeListener { _, _ ->
                updateActionControlStyles()
            }
        }
        btnZoom.setOnFocusChangeListener { _, _ ->
            updateFullscreenButtonStyles()
        }
        btnExitFullscreen.setOnFocusChangeListener { _, _ ->
            updateFullscreenButtonStyles()
        }
        btnRetry.setOnFocusChangeListener { _, hasFocus ->
            btnRetry.strokeColor = ColorStateList.valueOf(
                if (hasFocus) Color.WHITE else Color.TRANSPARENT
            )
            btnRetry.strokeWidth = if (hasFocus) dpToPx(focusStrokeDp()) else 0
        }
        updateActionControlStyles()
        updateFullscreenButtonStyles()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchZoom() {
        scaleGestureDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val prevScale = zoomScale
                    val newScale = (zoomScale * detector.scaleFactor).coerceIn(MIN_ZOOM, MAX_ZOOM)
                    if (prevScale > 0f && newScale != prevScale) {
                        val ratio = newScale / prevScale
                        zoomScale = newScale
                        if (zoomScale <= ZOOM_ACTIVE_THRESHOLD) {
                            zoomScale = MIN_ZOOM
                            panX = 0f
                            panY = 0f
                        } else {
                            panX *= ratio
                            panY *= ratio
                        }
                        updateZoomTransform()
                        updateZoomUi()
                    }
                    return true
                }
            }
        )

        gestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (playerView.isControllerFullyVisible) {
                        playerView.hideController()
                    } else {
                        playerView.showController()
                    }
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (zoomScale > 1.05f) {
                        resetZoom()
                    } else {
                        setZoomLevel(2.0f)
                    }
                    return true
                }

                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float
                ): Boolean {
                    if (zoomScale > ZOOM_ACTIVE_THRESHOLD && !scaleGestureDetector.isInProgress) {
                        panX -= distanceX
                        panY -= distanceY
                        updateZoomTransform()
                        return true
                    }
                    return false
                }
            }
        )

        playerView.setOnTouchListener { view, event ->
            if (isTvDevice()) {
                return@setOnTouchListener false
            }

            scaleGestureDetector.onTouchEvent(event)
            if (!scaleGestureDetector.isInProgress) {
                gestureDetector.onTouchEvent(event)
            }

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN,
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (zoomScale > ZOOM_ACTIVE_THRESHOLD || event.pointerCount > 1) {
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            true
        }
    }

    private fun cycleZoomPreset() {
        val nextPreset = ZOOM_PRESETS.firstOrNull { it > zoomScale + 0.05f } ?: MIN_ZOOM
        setZoomLevel(nextPreset)
    }

    private fun resetZoom() {
        setZoomLevel(MIN_ZOOM)
    }

    private fun setZoomLevel(targetScale: Float) {
        val clamped = targetScale.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val prevScale = zoomScale
        zoomScale = if (clamped <= ZOOM_ACTIVE_THRESHOLD) MIN_ZOOM else clamped

        if (zoomScale <= ZOOM_ACTIVE_THRESHOLD) {
            panX = 0f
            panY = 0f
        } else if (prevScale > 0f) {
            val ratio = zoomScale / prevScale
            panX *= ratio
            panY *= ratio
        }

        updateZoomTransform()
        updateZoomUi()

        if (isFullscreen && zoomScale > ZOOM_ACTIVE_THRESHOLD && errorOverlay.visibility != View.VISIBLE) {
            btnZoom.requestFocus()
        }
    }

    private fun panWithRemote(keyCode: Int) {
        val stepX = maxOf(dpToPx(36).toFloat(), playerContainer.width * 0.10f)
        val stepY = maxOf(dpToPx(36).toFloat(), playerContainer.height * 0.10f)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> panX -= stepX
            KeyEvent.KEYCODE_DPAD_LEFT -> panX += stepX
            KeyEvent.KEYCODE_DPAD_DOWN -> panY -= stepY
            KeyEvent.KEYCODE_DPAD_UP -> panY += stepY
        }
        updateZoomTransform()
    }

    private fun attachSurfaceLayoutListener() {
        val surface = playerView.videoSurfaceView ?: return
        if (observedVideoSurface !== surface) {
            detachSurfaceLayoutListener()
            observedVideoSurface = surface
            surface.addOnLayoutChangeListener(surfaceLayoutListener)
        }
        configureClippingForZoom(surface)
    }

    private fun detachSurfaceLayoutListener() {
        observedVideoSurface?.removeOnLayoutChangeListener(surfaceLayoutListener)
        observedVideoSurface = null
    }

    private fun configureClippingForZoom(surface: View) {
        var parent = surface.parent as? ViewGroup
        while (parent != null && parent !== rootLayout) {
            val shouldClip = (parent === playerContainer || parent === playerView)
            parent.clipChildren = shouldClip
            parent.clipToPadding = shouldClip
            parent = parent.parent as? ViewGroup
        }
    }

    private fun updateZoomTransform() {
        val surface = playerView.videoSurfaceView ?: return
        configureClippingForZoom(surface)

        val surfaceW = surface.width
        val surfaceH = surface.height
        val containerW = playerContainer.width
        val containerH = playerContainer.height

        if (surfaceW <= 0 || surfaceH <= 0 || containerW <= 0 || containerH <= 0) {
            return
        }

        val maxTx = maxOf(0f, (surfaceW * zoomScale - containerW) / 2f)
        val maxTy = maxOf(0f, (surfaceH * zoomScale - containerH) / 2f)

        panX = panX.coerceIn(-maxTx, maxTx)
        panY = panY.coerceIn(-maxTy, maxTy)

        surface.pivotX = surfaceW / 2f
        surface.pivotY = surfaceH / 2f
        surface.scaleX = zoomScale
        surface.scaleY = zoomScale
        surface.translationX = panX
        surface.translationY = panY
    }

    private fun updateZoomUi() {
        val label = "Zoom: ${formatZoomLabel(zoomScale)}"
        btnZoom.text = label
        btnZoomControls.text = label

        if (zoomScale > ZOOM_ACTIVE_THRESHOLD) {
            val zoomText = formatZoomLabel(zoomScale)
            tvZoomHint.text = if (isTvDevice()) {
                "Zoom $zoomText • Oklar: Gezin • OK: Değiştir • Geri: 1x"
            } else {
                "Zoom $zoomText • Kaydır • Çift dokun: 1x"
            }
            tvZoomHint.visibility = View.VISIBLE
        } else {
            tvZoomHint.visibility = View.GONE
        }

        updateActionControlStyles()
        updateFullscreenButtonStyles()
    }

    private fun formatZoomLabel(scale: Float): String {
        val tenths = (scale * 10f).roundToInt()
        return if (tenths % 10 == 0) {
            "${tenths / 10}x"
        } else {
            "${tenths / 10}.${tenths % 10}x"
        }
    }

    private fun updateActionControlStyles() {
        val strokeWidthFocus = dpToPx(focusStrokeDp())
        val isZoomActive = zoomScale > ZOOM_ACTIVE_THRESHOLD

        listOf(btnRefresh, btnZoomControls, btnFullscreen).forEach { button ->
            val focused = button.isFocused
            val activeZoomBtn = (button === btnZoomControls && isZoomActive)
            button.backgroundTintList = ColorStateList.valueOf(
                when {
                    activeZoomBtn -> Color.parseColor("#1E88E5")
                    focused -> Color.parseColor("#2E2E2E")
                    else -> Color.TRANSPARENT
                }
            )
            button.setTextColor(
                if (activeZoomBtn || focused) Color.WHITE else Color.parseColor("#E0E0E0")
            )
            button.strokeColor = ColorStateList.valueOf(
                if (focused) Color.WHITE else if (activeZoomBtn) Color.parseColor("#64B5F6") else Color.parseColor("#424242")
            )
            button.strokeWidth = if (focused) strokeWidthFocus else dpToPx(1)
        }
    }

    private fun updateFullscreenButtonStyles() {
        val strokeWidthFocus = dpToPx(focusStrokeDp())
        val isZoomActive = zoomScale > ZOOM_ACTIVE_THRESHOLD

        val zoomFocused = btnZoom.isFocused
        btnZoom.backgroundTintList = ColorStateList.valueOf(
            when {
                isZoomActive -> Color.parseColor("#CC1E88E5")
                zoomFocused -> Color.parseColor("#CC333333")
                else -> Color.parseColor("#B3000000")
            }
        )
        btnZoom.strokeColor = ColorStateList.valueOf(
            when {
                zoomFocused -> Color.WHITE
                isZoomActive -> Color.parseColor("#90CAF9")
                else -> Color.parseColor("#88FFFFFF")
            }
        )
        btnZoom.strokeWidth = if (zoomFocused) strokeWidthFocus else dpToPx(1)

        val exitFocused = btnExitFullscreen.isFocused
        btnExitFullscreen.backgroundTintList = ColorStateList.valueOf(
            if (exitFocused) Color.parseColor("#CC333333") else Color.parseColor("#B3000000")
        )
        btnExitFullscreen.strokeColor = ColorStateList.valueOf(
            if (exitFocused) Color.WHITE else Color.parseColor("#88FFFFFF")
        )
        btnExitFullscreen.strokeWidth = if (exitFocused) strokeWidthFocus else dpToPx(1)
    }

    private fun refreshListAndStream() {
        useSoftwareDecoder = false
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
                    setRequestProperty("User-Agent", "YedikuyularCanli/1.3")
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
                isFocusable = true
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
                setOnFocusChangeListener { _, _ ->
                    updateCameraButtonStyles()
                }
            }
            cameraButtonsContainer.addView(button)
            cameraButtons.add(camera to button)
        }

        updateCameraButtonStyles()
    }

    private fun initializePlayer() {
        if (player != null) return

        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)

        if (useSoftwareDecoder) {
            renderersFactory.setMediaCodecSelector { mimeType, requiresSecure, requiresTunneling ->
                val decoders = MediaCodecUtil.getDecoderInfos(mimeType, requiresSecure, requiresTunneling)
                decoders.sortedBy { decoder ->
                    if (decoder.name.startsWith("c2.android.") || decoder.name.startsWith("OMX.google.")) 0 else 1
                }
            }
        }

        val exoPlayer = ExoPlayer.Builder(this, renderersFactory).build().also {
            it.addListener(playerListener)
        }
        player = exoPlayer
        playerView.player = exoPlayer
        attachSurfaceLayoutListener()

        playStream(currentStreamUrl, forceReload = true)
    }

    private fun releasePlayer() {
        detachSurfaceLayoutListener()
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

        if (!isSameStream) {
            resetZoom()
            if (useSoftwareDecoder) {
                useSoftwareDecoder = false
                releasePlayer()
                initializePlayer()
                return
            }
        }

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
            .setUserAgent("Mozilla/5.0 (Linux; Android) YedikuyularCanli/1.3")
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
        if (!isTvDevice()) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    private fun exitFullscreen() {
        applyFullscreenUi(false)
        if (!isTvDevice()) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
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
            fullscreenTopBar.visibility = View.VISIBLE

            params.height = ViewGroup.LayoutParams.MATCH_PARENT
            params.weight = 1f
            playerContainer.layoutParams = params

            controller.hide(WindowInsetsCompat.Type.systemBars())
            btnZoom.post {
                if (isFullscreen && errorOverlay.visibility != View.VISIBLE) {
                    btnZoom.requestFocus()
                }
            }
        } else {
            headerSection.visibility = View.VISIBLE
            controlsSection.visibility = View.VISIBLE
            fullscreenTopBar.visibility = View.GONE

            params.height = dpToPx(230)
            params.weight = 0f
            playerContainer.layoutParams = params

            controller.show(WindowInsetsCompat.Type.systemBars())
            if (isTvDevice()) {
                val target = cameraButtons.firstOrNull { it.first.url == currentStreamUrl }?.second ?: btnFullscreen
                target.post { if (!isFullscreen) target.requestFocus() }
            }
        }

        updateRootPadding()
        ViewCompat.requestApplyInsets(rootLayout)
        playerContainer.post { updateZoomTransform() }
    }

    private fun updateCameraButtonStyles() {
        cameraButtons.forEach { (camera, button) ->
            val isActive = camera.url == currentStreamUrl
            applyCameraButtonStyle(button, camera.name, isActive, button.isFocused)
        }
    }

    private fun applyCameraButtonStyle(
        button: MaterialButton,
        title: String,
        isActive: Boolean,
        isFocused: Boolean
    ) {
        if (isActive) {
            button.text = "● $title"
            button.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#1E88E5"))
            button.setTextColor(Color.WHITE)
            button.strokeColor = ColorStateList.valueOf(
                if (isFocused) Color.WHITE else Color.TRANSPARENT
            )
            button.strokeWidth = if (isFocused) dpToPx(focusStrokeDp()) else 0
        } else {
            button.text = title
            button.backgroundTintList = ColorStateList.valueOf(
                if (isFocused) Color.parseColor("#333333") else Color.parseColor("#242424")
            )
            button.setTextColor(if (isFocused) Color.WHITE else Color.parseColor("#E0E0E0"))
            button.strokeColor = ColorStateList.valueOf(
                if (isFocused) Color.WHITE else Color.parseColor("#424242")
            )
            button.strokeWidth = if (isFocused) dpToPx(focusStrokeDp()) else dpToPx(1)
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
        if (isTvDevice() || isFullscreen) {
            btnRetry.post {
                if (errorOverlay.visibility == View.VISIBLE) {
                    btnRetry.requestFocus()
                }
            }
        }
    }

    private fun hideError() {
        val wasVisible = errorOverlay.visibility == View.VISIBLE
        errorOverlay.visibility = View.GONE
        if (wasVisible && isFullscreen) {
            btnZoom.post {
                if (isFullscreen && errorOverlay.visibility != View.VISIBLE) {
                    btnZoom.requestFocus()
                }
            }
        }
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

    private fun isTvDevice(): Boolean {
        val uiModeManager = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        return uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
    }

    private fun focusStrokeDp(): Int = if (isTvDevice()) 3 else 2

    private fun dpToPx(dp: Int): Int =
        (dp * resources.displayMetrics.density).toInt()

    private companion object {
        const val TAG = "YedikuyularCam"
        const val KEY_STREAM_URL = "key_stream_url"
        const val KEY_FULLSCREEN = "key_fullscreen"
        const val KEY_ZOOM_SCALE = "key_zoom_scale"

        const val MIN_ZOOM = 1.0f
        const val MAX_ZOOM = 4.0f
        const val ZOOM_ACTIVE_THRESHOLD = 1.01f
        val ZOOM_PRESETS = floatArrayOf(1.0f, 1.5f, 2.0f, 3.0f)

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
