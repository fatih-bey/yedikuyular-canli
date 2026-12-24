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

    // Yazılımsal çözücü (software decoder) fallback bayrağı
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
                    tvStatus.text = "\$readyText: ${getCameraName(currentStreamUrl)}$modeLabel"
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
                tvStatus.text = "\$stateLabel: ${getCameraName(currentStreamUrl)}$modeLabel"
            }
            updateKeepScreenOn()
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "Yayın hatası (${currentStreamUrl}), softwareMode=$useSoftwareDecoder", error)

            // Chromecast HD gibi donanım çözücüsü yetmeyen cihazlarda otomatik yazılım çözücüye geç
            val isDecoderError = error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED

            if (isDecoderError && !useSoftwareDecoder) {
                Log.w(TAG, "Donanım çözücü başarısız, yazılımsal çözücüye geçiliyor...")
                useSoftwareDecoder = true
                hasPlaybackError = false
                hideError()
                showLoading(true)
                tvStatus.text = "Alternatif çözücü deneniyor: \${getCameraName(currentStreamUrl)}"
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
            KeyEvent.KEYCODE_DPAD_
