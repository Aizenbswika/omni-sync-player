package com.omnisync.app

import android.content.ContentUris
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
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
import android.provider.MediaStore
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InterfaceAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

@UnstableApi
class MainActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private val uiHandler = Handler(Looper.getMainLooper())

    private val receiverRunning = AtomicBoolean(false)
    private val audioStreamRunning = AtomicBoolean(false)
    private val discoveryRunning = AtomicBoolean(false)

    private var videoDelayMs: Long = 0L
    private var bufferMs: Int = 80
    private var muteLocalWhenStreaming: Boolean = false
    private var lastUri: Uri? = null
    private var userSeeking = false
    private var isFullscreen = false
    private var isOrientationLocked = false
    private var controlsVisible = true

    // Aspect ratio modes
    private val resizeModes = listOf(
        Pair("Fit", AspectRatioFrameLayout.RESIZE_MODE_FIT),
        Pair("Full Screen", AspectRatioFrameLayout.RESIZE_MODE_FILL),
        Pair("Zoom 1", AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
        Pair("Zoom 2", AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH),
        Pair("4:3", AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT)
    )
    private var currentResizeIdx = 0

    // Subtitles
    private var externalSubUri: Uri? = null
    private var subDelayMs: Long = 0L
    private var subFontSizeSp: Float = 18f
    private var subColorHex: Int = Color.WHITE
    private var subCues = mutableListOf<SubCue>()
    data class SubCue(val startMs: Long, val endMs: Long, val text: String)

    // Discovery & Multi-target
    private val discoveredDevices = mutableListOf<String>()
    private val selectedTargetIps = mutableSetOf<String>()
    private lateinit var devicesAdapter: ArrayAdapter<String>

    // UI Refs
    private lateinit var rootContainer: FrameLayout
    private lateinit var mainScroll: ScrollView
    private lateinit var statusView: TextView
    private lateinit var senderPanel: LinearLayout
    private lateinit var receiverPanel: LinearLayout
    private lateinit var btnTabSender: Button
    private lateinit var btnTabReceiver: Button
    private lateinit var ipInput: EditText

    // Video Player Container & Overlay
    private lateinit var playerContainer: FrameLayout
    private lateinit var playerView: PlayerView
    private lateinit var overlayControls: FrameLayout
    private lateinit var modeToastText: TextView
    private lateinit var customSubtitleView: TextView
    private lateinit var timeLabel: TextView
    private lateinit var progressSeek: SeekBar
    private lateinit var btnPlayPauseOverlay: Button
    private lateinit var btnFullscreen: Button
    private lateinit var btnLockRotate: Button
    private lateinit var btnResizeMode: Button
    private lateinit var btnMenuDrawer: TextView
    private lateinit var btnSettingsOverlay: TextView
    private lateinit var btnStopThin: Button

    // Floating Translucent Panels
    private lateinit var menuPanel: ScrollView
    private lateinit var settingsPanel: ScrollView
    private lateinit var mediaBrowserPanel: LinearLayout
    private lateinit var mediaListView: ListView

    // Theme Colors
    private val bgDark = Color.parseColor("#0B0F17")
    private val cardBg = Color.parseColor("#141B26")
    private val glassBg = Color.parseColor("#CC141B26")
    private val silverBorder = Color.parseColor("#94A3B8")
    private val accentBlue = Color.parseColor("#3B82F6")
    private val accentTeal = Color.parseColor("#14B8A6")
    private val textPrimary = Color.parseColor("#F1F5F9")
    private val textMuted = Color.parseColor("#94A3B8")
    private val borderColor = Color.parseColor("#263244")

    private val pickMediaLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        openVideoUri(uri)
    }

    private val pickSubtitleLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        val name = uri.lastPathSegment?.lowercase() ?: ""
        if (name.endsWith(".srt") || name.endsWith(".vtt") || name.endsWith(".ass") || name.endsWith(".ssa") || uri.toString().contains("sub", true) || true) {
            externalSubUri = uri
            loadSrtSubtitles(uri)
            showModeToast("Subtitle Loaded")
            menuPanel.visibility = View.GONE
        }
    }

    private val progressTicker = object : Runnable {
        override fun run() {
            val p = player
            if (p != null) {
                val pos = p.currentPosition.coerceAtLeast(0L)
                val dur = p.duration.coerceAtLeast(0L)
                if (!userSeeking && dur > 0L) {
                    progressSeek.max = (dur / 1000L).toInt().coerceAtLeast(1)
                    progressSeek.progress = (pos / 1000L).toInt()
                    timeLabel.text = "${formatMs(pos)} / ${formatMs(dur)}"
                }
                btnPlayPauseOverlay.text = if (p.isPlaying) "||" else "▶"
                updateExternalSubtitle(pos + subDelayMs)
            }
            uiHandler.postDelayed(this, 100L)
        }
    }

    private fun cardDrawable(fill: Int = cardBg, stroke: Int = borderColor, radiusDp: Float = 14f, strokeWidthDp: Float = 1f): GradientDrawable {
        val d = resources.displayMetrics.density
        return GradientDrawable().apply {
            setColor(fill)
            setStroke((strokeWidthDp * d).toInt().coerceAtLeast(1), stroke)
            cornerRadius = radiusDp * d
        }
    }

    private fun buttonDrawable(fill: Int, radiusDp: Float = 10f): GradientDrawable {
        val d = resources.displayMetrics.density
        return GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radiusDp * d
        }
    }

    private fun styleActionButton(btn: Button, fill: Int) {
        btn.background = buttonDrawable(fill)
        btn.setTextColor(Color.WHITE)
        btn.textSize = 13f
        btn.isAllCaps = false
        btn.setPadding(20, 18, 20, 18)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        rootContainer = FrameLayout(this).apply { setBackgroundColor(bgDark) }
        mainScroll = ScrollView(this).apply { setBackgroundColor(bgDark) }

        val mainLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 36)
        }

        // Header
        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardDrawable()
            setPadding(24, 20, 24, 20)
        }
        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val badge = TextView(this).apply {
            text = "DAMAGE"
            setTextColor(Color.WHITE)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            background = buttonDrawable(accentBlue, 8f)
            setPadding(14, 6, 14, 6)
        }
        val title = TextView(this).apply {
            text = "  OmniSync Studio v0.9"
            setTextColor(textPrimary)
            textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
        }
        brandRow.addView(badge)
        brandRow.addView(title)

        statusView = TextView(this).apply {
            text = "Ready • Local Audio ON by default"
            setTextColor(accentTeal)
            textSize = 12f
            setPadding(0, 8, 0, 0)
        }
        headerCard.addView(brandRow)
        headerCard.addView(statusView)

        // Tabs
        val tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 14, 0, 10)
        }
        btnTabSender = Button(this).apply {
            text = "SENDER"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 8 }
            setOnClickListener { showSenderTab() }
        }
        btnTabReceiver = Button(this).apply {
            text = "RECEIVER"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 8 }
            setOnClickListener { showReceiverTab() }
        }
        tabsRow.addView(btnTabSender)
        tabsRow.addView(btnTabReceiver)

        // Sender Panel
        senderPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardDrawable()
            setPadding(20, 20, 20, 20)
        }

        val btnDiscover = Button(this).apply {
            text = "SCAN DEVICES"
            setOnClickListener { startDiscoveryScan() }
        }
        styleActionButton(btnDiscover, accentBlue)

        devicesAdapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, discoveredDevices) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(textPrimary)
                v.textSize = 13f
                return v
            }
        }
        val devicesList = ListView(this).apply {
            adapter = devicesAdapter
            background = cardDrawable(Color.parseColor("#0F1520"), borderColor, 10f)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 170).apply {
                topMargin = 10; bottomMargin = 10
            }
            setOnItemClickListener { _, _, position, _ ->
                val item = discoveredDevices.getOrNull(position) ?: return@setOnItemClickListener
                val ip = item.substringAfterLast("(").substringBefore(")").trim()
                if (ip.isNotEmpty()) {
                    if (selectedTargetIps.contains(ip)) selectedTargetIps.remove(ip) else selectedTargetIps.add(ip)
                    ipInput.visibility = View.VISIBLE
                    ipInput.setText(selectedTargetIps.joinToString(","))
                    statusView.text = "Targets: ${selectedTargetIps.size} selected"
                }
            }
        }

        ipInput = EditText(this).apply {
            hint = "Target IP (optional for local play)"
            setTextColor(textPrimary)
            setHintTextColor(textMuted)
            background = cardDrawable(Color.parseColor("#0F1520"), accentBlue, 10f)
            setPadding(18, 14, 18, 14)
            visibility = View.GONE
        }

        val pickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 10, 0, 12)
        }
        val btnPickVideo = Button(this).apply {
            text = "PICK VIDEO"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 6 }
            setOnClickListener { pickMediaLauncher.launch("video/*") }
        }
        styleActionButton(btnPickVideo, accentTeal)

        val btnBrowseApp = Button(this).apply {
            text = "PHONE VIDEOS"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 6 }
            setOnClickListener { openPhoneVideoBrowser() }
        }
        styleActionButton(btnBrowseApp, Color.parseColor("#1E293B"))
        pickRow.addView(btnPickVideo)
        pickRow.addView(btnBrowseApp)

        // Video Player Container (Inline or Fullscreen)
        playerContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 620)
            setOnClickListener { toggleOverlayControls() }
        }

        playerView = PlayerView(this).apply {
            useController = false
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }

        // Custom Subtitle Overlay (for accurate ms delay, size, color)
        customSubtitleView = TextView(this).apply {
            setTextColor(subColorHex)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, subFontSizeSp)
            gravity = Gravity.CENTER
            setShadowLayer(4f, 2f, 2f, Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                bottomMargin = 110
                leftMargin = 24
                rightMargin = 24
            }
        }

        // Mode Toast Text (no background, bottom small font for 2.5s)
        modeToastText = TextView(this).apply {
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            gravity = Gravity.CENTER
            setShadowLayer(3f, 1f, 1f, Color.BLACK)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = 160
            }
        }

        // Build Overlay Controls inside Video
        buildOverlayControls()

        playerContainer.addView(playerView)
        playerContainer.addView(customSubtitleView)
        playerContainer.addView(modeToastText)
        playerContainer.addView(overlayControls)

        // Thin STOP button below video
        btnStopThin = Button(this).apply {
            text = "■ STOP"
            setTextColor(Color.WHITE)
            textSize = 11f
            background = buttonDrawable(Color.parseColor("#7F1D1D"), 6f)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 72).apply { topMargin = 8 }
            setOnClickListener { stopPlayback() }
        }

        senderPanel.addView(btnDiscover)
        senderPanel.addView(devicesList)
        senderPanel.addView(ipInput)
        senderPanel.addView(pickRow)
        senderPanel.addView(playerContainer)
        senderPanel.addView(btnStopThin)

        // Receiver Panel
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
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 12 }
            setOnClickListener { stopReceiver() }
        }
        styleActionButton(btnStopReceiver, Color.parseColor("#7F1D1D"))
        receiverPanel.addView(btnStartReceiver)
        receiverPanel.addView(btnStopReceiver)

        mainLayout.addView(headerCard)
        mainLayout.addView(tabsRow)
        mainLayout.addView(senderPanel)
        mainLayout.addView(receiverPanel)

        mainScroll.addView(mainLayout)
        rootContainer.addView(mainScroll)

        // Floating Menus (added on top of root)
        buildFloatingMenuPanel()
        buildFloatingSettingsPanel()
        buildMediaBrowserPanel()

        rootContainer.addView(menuPanel)
        rootContainer.addView(settingsPanel)
        rootContainer.addView(mediaBrowserPanel)

        setContentView(rootContainer)
        showSenderTab()
        uiHandler.post(progressTicker)
    }

    private fun buildOverlayControls() {
        overlayControls = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#55000000"))
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }

        // Top Bar inside video: Menu (3 thick lines ≡) + Settings (⚙) + Lock Rotate
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(16, 12, 16, 12)
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        }

        btnLockRotate = Button(this).apply {
            text = "🔓"
            textSize = 14f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { toggleOrientationLock() }
        }

        btnSettingsOverlay = TextView(this).apply {
            text = " ⚙ "
            textSize = 20f
            setTextColor(Color.WHITE)
            setPadding(16, 4, 16, 4)
            setOnClickListener {
                menuPanel.visibility = View.GONE
                settingsPanel.visibility = if (settingsPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        }

        btnMenuDrawer = TextView(this).apply {
            text = " ≡ "
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(16, 0, 10, 0)
            setOnClickListener {
                settingsPanel.visibility = View.GONE
                menuPanel.visibility = if (menuPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        }

        topBar.addView(btnLockRotate)
        topBar.addView(btnSettingsOverlay)
        topBar.addView(btnMenuDrawer)

        // Center Transport Controls: -10s, Play/Pause, +10s
        val centerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        }

        val btnBack = Button(this).apply {
            text = "-10s"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#66000000"))
            setOnClickListener { seekBy(-10_000L) }
        }
        btnPlayPauseOverlay = Button(this).apply {
            text = "▶"
            textSize = 20f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#88000000"))
            layoutParams = LinearLayout.LayoutParams(150, 120).apply { leftMargin = 20; rightMargin = 20 }
            setOnClickListener {
                val p = player ?: return@setOnClickListener
                if (p.isPlaying) p.pause() else p.play()
            }
        }
        val btnFwd = Button(this).apply {
            text = "+10s"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#66000000"))
            setOnClickListener { seekBy(10_000L) }
        }
        centerRow.addView(btnBack)
        centerRow.addView(btnPlayPauseOverlay)
        centerRow.addView(btnFwd)

        // Bottom Bar inside video: time + seekbar + resize mode + fullscreen
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 4, 16, 10)
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        }

        progressSeek = SeekBar(this).apply {
            max = 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) timeLabel.text = "${formatMs(progress * 1000L)} / ${formatMs(max * 1000L)}"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { userSeeking = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    userSeeking = false
                    val targetMs = (sb?.progress ?: 0) * 1000L
                    player?.seekTo(targetMs)
                    restartAudioStreamIfActive(targetMs * 1000L)
                }
            })
        }

        val bottomMetaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        timeLabel = TextView(this).apply {
            text = "00:00 / 00:00"
            setTextColor(Color.WHITE)
            textSize = 11f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        btnResizeMode = Button(this).apply {
            text = "⛶"
            setTextColor(Color.WHITE)
            textSize = 15f
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { cycleResizeMode() }
        }

        btnFullscreen = Button(this).apply {
            text = "⤢"
            setTextColor(Color.WHITE)
            textSize = 16f
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { toggleFullscreen() }
        }

        bottomMetaRow.addView(timeLabel)
        bottomMetaRow.addView(btnResizeMode)
        bottomMetaRow.addView(btnFullscreen)

        bottomBar.addView(progressSeek)
        bottomBar.addView(bottomMetaRow)

        overlayControls.addView(topBar)
        overlayControls.addView(centerRow)
        overlayControls.addView(bottomBar)
    }

    private fun buildFloatingMenuPanel() {
        menuPanel = ScrollView(this).apply {
            background = cardDrawable(glassBg, silverBorder, 14f, 1.5f)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(680, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                topMargin = 100; rightMargin = 20
            }
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
        }

        val heading = TextView(this).apply {
            text = "Menu & Subtitles"
            setTextColor(textPrimary)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, 12)
        }

        val btnBrowse = Button(this).apply {
            text = "Browse Phone Videos"
            setOnClickListener {
                menuPanel.visibility = View.GONE
                openPhoneVideoBrowser()
            }
        }
        styleActionButton(btnBrowse, accentBlue)

        val btnLoadSub = Button(this).apply {
            text = "Load External Subtitle (.srt/.vtt/.ass)"
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 10 }
            setOnClickListener {
                pickSubtitleLauncher.launch(arrayOf("*/*"))
            }
        }
        styleActionButton(btnLoadSub, Color.parseColor("#1E293B"))

        val subDelayLbl = TextView(this).apply {
            text = "Subtitle Delay: ${subDelayMs} ms"
            setTextColor(textMuted)
            setPadding(0, 14, 0, 4)
        }
        val delayRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnSubMinus = Button(this).apply {
            text = "-100ms"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 6 }
            setOnClickListener { subDelayMs -= 100L; subDelayLbl.text = "Subtitle Delay: ${subDelayMs} ms" }
        }
        val btnSubPlus = Button(this).apply {
            text = "+100ms"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 6 }
            setOnClickListener { subDelayMs += 100L; subDelayLbl.text = "Subtitle Delay: ${subDelayMs} ms" }
        }
        styleActionButton(btnSubMinus, Color.parseColor("#1E293B"))
        styleActionButton(btnSubPlus, Color.parseColor("#1E293B"))
        delayRow.addView(btnSubMinus)
        delayRow.addView(btnSubPlus)

        val sizeLbl = TextView(this).apply {
            text = "Subtitle Size: ${subFontSizeSp.toInt()}sp"
            setTextColor(textMuted)
            setPadding(0, 12, 0, 4)
        }
        val sizeSeek = SeekBar(this).apply {
            max = 36
            progress = subFontSizeSp.toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    subFontSizeSp = p.coerceAtLeast(10).toFloat()
                    customSubtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, subFontSizeSp)
                    sizeLbl.text = "Subtitle Size: ${subFontSizeSp.toInt()}sp"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }

        val colorRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 12, 0, 8)
        }
        val colors = listOf(Color.WHITE to "W", Color.YELLOW to "Y", Color.CYAN to "C", Color.GREEN to "G")
        colors.forEach { (col, lbl) ->
            val b = Button(this).apply {
                text = lbl
                setTextColor(Color.BLACK)
                background = buttonDrawable(col, 8f)
                layoutParams = LinearLayout.LayoutParams(0, 80, 1f).apply { marginEnd = 6 }
                setOnClickListener {
                    subColorHex = col
                    customSubtitleView.setTextColor(col)
                }
            }
            colorRow.addView(b)
        }

        val btnCloseMenu = Button(this).apply {
            text = "Close"
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 10 }
            setOnClickListener { menuPanel.visibility = View.GONE }
        }
        styleActionButton(btnCloseMenu, Color.parseColor("#334155"))

        content.addView(heading)
        content.addView(btnBrowse)
        content.addView(btnLoadSub)
        content.addView(subDelayLbl)
        content.addView(delayRow)
        content.addView(sizeLbl)
        content.addView(sizeSeek)
        content.addView(colorRow)
        content.addView(btnCloseMenu)
        menuPanel.addView(content)
    }

    private fun buildFloatingSettingsPanel() {
        settingsPanel = ScrollView(this).apply {
            background = cardDrawable(glassBg, silverBorder, 14f, 1.5f)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(680, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                topMargin = 100; rightMargin = 20
            }
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
        }

        val heading = TextView(this).apply {
            text = "Sync & Audio Settings"
            setTextColor(textPrimary)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, 12)
        }

        val muteCheck = CheckBox(this).apply {
            text = "Mute local phone audio when streaming"
            setTextColor(textPrimary)
            isChecked = muteLocalWhenStreaming
            setOnCheckedChangeListener { _, checked ->
                muteLocalWhenStreaming = checked
                updatePlayerVolume()
            }
        }

        val delayLbl = TextView(this).apply {
            text = "Video Delay: ${videoDelayMs} ms"
            setTextColor(textMuted)
            setPadding(0, 12, 0, 4)
        }
        val delaySeek = SeekBar(this).apply {
            max = 800
            progress = videoDelayMs.toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    videoDelayMs = p.toLong()
                    delayLbl.text = "Video Delay: ${videoDelayMs} ms"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }

        val btnRescan = Button(this).apply {
            text = "Rescan Target Devices"
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 12 }
            setOnClickListener { startDiscoveryScan() }
        }
        styleActionButton(btnRescan, accentBlue)

        val btnCloseSettings = Button(this).apply {
            text = "Close"
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 10 }
            setOnClickListener { settingsPanel.visibility = View.GONE }
        }
        styleActionButton(btnCloseSettings, Color.parseColor("#334155"))

        content.addView(heading)
        content.addView(muteCheck)
        content.addView(delayLbl)
        content.addView(delaySeek)
        content.addView(btnRescan)
        content.addView(btnCloseSettings)
        settingsPanel.addView(content)
    }

    private fun buildMediaBrowserPanel() {
        mediaBrowserPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgDark)
            setPadding(24, 24, 24, 24)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 14)
        }
        val title = TextView(this).apply {
            text = "Phone Videos"
            setTextColor(textPrimary)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnClose = Button(this).apply {
            text = "Close"
            setOnClickListener { mediaBrowserPanel.visibility = View.GONE }
        }
        styleActionButton(btnClose, Color.parseColor("#334155"))
        top.addView(title)
        top.addView(btnClose)

        mediaListView = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        mediaBrowserPanel.addView(top)
        mediaBrowserPanel.addView(mediaListView)
    }

    private fun openPhoneVideoBrowser() {
        mediaBrowserPanel.visibility = View.VISIBLE
        Thread {
            val items = mutableListOf<Pair<String, Uri>>()
            try {
                val projection = arrayOf(
                    MediaStore.Video.Media._ID,
                    MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.DURATION,
                    MediaStore.Video.Media.WIDTH,
                    MediaStore.Video.Media.HEIGHT,
                    MediaStore.Video.Media.BUCKET_DISPLAY_NAME
                )
                val cursor = contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    null,
                    null,
                    "${MediaStore.Video.Media.DATE_ADDED} DESC"
                )
                cursor?.use {
                    val idCol = it.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                    val nameCol = it.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                    val durCol = it.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                    val wCol = it.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
                    val hCol = it.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
                    val bucketCol = it.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                    while (it.moveToNext()) {
                        val id = it.getLong(idCol)
                        val name = it.getString(nameCol) ?: "Video"
                        val dur = it.getLong(durCol)
                        val w = it.getInt(wCol)
                        val h = it.getInt(hCol)
                        val folder = it.getString(bucketCol) ?: "Other"
                        val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                        val label = "[$folder] $name\n${formatMs(dur)} • ${w}x${h}"
                        items.add(label to uri)
                    }
                }
            } catch (_: Exception) {}

            uiHandler.post {
                val labels = items.map { it.first }
                val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
                    override fun getView(pos: Int, cv: View?, parent: ViewGroup): View {
                        val tv = super.getView(pos, cv, parent) as TextView
                        tv.setTextColor(textPrimary)
                        tv.textSize = 13f
                        tv.setPadding(16, 18, 16, 18)
                        return tv
                    }
                }
                mediaListView.adapter = adapter
                mediaListView.setOnItemClickListener { _, _, pos, _ ->
                    val chosen = items.getOrNull(pos) ?: return@setOnItemClickListener
                    mediaBrowserPanel.visibility = View.GONE
                    openVideoUri(chosen.second)
                }
            }
        }.start()
    }

    private fun toggleFullscreen() {
        isFullscreen = !isFullscreen
        if (isFullscreen) {
            (playerContainer.parent as? ViewGroup)?.removeView(playerContainer)
            rootContainer.addView(playerContainer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            mainScroll.visibility = View.GONE
            window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            rootContainer.removeView(playerContainer)
            val idx = senderPanel.indexOfChild(btnStopThin)
            senderPanel.addView(playerContainer, idx.coerceAtLeast(0), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 620))
            mainScroll.visibility = View.VISIBLE
            window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            menuPanel.visibility = View.GONE
            settingsPanel.visibility = View.GONE
        }
    }

    private fun toggleOrientationLock() {
        isOrientationLocked = !isOrientationLocked
        if (isOrientationLocked) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
            btnLockRotate.text = "🔒"
            showModeToast("Rotation Locked")
        } else {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            btnLockRotate.text = "🔓"
            showModeToast("Rotation Unlocked")
        }
    }

    private fun cycleResizeMode() {
        currentResizeIdx = (currentResizeIdx + 1) % resizeModes.size
        val (name, mode) = resizeModes[currentResizeIdx]
        playerView.resizeMode = mode
        showModeToast(name)
    }

    private fun showModeToast(msg: String) {
        modeToastText.text = msg
        modeToastText.visibility = View.VISIBLE
        uiHandler.removeCallbacks(hideToastRunnable)
        uiHandler.postDelayed(hideToastRunnable, 2500L)
    }

    private val hideToastRunnable = Runnable { modeToastText.visibility = View.GONE }

    private fun toggleOverlayControls() {
        controlsVisible = !controlsVisible
        overlayControls.visibility = if (controlsVisible) View.VISIBLE else View.GONE
    }

    private fun openVideoUri(uri: Uri) {
        lastUri = uri
        player?.release()
        val exo = ExoPlayer.Builder(this).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
            prepare()
            playWhenReady = true
        }
        player = exo
        playerView.player = exo
        updatePlayerVolume()
        restartAudioStreamIfActive(0L)
        statusView.text = if (selectedTargetIps.isEmpty()) "Playing Locally (Audio ON)" else "Streaming to ${selectedTargetIps.size} device(s)"
    }

    private fun updatePlayerVolume() {
        val streaming = selectedTargetIps.isNotEmpty()
        player?.volume = if (streaming && muteLocalWhenStreaming) 0f else 1f
    }

    private fun restartAudioStreamIfActive(startUs: Long) {
        val uri = lastUri ?: return
        if (selectedTargetIps.isNotEmpty()) {
            startAudioStreamFromUri(uri, selectedTargetIps.toList(), startUs)
        }
    }

    private fun loadSrtSubtitles(uri: Uri) {
        Thread {
            val cues = mutableListOf<SubCue>()
            try {
                contentResolver.openInputStream(uri)?.use { stream ->
                    val reader = BufferedReader(InputStreamReader(stream))
                    val lines = reader.readLines()
                    var i = 0
                    while (i < lines.size) {
                        val line = lines[i].trim()
                        if (line.contains("-->")) {
                            val parts = line.split("-->")
                            val start = parseSrtTime(parts[0].trim())
                            val end = parseSrtTime(parts[1].trim())
                            val textLines = mutableListOf<String>()
                            i++
                            while (i < lines.size && lines[i].isNotBlank()) {
                                textLines.add(lines[i])
                                i++
                            }
                            cues.add(SubCue(start, end, textLines.joinToString("\n")))
                        }
                        i++
                    }
                }
            } catch (_: Exception) {}
            subCues = cues
        }.start()
    }

    private fun parseSrtTime(t: String): Long {
        return try {
            val clean = t.replace(",", ".").split(":")
            val h = clean[0].toLong()
            val m = clean[1].toLong()
            val s = clean[2].toDouble()
            (h * 3600000L) + (m * 60000L) + (s * 1000L).toLong()
        } catch (_: Exception) { 0L }
    }

    private fun updateExternalSubtitle(posMs: Long) {
        if (subCues.isEmpty()) {
            customSubtitleView.text = ""
            return
        }
        val active = subCues.firstOrNull { posMs in it.startMs..it.endMs }
        customSubtitleView.text = active?.text ?: ""
    }

    private fun showSenderTab() {
        senderPanel.visibility = View.VISIBLE
        receiverPanel.visibility = View.GONE
        styleActionButton(btnTabSender, accentBlue)
        styleActionButton(btnTabReceiver, Color.parseColor("#1E293B"))
    }

    private fun showReceiverTab() {
        receiverPanel.visibility = View.VISIBLE
        senderPanel.visibility = View.GONE
        styleActionButton(btnTabReceiver, accentTeal)
        styleActionButton(btnTabSender, Color.parseColor("#1E293B"))
    }

    private fun seekBy(deltaMs: Long) {
        val p = player ?: return
        val target = (p.currentPosition + deltaMs).coerceIn(0L, p.duration.coerceAtLeast(0L))
        p.seekTo(target)
        restartAudioStreamIfActive(target * 1000L)
    }

    private fun stopPlayback() {
        audioStreamRunning.set(false)
        player?.stop(); player?.release(); player = null
        playerView.player = null
        progressSeek.progress = 0
        timeLabel.text = "00:00 / 00:00"
        customSubtitleView.text = ""
        statusView.text = "Stopped"
    }

    private fun getLocalIpAddresses(): Set<String> {
        val ips = mutableSetOf("127.0.0.1")
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val addrs = ifaces.nextElement().inetAddresses
                while (addrs.hasMoreElements()) addrs.nextElement().hostAddress?.let { ips.add(it.substringBefore("%")) }
            }
        } catch (_: Exception) {}
        return ips
    }

    private fun startAudioStreamFromUri(uri: Uri, targetIps: List<String>, startUs: Long = 0L) {
        audioStreamRunning.set(false)
        audioStreamRunning.set(true)
        Thread {
            var extractor: MediaExtractor? = null
            var decoder: MediaCodec? = null
            try {
                extractor = MediaExtractor().apply { setDataSource(this@MainActivity, uri, null) }
                var audioIdx = -1
                var audioFmt: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    if ((fmt.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                        audioIdx = i; audioFmt = fmt; break
                    }
                }
                if (audioIdx < 0 || audioFmt == null) return@Thread
                extractor.selectTrack(audioIdx)
                if (startUs > 0L) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                decoder = MediaCodec.createDecoderByType(audioFmt.getString(MediaFormat.KEY_MIME)!!).apply {
                    configure(audioFmt, null, null, 0); start()
                }
                DatagramSocket().use { sock ->
                    val addrs = targetIps.mapNotNull { try { InetAddress.getByName(it) } catch (_: Exception) { null } }
                    val info = MediaCodec.BufferInfo()
                    var seq = 0
                    var eos = false
                    while (audioStreamRunning.get()) {
                        if (player?.isPlaying == false) { Thread.sleep(80); continue }
                        if (!eos) {
                            val inIdx = decoder.dequeueInputBuffer(5000L)
                            if (inIdx >= 0) {
                                val inBuf = decoder.getInputBuffer(inIdx)!!
                                val sz = extractor.readSampleData(inBuf, 0)
                                if (sz < 0) {
                                    decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM); eos = true
                                } else {
                                    decoder.queueInputBuffer(inIdx, 0, sz, extractor.sampleTime, 0); extractor.advance()
                                }
                            }
                        }
                        val outIdx = decoder.dequeueOutputBuffer(info, 5000L)
                        if (outIdx >= 0) {
                            val outBuf = decoder.getOutputBuffer(outIdx)
                            if (outBuf != null && info.size > 0) {
                                val raw = ByteArray(info.size)
                                outBuf.position(info.offset); outBuf.get(raw)
                                var off = 0
                                while (off < raw.size && audioStreamRunning.get()) {
                                    val len = minOf(1920, raw.size - off)
                                    val header = ByteBuffer.allocate(16).apply {
                                        putInt(0x4F4D4E49); putInt(seq++); putLong(info.presentationTimeUs / 1000L)
                                    }.array()
                                    val pkt = ByteArray(16 + len)
                                    System.arraycopy(header, 0, pkt, 0, 16)
                                    System.arraycopy(raw, off, pkt, 16, len)
                                    addrs.forEach { sock.send(DatagramPacket(pkt, pkt.size, it, 50005)) }
                                    off += len
                                    Thread.sleep(6)
                                }
                            }
                            decoder.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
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
                    sock.broadcast = true; sock.soTimeout = 1200
                    val msg = "OMNI_DISCOVER".toByteArray()
                    val targets = mutableSetOf(InetAddress.getByName("255.255.255.255"))
                    val ifaces = NetworkInterface.getNetworkInterfaces()
                    while (ifaces != null && ifaces.hasMoreElements()) {
                        val iface = ifaces.nextElement()
                        if (!iface.isUp || iface.isLoopback) continue
                        for (ia: InterfaceAddress in iface.interfaceAddresses) ia.broadcast?.let { targets.add(it) }
                    }
                    targets.forEach { try { sock.send(DatagramPacket(msg, msg.size, it, 50006)) } catch (_: Exception) {} }
                    val deadline = System.currentTimeMillis() + 1800L
                    val buf = ByteArray(256)
                    while (System.currentTimeMillis() < deadline) {
                        try {
                            val pkt = DatagramPacket(buf, buf.size); sock.receive(pkt)
                            val ip = (pkt.address.hostAddress ?: "").substringBefore("%")
                            if (ip.isEmpty() || localIps.contains(ip)) continue
                            val text = String(pkt.data, 0, pkt.length)
                            if (text.startsWith("OMNI_HERE:")) found.add("${text.removePrefix("OMNI_HERE:")} ($ip)")
                        } catch (_: SocketTimeoutException) { break }
                    }
                }
            } catch (_: Exception) {}
            uiHandler.post {
                discoveredDevices.clear(); discoveredDevices.addAll(found); devicesAdapter.notifyDataSetChanged()
                statusView.text = if (found.isEmpty()) "No external devices found" else "Found ${found.size} device(s)"
            }
        }.start()
    }

    private fun startDiscoveryResponder() {
        if (discoveryRunning.getAndSet(true)) return
        Thread {
            try {
                DatagramSocket(50006).use { sock ->
                    sock.broadcast = true; sock.soTimeout = 1500
                    val buf = ByteArray(256)
                    val devName = "${Build.MANUFACTURER} ${Build.MODEL}"
                    while (discoveryRunning.get()) {
                        try {
                            val pkt = DatagramPacket(buf, buf.size); sock.receive(pkt)
                            if (String(pkt.data, 0, pkt.length) == "OMNI_DISCOVER") {
                                val reply = "OMNI_HERE:$devName".toByteArray()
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
            val sr = 48000
            val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(maxOf(minBuf, (sr * 4 * bufferMs) / 1000))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track.play()
            var pkts = 0
            while (receiverRunning.get()) {
                try {
                    DatagramSocket(50005).use { sock ->
                        sock.soTimeout = 1500
                        val buf = ByteArray(4096)
                        while (receiverRunning.get()) {
                            val pkt = DatagramPacket(buf, buf.size); sock.receive(pkt)
                            if (pkt.length > 16) {
                                track.write(pkt.data, 16, pkt.length - 16)
                                pkts++
                                if (pkts % 50 == 0) uiHandler.post { statusView.text = "RX Active: $pkts pkts" }
                            }
                        }
                    }
                } catch (_: SocketTimeoutException) {} catch (_: Exception) { Thread.sleep(500) }
            }
            try { track.stop(); track.release() } catch (_: Exception) {}
        }.start()
    }

    private fun stopReceiver() {
        receiverRunning.set(false); discoveryRunning.set(false)
        statusView.text = "Receiver Stopped"
    }

    private fun formatMs(ms: Long): String {
        val sec = (ms / 1000L).coerceAtLeast(0L)
        return String.format("%02d:%02d", sec / 60L, sec % 60L)
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        audioStreamRunning.set(false); receiverRunning.set(false); discoveryRunning.set(false)
        player?.release(); player = null
        super.onDestroy()
    }
}
