package com.omnisync.app

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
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
    private val audioStreamRunning = AtomicBoolean(false)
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
    private lateinit var btnTabSender: Button
    private lateinit var btnTabReceiver: Button
    private lateinit var ipInput: EditText
    private lateinit var delayLabel: TextView
    private lateinit var bufferLabel: TextView
    private lateinit var timeLabel: TextView
    private lateinit var progressSeek: SeekBar
    private lateinit var playerView: PlayerView

    private val bgDark = Color.parseColor("#0B0F17")
    private val cardBg = Color.parseColor("#141B26")
    private val accentBlue = Color.parseColor("#3B82F6")
    private val accentTeal = Color.parseColor("#14B8A6")
    private val textPrimary = Color.parseColor("#F1F5F9")
    private val textMuted = Color.parseColor("#94A3B8")
    private val borderColor = Color.parseColor("#263244")

    private val pickMediaLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        lastUri = uri
        schedulePlayerStart(uri)
        val targetIp = ipInput.text.toString().trim()
        if (targetIp.isNotEmpty()) {
            startAudioStreamFromUri(uri, targetIp)
        }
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

    private fun cardDrawable(fill: Int = cardBg, stroke: Int = borderColor, radiusDp: Float = 16f): GradientDrawable {
        val density = resources.displayMetrics.density
        return GradientDrawable().apply {
            setColor(fill)
            setStroke((1 * density).toInt().coerceAtLeast(1), stroke)
            cornerRadius = radiusDp * density
        }
    }

    private fun buttonDrawable(fill: Int, radiusDp: Float = 12f): GradientDrawable {
        val density = resources.displayMetrics.density
        return GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radiusDp * density
        }
    }

    private fun styleActionButton(btn: Button, fill: Int) {
        btn.background = buttonDrawable(fill)
        btn.setTextColor(Color.WHITE)
        btn.textSize = 13f
        btn.isAllCaps = false
        btn.setPadding(24, 24, 24, 24)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = ScrollView(this).apply { setBackgroundColor(bgDark) }
        val mainLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 32, 28, 40)
        }

        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardDrawable()
            setPadding(28, 24, 28, 24)
        }

        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val badge = TextView(this).apply {
            text = "DAMAGE"
            setTextColor(Color.WHITE)
            textSize = 11f
            background = buttonDrawable(accentBlue, 8f)
            setPadding(16, 8, 16, 8)
        }

        val title = TextView(this).apply {
            text = "  OmniSync Studio"
            setTextColor(textPrimary)
            textSize = 21f
        }

        brandRow.addView(badge)
        brandRow.addView(title)

        val subtitle = TextView(this).apply {
            text = "Local Low-Latency Audio/Video Engine • UDP 50005"
            setTextColor(textMuted)
            textSize = 12f
            setPadding(0, 8, 0, 8)
        }

        statusView = TextView(this).apply {
            text = "Status: Ready • Self-device filter active"
            setTextColor(accentTeal)
            textSize = 12f
        }

        headerCard.addView(brandRow)
        headerCard.addView(subtitle)
        headerCard.addView(statusView)

        val tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 18, 0, 12)
        }

        btnTabSender = Button(this).apply {
            text = "SENDER"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 10 }
            setOnClickListener { showSenderTab() }
        }

        btnTabReceiver = Button(this).apply {
            text = "RECEIVER"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 10 }
            setOnClickListener { showReceiverTab() }
        }

        tabsRow.addView(btnTabSender)
        tabsRow.addView(btnTabReceiver)

        senderPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardDrawable()
            setPadding(24, 24, 24, 24)
        }

        val btnDiscover = Button(this).apply {
            text = "SCAN DEVICES"
            setOnClickListener { startDiscoveryScan() }
        }
        styleActionButton(btnDiscover, accentBlue)

        devicesAdapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, discoveredDevices) {
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(textPrimary)
                v.textSize = 13f
                return v
            }
        }

        val devicesList = ListView(this).apply {
            adapter = devicesAdapter
            background = cardDrawable(Color.parseColor("#0F1520"), borderColor, 12f)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 210).apply {
                topMargin = 14
                bottomMargin = 14
            }
            setOnItemClickListener { _, _, position, _ ->
                val item = discoveredDevices.getOrNull(position) ?: return@setOnItemClickListener
                val ip = item.substringAfterLast("(").substringBefore(")").trim()
                if (ip.isNotEmpty()) {
                    ipInput.visibility = View.VISIBLE
                    ipInput.setText(ip)
                    statusView.text = "Connected Target: $item"
                }
            }
        }

        ipInput = EditText(this).apply {
            hint = "Target IP"
            setTextColor(textPrimary)
            setHintTextColor(textMuted)
            background = cardDrawable(Color.parseColor("#0F1520"), accentBlue, 10f)
            setPadding(20, 16, 20, 16)
            visibility = View.GONE
        }

        val btnPickVideo = Button(this).apply {
            text = "PICK VIDEO & START HEARTBEAT"
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = 14
            }
            setOnClickListener {
                ipInput.visibility = View.VISIBLE
                pickMediaLauncher.launch("*/*")
            }
        }
        styleActionButton(btnPickVideo, accentTeal)

        delayLabel = TextView(this).apply {
            text = "Video Delay: ${videoDelayMs} ms"
            setTextColor(textMuted)
            setPadding(0, 18, 0, 6)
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
            setPadding(0, 14, 0, 8)
        }

        val btnPlayPause = Button(this).apply {
            text = "START / PAUSE"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 8 }
            setOnClickListener {
                val p = player ?: return@setOnClickListener
                if (p.isPlaying) { p.pause(); statusView.text = "Paused" }
                else { p.play(); statusView.text = "Playing • Audio -> UDP" }
            }
        }
        styleActionButton(btnPlayPause, Color.parseColor("#1E293B"))

        val btnStop = Button(this).apply {
            text = "STOP"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 8 }
            setOnClickListener { stopPlayback() }
        }
        styleActionButton(btnStop, Color.parseColor("#7F1D1D"))

        controlsRow1.addView(btnPlayPause)
        controlsRow1.addView(btnStop)

        val controlsRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        val btnBack10 = Button(this).apply {
            text = "-10s"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 8 }
            setOnClickListener { seekBy(-10_000L) }
        }
        styleActionButton(btnBack10, Color.parseColor("#1E293B"))

        val btnFwd10 = Button(this).apply {
            text = "+10s"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 8 }
            setOnClickListener { seekBy(10_000L) }
        }
        styleActionButton(btnFwd10, Color.parseColor("#1E293B"))

        controlsRow2.addView(btnBack10)
        controlsRow2.addView(btnFwd10)

        timeLabel = TextView(this).apply {
            text = "00:00 / 00:00"
            setTextColor(textPrimary)
            setPadding(0, 14, 0, 6)
        }

        progressSeek = SeekBar(this).apply {
            max = 100
            progress = 0
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) timeLabel.text = "${formatMs(progress * 1000L)} / ${formatMs(max * 1000L)}"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { userSeeking = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    userSeeking = false
                    val targetMs = (sb?.progress ?: 0) * 1000L
                    player?.seekTo(targetMs)
                    lastUri?.let { uri ->
                        val ip = ipInput.text.toString().trim()
                        if (ip.isNotEmpty()) startAudioStreamFromUri(uri, ip, targetMs * 1000L)
                    }
                }
            })
        }

        playerView = PlayerView(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 500).apply { topMargin = 14 }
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

        receiverPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardDrawable()
            setPadding(24, 24, 24, 24)
            visibility = View.GONE
        }

        val btnStartReceiver = Button(this).apply {
            text = "START UDP AUDIO RECEIVER"
            setOnClickListener {
                startReceiver()
                startDiscoveryResponder()
            }
        }
        styleActionButton(btnStartReceiver, accentTeal)

        val btnStopReceiver = Button(this).apply {
            text = "STOP RECEIVER"
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = 12
            }
            setOnClickListener { stopReceiver() }
        }
        styleActionButton(btnStopReceiver, Color.parseColor("#7F1D1D"))

        bufferLabel = TextView(this).apply {
            text = "Audio Buffer: ${bufferMs} ms"
            setTextColor(textMuted)
            setPadding(0, 18, 0, 6)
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

        mainLayout.addView(headerCard)
        mainLayout.addView(tabsRow)
        mainLayout.addView(senderPanel)
        mainLayout.addView(receiverPanel)

        root.addView(mainLayout)
        setContentView(root)

        showSenderTab()
        uiHandler.post(progressTicker)
    }

    private fun showSenderTab() {
        senderPanel.visibility = View.VISIBLE
        receiverPanel.visibility = View.GONE
        styleActionButton(btnTabSender, accentBlue)
        styleActionButton(btnTabReceiver, Color.parseColor("#1E293B"))
        statusView.text = "Mode: SENDER • Ready"
    }

    private fun showReceiverTab() {
        receiverPanel.visibility = View.VISIBLE
        senderPanel.visibility = View.GONE
        styleActionButton(btnTabReceiver, accentTeal)
        styleActionButton(btnTabSender, Color.parseColor("#1E293B"))
        statusView.text = "Mode: RECEIVER • Ready"
    }

    private fun getLocalIpAddresses(): Set<String> {
        val ips = mutableSetOf("127.0.0.1")
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    addr.hostAddress?.let { ips.add(it.substringBefore("%")) }
                }
            }
        } catch (_: Exception) {}
        return ips
    }

    private fun seekBy(deltaMs: Long) {
        val p = player ?: return
        val target = (p.currentPosition + deltaMs).coerceIn(0L, p.duration.coerceAtLeast(0L))
        p.seekTo(target)
        lastUri?.let { uri ->
            val ip = ipInput.text.toString().trim()
            if (ip.isNotEmpty()) startAudioStreamFromUri(uri, ip, target * 1000L)
        }
    }

    private fun stopPlayback() {
        audioStreamRunning.set(false)
        uiHandler.removeCallbacksAndMessages(null)
        uiHandler.post(progressTicker)
        player?.stop(); player?.release(); player = null
        playerView.player = null
        progressSeek.progress = 0
        timeLabel.text = "00:00 / 00:00"
        statusView.text = "Stopped"
    }

    private fun schedulePlayerStart(uri: Uri) {
        uiHandler.removeCallbacksAndMessages(null)
        uiHandler.post(progressTicker)
        statusView.text = "Buffering (${videoDelayMs} ms)..."
        uiHandler.postDelayed({ startPlayer(uri) }, videoDelayMs)
    }

    private fun startPlayer(uri: Uri) {
        player?.release()
        val exo = ExoPlayer.Builder(this).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
            volume = 0f
            prepare()
            playWhenReady = true
        }
        player = exo
        playerView.player = exo
        statusView.text = "Playing • Audio -> UDP"
    }

    private fun startAudioStreamFromUri(uri: Uri, targetIp: String, startUs: Long = 0L) {
        audioStreamRunning.set(false)
        audioStreamRunning.set(true)
        Thread {
            var extractor: MediaExtractor? = null
            var decoder: MediaCodec? = null
            try {
                extractor = MediaExtractor().apply { setDataSource(this@MainActivity, uri, null) }
                var audioTrackIndex = -1
                var audioFormat: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                    if (mime.startsWith("audio/")) { audioTrackIndex = i; audioFormat = fmt; break }
                }
                if (audioTrackIndex < 0 || audioFormat == null) {
                    uiHandler.post { statusView.text = "No audio track found" }
                    return@Thread
                }
                extractor.selectTrack(audioTrackIndex)
                if (startUs > 0L) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val mime = audioFormat.getString(MediaFormat.KEY_MIME)!!
                decoder = MediaCodec.createDecoderByType(mime).apply { configure(audioFormat, null, null, 0); start() }

                DatagramSocket().use { sock ->
                    val addr = InetAddress.getByName(targetIp)
                    val bufferInfo = MediaCodec.BufferInfo()
                    var seq = 0
                    var eos = false
                    val chunkSize = 1920
                    while (audioStreamRunning.get()) {
                        if (player?.isPlaying == false) { Thread.sleep(80); continue }
                        if (!eos) {
                            val inIndex = decoder.dequeueInputBuffer(5000L)
                            if (inIndex >= 0) {
                                val inBuf = decoder.getInputBuffer(inIndex)!!
                                val sampleSize = extractor.readSampleData(inBuf, 0)
                                if (sampleSize < 0) {
                                    decoder.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    eos = true
                                } else {
                                    decoder.queueInputBuffer(inIndex, 0, sampleSize, extractor.sampleTime, 0)
                                    extractor.advance()
                                }
                            }
                        }
                        val outIndex = decoder.dequeueOutputBuffer(bufferInfo, 5000L)
                        if (outIndex >= 0) {
                            val outBuf = decoder.getOutputBuffer(outIndex)
                            if (outBuf != null && bufferInfo.size > 0) {
                                val raw = ByteArray(bufferInfo.size)
                                outBuf.position(bufferInfo.offset); outBuf.get(raw)
                                var offset = 0
                                while (offset < raw.size && audioStreamRunning.get()) {
                                    val len = minOf(chunkSize, raw.size - offset)
                                    val header = ByteBuffer.allocate(16).apply {
                                        putInt(0x4F4D4E49); putInt(seq++); putLong(bufferInfo.presentationTimeUs / 1000L)
                                    }.array()
                                    val pktData = ByteArray(16 + len)
                                    System.arraycopy(header, 0, pktData, 0, 16)
                                    System.arraycopy(raw, offset, pktData, 16, len)
                                    sock.send(DatagramPacket(pktData, pktData.size, addr, 50005))
                                    offset += len
                                    Thread.sleep(6)
                                }
                            }
                            decoder.releaseOutputBuffer(outIndex, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { decoder?.stop() } catch (_: Exception) {}
                try { decoder?.release() } catch (_: Exception) {}
                try { extractor?.release() } catch (_: Exception) {}
            }
        }.start()
    }

    private fun startDiscoveryScan() {
        Thread {
            val localIps = getLocalIpAddresses()
            val found = linkedSetOf<String>()
            try {
                DatagramSocket().use { sock ->
                    sock.broadcast = true
                    sock.soTimeout = 1200
                    val msg = "OMNI_DISCOVER".toByteArray()
                    val targets = mutableSetOf(InetAddress.getByName("255.255.255.255"))
                    val ifaces = NetworkInterface.getNetworkInterfaces()
                    while (ifaces != null && ifaces.hasMoreElements()) {
                        val iface = ifaces.nextElement()
                        if (!iface.isUp || iface.isLoopback) continue
                        for (ia: InterfaceAddress in iface.interfaceAddresses) ia.broadcast?.let { targets.add(it) }
                    }
                    for (bcast in targets) {
                        try { sock.send(DatagramPacket(msg, msg.size, bcast, 50006)) } catch (_: Exception) {}
                    }
                    val deadline = System.currentTimeMillis() + 1800L
                    val buf = ByteArray(256)
                    while (System.currentTimeMillis() < deadline) {
                        try {
                            val pkt = DatagramPacket(buf, buf.size)
                            sock.receive(pkt)
                            val ip = (pkt.address.hostAddress ?: "").substringBefore("%")
                            if (ip.isEmpty() || localIps.contains(ip)) continue
                            val text = String(pkt.data, 0, pkt.length)
                            if (text.startsWith("OMNI_HERE:")) {
                                val name = text.removePrefix("OMNI_HERE:")
                                found.add("$name ($ip)")
                            }
                        } catch (_: SocketTimeoutException) { break }
                    }
                }
            } catch (_: Exception) {}
            uiHandler.post {
                discoveredDevices.clear()
                discoveredDevices.addAll(found)
                devicesAdapter.notifyDataSetChanged()
                statusView.text = if (found.isEmpty()) "No external devices found" else "Found ${found.size} device(s)"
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
                        } catch (_: SocketTimeoutException) {}
                    }
                }
            } catch (_: Exception) {} finally { discoveryRunning.set(false) }
        }.start()
    }

    private fun startReceiver() {
        if (receiverRunning.getAndSet(true)) return
        statusView.text = "Receiver Running • UDP :50005"
        Thread {
            val sampleRate = 48000
            val minBuf = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val targetBuf = maxOf(minBuf, (sampleRate * 2 * 2 * bufferMs) / 1000)
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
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
                                if (packets % 50 == 0) uiHandler.post { statusView.text = "RX Active: $packets pkts" }
                            }
                        }
                    }
                } catch (_: SocketTimeoutException) {} catch (_: Exception) { Thread.sleep(500) }
            }
            try { track.stop(); track.release() } catch (_: Exception) {}
        }.start()
    }

    private fun stopReceiver() {
        receiverRunning.set(false)
        discoveryRunning.set(false)
        statusView.text = "Receiver Stopped"
    }

    private fun formatMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        return String.format("%02d:%02d", totalSec / 60L, totalSec % 60L)
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        audioStreamRunning.set(false); receiverRunning.set(false); discoveryRunning.set(false)
        player?.release(); player = null
        super.onDestroy()
    }
}
