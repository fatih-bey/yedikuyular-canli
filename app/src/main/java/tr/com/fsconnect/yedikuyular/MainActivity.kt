package tr.com.fsconnect.yedikuyular

import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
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

    private val mainHandler = Handler(Looper.getMainLooper())
    private val networkExecutor = Executors.newSingleThreadExecutor()

    companion object {
        private const val TAG = "YedikuyularCam"
        private const val MERKEZ_URL = "https://fsconnect.com.tr/hls/yedikuyular/playlist.m3u8"
        private const val MERKEZ_START_URL = "https://kumanda.fsconnect.com.tr/yedikuyular/baslat"
        private const val KUMANDA_TOKEN = "b10e0502ab92172d6c6f85256c320c5174d0e7a7195e8101"
        private const val ZIRVE_URL = "https://camstream.kahramanmaras.bel.tr/live/yedikuyularzirve.stream/playlist.m3u8"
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

        tvListInfo.text = "2 kamera hazır (Merkez / Zirve)"
        startStream(currentUrl)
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
                    }
                }
            }
        } else {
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
        releasePlayer()
    }

    override fun onDestroy() {
        super.onDestroy()
        networkExecutor.shutdownNow()
        releasePlayer()
    }
}
