package com.omnisync.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private val receiverRunning = AtomicBoolean(false)
    private val heartbeatRunning = AtomicBoolean(false)
    private var videoDelayMs: Long = 120L
    private var bufferMs: Int = 80

    private lateinit var statusView: TextView
    private lateinit var delayLabel: TextView
    private lateinit var bufferLabel: TextView
    private lateinit var ipInput: EditText
    private lateinit var playerView: PlayerView

    private val pickVideoLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        startPlayer(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 36, 36, 36)
        }

        val title = TextView(this).apply {
            text = "OmniSync Player v0.4 (Interactive)"
            textSize = 22f
        }

        statusView = TextView(this).apply {
            text = "Status: Ready | Port UDP: 50005"
            textSize = 14f
            setPadding(0, 12, 0, 18)
        }

        ipInput = EditText(this).apply {
            hint = "Phone Hotspot IP (e.g. 192.168.43.1)"
            setText("192.168.43.1")
        }

        val btnPickVideo = Button(this).apply {
            text = "TV Mode: Pick Video & Start Heartbeat"
            setOnClickListener {
                startHeartbeat(ipInput.text.toString().trim())
                pickVideoLauncher.launch("video/*")
            }
        }

        delayLabel = TextView(this).apply {
            text = "Video Delay (TV Sync): ${videoDelayMs} ms"
            setPadding(0, 16, 0, 4)
        }

        val delaySeek = SeekBar(this).apply {
            max = 800
            progress = videoDelayMs.toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    videoDelayMs = progress.toLong()
                    delayLabel.text = "Video Delay (TV Sync): ${videoDelayMs} ms"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }

        val btnStartReceiver = Button(this).apply {
            text = "Phone Mode: Start UDP Audio Receiver"
            setOnClickListener { startReceiver() }
        }

        val btnStopReceiver = Button(this).apply {
            text = "Stop Receiver"
            setOnClickListener { stopReceiver() }
        }

        bufferLabel = TextView(this).apply {
            text = "Audio Buffer: ${bufferMs} ms"
            setPadding(0, 16, 0, 4)
        }

        val bufferSeek = SeekBar(this).apply {
            max = 300
            progress = bufferMs
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    bufferMs = progress.coerceAtLeast(30)
                    bufferLabel.text = "Audio Buffer: ${bufferMs} ms"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }

        playerView = PlayerView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                520
            )
        }

        layout.addView(title)
        layout.addView(statusView)
        layout.addView(ipInput)
        layout.addView(btnPickVideo)
        layout.addView(delayLabel)
        layout.addView(delaySeek)
        layout.addView(btnStartReceiver)
        layout.addView(btnStopReceiver)
        layout.addView(bufferLabel)
        layout.addView(bufferSeek)
        layout.addView(playerView)

        root.addView(layout)
        setContentView(root)
    }

    private fun startPlayer(uri: Uri) {
        player?.release()
        val exo = ExoPlayer.Builder(this).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
            prepare()
            playWhenReady = true
        }
        player = exo
        playerView.player = exo
        statusView.text = "TV Mode Playing | Delay: ${videoDelayMs} ms"
    }

    private fun startHeartbeat(targetIp: String) {
        if (targetIp.isEmpty()) return
        heartbeatRunning.set(false)
        heartbeatRunning.set(true)
        Thread {
            try {
                DatagramSocket().use { sock ->
                    val addr = InetAddress.getByName(targetIp)
                    var seq = 0
                    while (heartbeatRunning.get()) {
                        val payload = ByteBuffer.allocate(16).apply {
                            putInt(0x4F4D4E49)
                            putInt(seq++)
                            putLong(System.currentTimeMillis())
                        }.array()
                        sock.send(DatagramPacket(payload, payload.size, addr, 50005))
                        Thread.sleep(1000)
                    }
                }
            } catch (_: Exception) {
            }
        }.start()
    }

    private fun startReceiver() {
        if (receiverRunning.getAndSet(true)) return
        statusView.text = "Phone Receiver Running (UDP :50005, Buffer ${bufferMs} ms)"

        Thread {
            val sampleRate = 48000
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val targetBuf = maxOf(minBuf, (sampleRate * 2 * 2 * bufferMs) / 1000)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(targetBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            track.play()
            while (receiverRunning.get()) {
                try {
                    DatagramSocket(50005).use { sock ->
                        sock.soTimeout = 1500
                        val buf = ByteArray(4096)
                        while (receiverRunning.get()) {
                            val pkt = DatagramPacket(buf, buf.size)
                            sock.receive(pkt)
                            if (pkt.length > 16) {
                                track.write(pkt.data, 16, pkt.length - 16)
                            }
                        }
                    }
                } catch (_: SocketTimeoutException) {
                } catch (_: Exception) {
                    Thread.sleep(500)
                }
            }
            try {
                track.stop()
                track.release()
            } catch (_: Exception) {
            }
        }.start()
    }

    private fun stopReceiver() {
        receiverRunning.set(false)
        statusView.text = "Receiver Stopped"
    }

    override fun onDestroy() {
        heartbeatRunning.set(false)
        receiverRunning.set(false)
        player?.release()
        player = null
        super.onDestroy()
    }
}
