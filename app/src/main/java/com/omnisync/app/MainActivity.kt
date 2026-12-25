package com.omnisync.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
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
import java.net.InterfaceAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private val uiHandler = Handler(Looper.getMainLooper())

    private val receiverRunning = AtomicBoolean(false)
    private val heartbeatRunning = AtomicBoolean(false)
    private val discoveryRunning = AtomicBoolean(false)

    private var videoDelayMs: Long = 120L
    private var bufferMs: Int = 80
    private var lastUri: Uri? = null
    private var userSeeking = false

    private val discoveredDevices = mutableListOf<String>()
    private lateinit var devicesAdapter: ArrayAdapter<String>

    private lateinit var statusView: TextView
    private lateinit var senderPanel: LinearLayout
    private lateinit var receiverPanel: LinearLayout
    private lateinit var ipInput: EditText
    private lateinit var delayLabel: TextView
    private lateinit var bufferLabel: TextView
    private lateinit var timeLabel: TextView
    private lateinit var progressSeek: SeekBar
    private lateinit var playerView: PlayerView

    private val pickMediaLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        lastUri = uri
        schedulePlayerStart(uri)
    }

    private val progressTicker = object : Runnable {
        override fun run() {
            val p = player
            if (p != null && !userSeeking) {
                val dur = p.duration.coerceAtLeast(0L)
                val pos = p.currentPosition.coerceAtLeast(0L)
                if (dur > 0L) {
                    progressSeek.max = (dur / 1000L).toInt().coerceAtLeast(1)
                    progressSeek.progress = (pos / 1000L).toInt()
                    timeLabel.text = "${formatMs(pos)} / ${formatMs(dur)}"
                } else {
                    timeLabel.text = "${formatMs(pos)} / 00:00"
                }
            }
            uiHandler.postDelayed(this, 500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = ScrollView(this)
        val mainLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }

        val title = TextView(this).apply {
            text = "OmniSync Player v0.6"
            textSize = 22f
        }

        statusView = TextView(this).apply {
            text = "Status: Ready | UDP 50005 / Discovery 50006"
            textSize = 13f
            setPadding(0, 8, 0, 14)
        }

        val tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val btnTabSender = Button(this).apply {
            text = "SENDER"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { showSenderTab() }
        }

        val btnTabReceiver = Button(this).apply {
            text = "RECEIVER"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { showReceiverTab() }
        }

        tabsRow.addView(btnTabSender)
        tabsRow.addView(btnTabReceiver)

        // ---------------- SENDER PANEL ----------------
        senderPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 16, 0, 0)
        }

        val btnDiscover = Button(this).apply {
            text = "SCAN DEVICES (AUTO)"
            setOnClickListener { startDiscoveryScan() }
        }

        devicesAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, discoveredDevices)
        val devicesList = ListView(this).apply {
            adapter = devicesAdapter
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                220
            )
            setOnItemClickListener { _, _, position, _ ->
                val item = discoveredDevices.getOrNull(position) ?: return@setOnItemClickListener
                val ip = item.substringAfterLast("(").substringBefore(")").trim()
                if (ip.isNotEmpty()) {
                    ipInput.visibility = View.VISIBLE
                    ipInput.setText(ip)
                    statusView.text = "Selected Device: $item"
                }
            }
        }

        ipInput = EditText(this).apply {
            hint = "Target IP (auto-filled or manual)"
            visibility = View.GONE
        }

        val btnPickVideo = Button(this).apply {
            text = "PICK VIDEO & START HEARTBEAT"
            setOnClickListener {
                ipInput.visibility = View.VISIBLE
                val targetIp = ipInput.text.toString().trim()
                if (targetIp.isNotEmpty()) {
                    startHeartbeat(targetIp)
                }
                pickMediaLauncher.launch("*/*")
            }
        }

        delayLabel = TextView(this).apply {
            text = "Video Delay: ${videoDelayMs} ms"
            setPadding(0, 12, 0, 4)
        }

        val delaySeek = SeekBar(this).apply {
            max = 800
            progress = videoDelayMs.toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    videoDelayMs = progress.toLong()
                    delayLabel.text = "Video Delay: ${videoDelayMs} ms"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }

        val controlsRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 10, 0, 0)
        }

        val btnPlayPause = Button(this).apply {
            text = "START / PAUSE"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val p = player ?: return@setOnClickListener
                if (p.isPlaying) {
                    p.pause()
                    statusView.text = "Paused"
                } else {
                    p.play()
                    statusView.text = "Playing"
                }
            }
        }

        val btnStop = Button(this).apply {
            text = "STOP"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                stopPlayback()
            }
        }

        controlsRow1.addView(btnPlayPause)
        controlsRow1.addView(btnStop)

        val controlsRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val btnBack10 = Button(this).apply {
            text = "-10s"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { seekBy(-10_000L) }
        }

        val btnFwd10 = Button(this).apply {
            text = "+10s"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { seekBy(10_000L) }
        }

        controlsRow2.addView(btnBack10)
        controlsRow2.addView(btnFwd10)

        timeLabel = TextView(this).apply {
            text = "00:00 / 00:00"
            setPadding(0, 10, 0, 4)
        }

        progressSeek = SeekBar(this).apply {
            max = 100
            progress = 0
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        timeLabel.text = "${formatMs(progress * 1000L)} / ${formatMs(max * 1000L)}"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {
                    userSeeking = true
                }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    userSeeking = false
                    player?.seekTo((sb?.progress ?: 0) * 1000L)
                }
            })
        }

        playerView = PlayerView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                520
            )
        }

        senderPanel.addView(btnDiscover)
        senderPanel.addView(devicesList)
        senderPanel.addView(ipInput)
        senderPanel.addView(btnPickVideo)
        senderPanel.addView(delayLabel)
        senderPanel.addView(delaySeek)
        senderPanel.addView(controlsRow1)
        senderPanel.addView(controlsRow2)
        senderPanel.addView(timeLabel)
        senderPanel.addView(progressSeek)
        senderPanel.addView(playerView)

        // ---------------- RECEIVER PANEL ----------------
        receiverPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 16, 0, 0)
            visibility = View.GONE
        }

        val btnStartReceiver = Button(this).apply {
            text = "START UDP AUDIO RECEIVER"
            setOnClickListener {
                startReceiver()
                startDiscoveryResponder()
            }
        }

        val btnStopReceiver = Button(this).apply {
            text = "STOP RECEIVER"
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

        receiverPanel.addView(btnStartReceiver)
        receiverPanel.addView(btnStopReceiver)
        receiverPanel.addView(bufferLabel)
        receiverPanel.addView(bufferSeek)

        mainLayout.addView(title)
        mainLayout.addView(statusView)
        mainLayout.addView(tabsRow)
        mainLayout.addView(senderPanel)
        mainLayout.addView(receiverPanel)

        root.addView(mainLayout)
        setContentView(root)

        uiHandler.post(progressTicker)
    }

    private fun showSenderTab() {
        senderPanel.visibility = View.VISIBLE
        receiverPanel.visibility = View.GONE
        statusView.text = "Mode: SENDER"
    }

    private fun showReceiverTab() {
        receiverPanel.visibility = View.VISIBLE
        senderPanel.visibility = View.GONE
        statusView.text = "Mode: RECEIVER"
    }

    private fun seekBy(deltaMs: Long) {
        val p = player ?: return
        val target = (p.currentPosition + deltaMs).coerceIn(0L, p.duration.coerceAtLeast(0L))
        p.seekTo(target)
    }

    private fun stopPlayback() {
        heartbeatRunning.set(false)
        uiHandler.removeCallbacksAndMessages(null)
        uiHandler.post(progressTicker)
        player?.stop()
        player?.release()
        player = null
        playerView.player = null
        progressSeek.progress = 0
        timeLabel.text = "00:00 / 00:00"
        statusView.text = "Stopped"
    }

    private fun schedulePlayerStart(uri: Uri) {
        uiHandler.removeCallbacksAndMessages(null)
        uiHandler.post(progressTicker)
        statusView.text = "Buffering (${videoDelayMs} ms)..."
        uiHandler.postDelayed({
            startPlayer(uri)
        }, videoDelayMs)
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
        statusView.text = "Playing | Delay: ${videoDelayMs} ms"
    }

    private fun startHeartbeat(targetIp: String) {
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

    private fun startDiscoveryScan() {
        Thread {
            val found = linkedSetOf<String>()
            try {
                DatagramSocket().use { sock ->
                    sock.broadcast = true
                    sock.soTimeout = 1200
                    val msg = "OMNI_DISCOVER".toByteArray()

                    val targets = mutableSetOf<InetAddress>()
                    targets.add(InetAddress.getByName("255.255.255.255"))
                    val ifaces = NetworkInterface.getNetworkInterfaces()
                    while (ifaces != null && ifaces.hasMoreElements()) {
                        val iface = ifaces.nextElement()
                        if (!iface.isUp || iface.isLoopback) continue
                        for (ia: InterfaceAddress in iface.interfaceAddresses) {
                            ia.broadcast?.let { targets.add(it) }
                        }
                    }

                    for (bcast in targets) {
                        try {
                            sock.send(DatagramPacket(msg, msg.size, bcast, 50006))
                        } catch (_: Exception) {
                        }
                    }

                    val deadline = System.currentTimeMillis() + 1800L
                    val buf = ByteArray(256)
                    while (System.currentTimeMillis() < deadline) {
                        try {
                            val pkt = DatagramPacket(buf, buf.size)
                            sock.receive(pkt)
                            val text = String(pkt.data, 0, pkt.length)
                            if (text.startsWith("OMNI_HERE:")) {
                                val name = text.removePrefix("OMNI_HERE:")
                                val ip = pkt.address.hostAddress ?: continue
                                found.add("$name ($ip)")
                            }
                        } catch (_: SocketTimeoutException) {
                            break
                        }
                    }
                }
            } catch (_: Exception) {
            }

            uiHandler.post {
                discoveredDevices.clear()
                discoveredDevices.addAll(found)
                devicesAdapter.notifyDataSetChanged()
                statusView.text = if (found.isEmpty()) {
                    "No devices found (tap PICK VIDEO to enter IP)"
                } else {
                    "Found ${found.size} device(s) - tap to select"
                }
            }
        }.start()
    }

    private fun startDiscoveryResponder() {
        if (discoveryRunning.getAndSet(true)) return
        Thread {
            try {
                DatagramSocket(50006).use { sock ->
                    sock.broadcast = true
                    sock.soTimeout = 1500
                    val buf = ByteArray(256)
                    val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}"
                    while (discoveryRunning.get()) {
                        try {
                            val pkt = DatagramPacket(buf, buf.size)
                            sock.receive(pkt)
                            val req = String(pkt.data, 0, pkt.length)
                            if (req == "OMNI_DISCOVER") {
                                val reply = "OMNI_HERE:$deviceName".toByteArray()
                                sock.send(DatagramPacket(reply, reply.size, pkt.address, pkt.port))
                            }
                        } catch (_: SocketTimeoutException) {
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                discoveryRunning.set(false)
            }
        }.start()
    }

    private fun startReceiver() {
        if (receiverRunning.getAndSet(true)) return
        statusView.text = "Receiver Running (UDP :50005)"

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
            var packets = 0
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
                                packets++
                                if (packets % 50 == 0) {
                                    uiHandler.post {
                                        statusView.text = "RX Active: $packets pkts | Buf ${bufferMs} ms"
                                    }
                                }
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
        discoveryRunning.set(false)
        statusView.text = "Receiver Stopped"
    }

    private fun formatMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return String.format("%02d:%02d", min, sec)
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        heartbeatRunning.set(false)
        receiverRunning.set(false)
        discoveryRunning.set(false)
        player?.release()
        player = null
        super.onDestroy()
    }
}
