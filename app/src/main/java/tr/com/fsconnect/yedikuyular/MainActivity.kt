package tr.com.fsconnect.yedikuyularcanli

import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.Button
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

@UnstableApi
class MainActivity : AppCompatActivity() {

    private lateinit var playerView: PlayerView
    private lateinit var progressBar: ProgressBar
    private lateinit var statusText: TextView
    private lateinit var btnMerkez: Button
    private lateinit var btnZirve: Button
    private lateinit var btnYenile: Button

    private var player: ExoPlayer? = null
    private var currentUrl: String = MERKEZ_URL
    private var useSoftwareDecoder: Boolean = false
    private var softwareFallbackAttempted: Boolean = false

    companion object {
        private const val TAG = "YedikuyularCam"
        private const val MERKEZ_URL = "https://camstream.kahramanmaras.bel.tr/live/yedikuyular.stream/playlist.m3u8"
        private const val ZIRVE_URL = "https://camstream.kahramanmaras.bel.tr/live/yedikuyularzirve.stream/playlist.m3u8"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        playerView = findViewById(R.id.player_view)
        progressBar = findViewById(R.id.progress_bar)
        statusText = findViewById(R.id.status_text)
        btnMerkez = findViewById(R.id.btn_merkez)
        btnZirve = findViewById(R.id.btn_zirve)
        btnYenile = findViewById(R.id.btn_yenile)

        btnMerkez.setOnClickListener { switchCamera(MERKEZ_URL, "Merkez") }
        btnZirve.setOnClickListener { switchCamera(ZIRVE_URL, "Zirve") }
        btnYenile.setOnClickListener {
            useSoftwareDecoder = false
            softwareFallbackAttempted = false
            initializePlayer(currentUrl)
        }

        initializePlayer(currentUrl)
    }

    private fun switchCamera(url: String, name: String) {
        currentUrl = url
        useSoftwareDecoder = false
        softwareFallbackAttempted = false
        statusText.text = "$name yükleniyor..."
        initializePlayer(url)
    }

    private fun initializePlayer(url: String) {
        releasePlayer()
        progressBar.visibility = View.VISIBLE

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
                            progressBar.visibility = View.VISIBLE
                        }
                        Player.STATE_READY -> {
                            progressBar.visibility = View.GONE
                            val modeLabel = if (useSoftwareDecoder) "Yazılım (SW)" else "Donanım (HW)"
                            statusText.text = "Yayın aktif ($modeLabel)"
                        }
                        Player.STATE_ENDED, Player.STATE_IDLE -> {
                            progressBar.visibility = View.GONE
                        }
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    Log.e(TAG, "Yayın hatası ($url), softwareMode=$useSoftwareDecoder", error)
                    progressBar.visibility = View.GONE

                    if (!useSoftwareDecoder && !softwareFallbackAttempted) {
                        softwareFallbackAttempted = true
                        useSoftwareDecoder = true
                        Log.w(TAG, "Donanım çözücü başarısız, yazılımsal çözücüye geçiliyor...")
                        statusText.text = "Yazılımsal çözücü ile yeniden deneniyor..."
                        Toast.makeText(
                            this@MainActivity,
                            "Donanım çözücü desteklemiyor, yazılımsal çözücü deneniyor...",
                            Toast.LENGTH_SHORT
                        ).show()
                        initializePlayer(url)
                    } else {
                        statusText.text = "Yayın açılamadı: ${error.errorCodeName}"
                        Toast.makeText(
                            this@MainActivity,
                            "Yayın açılamadı (${error.errorCodeName})",
                            Toast.LENGTH_LONG
                        ).show()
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
        releasePlayer()
    }
}
