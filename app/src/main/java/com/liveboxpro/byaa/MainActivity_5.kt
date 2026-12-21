package com.liveboxpro.byaa

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.text.method.HideReturnsTransformationMethod
import android.text.method.PasswordTransformationMethod
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.gl.render.filters.`object`.ImageFilterRender
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.extrasources.CameraUvcSource
import com.pedro.library.multiple.MultiStream
import com.pedro.library.multiple.MultiType
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private data class Platform(
        val name: String,
        var server: String,
        var key: String = "",
        var enabled: Boolean = false,
        var state: String = "ปิด"
    )

    private class LogoSlot(val name: String, val fileName: String) {
        var bitmap: Bitmap? = null
        var sizePercent: Float = 18f
        var alphaPercent: Int = 100
        var xPercent: Float = 78f
        var yPercent: Float = 4f
        var visible: Boolean = true
    }

    private val platforms = mutableListOf(
        Platform("Facebook", "rtmps://live-api-s.facebook.com:443/rtmp/"),
        Platform("YouTube", "rtmp://a.rtmp.youtube.com/live2/"),
        Platform("TikTok", ""),
        Platform("Twitch", "rtmp://live.twitch.tv/app/"),
        Platform("X", ""),
        Platform("RTMP กำหนดเอง", "")
    )

    private val logoSlots = listOf(
        LogoSlot("โลโก้ช่อง", "logo_channel.png"),
        LogoSlot("โลโก้วง / นักร้อง", "logo_band.png"),
        LogoSlot("โลโก้สปอนเซอร์", "logo_sponsor.png")
    )

    private val aspectOptions = listOf("16:9" to (16f / 9f), "4:3" to (4f / 3f), "1:1" to 1f, "9:16" to (9f / 16f))
    private val resolutionOptions = listOf(1080, 720, 480, 360)

    private lateinit var prefs: SharedPreferences
    private lateinit var root: FrameLayout
    private lateinit var previewView: SurfaceView
    private lateinit var overlayBox: FrameLayout
    private lateinit var statusText: TextView
    private lateinit var summaryText: TextView
    private lateinit var zoomText: TextView
    private lateinit var liveButton: Button
    private lateinit var aspectButton: Button
    private lateinit var micButton: Button
    private lateinit var lockButton: Button
    private lateinit var chatPanel: LinearLayout
    private lateinit var chatText: TextView
    private lateinit var chatScroll: ScrollView
    private val logoViews = mutableListOf<ImageView>()
    private lateinit var signView: ImageView
    private lateinit var sceneView: ImageView

    private lateinit var multiStream: MultiStream
    private var cameraSource: Camera2Source? = null
    private var usingUvc = false
    private var surfaceReady = false
    private var prepared = false
    private var preparedWidth = 0
    private var preparedHeight = 0
    private var preparedBitrate = 0

    private var aspectIndex = 0
    private var resolutionHeight = 720
    private var bitrateKbps = 2500
    private var zoomLevel = 1.0f
    private var micMuted = false
    private var lightLocked = false
    private var liveStartElapsed = 0L
    private val activeIndices = mutableSetOf<Int>()
    private val connectedIndices = mutableSetOf<Int>()

    private var signVisible = false
    private var signX = 5f
    private var signY = 78f
    private var signSize = 90f
    private var signAlpha = 100
    private var sceneIndex = -1
    private var marqueeOffset = 0f

    private var chatFontSize = 16f
    private var chatOnRight = true
    private var chatRunning = false
    private var ytLiveChatId = ""
    private var ytPageToken = ""
    private val fbSeenIds = mutableSetOf<String>()

    private val handler = Handler(Looper.getMainLooper())
    private val timerRunnable = object : Runnable {
        override fun run() {
            if (connectedIndices.isNotEmpty()) {
                val seconds = ((SystemClock.elapsedRealtime() - liveStartElapsed) / 1000).toInt()
                statusText.text = "● ไลฟ์อยู่ " + formatTime(seconds)
                handler.postDelayed(this, 1000)
            }
        }
    }
    private val marqueeRunnable = object : Runnable {
        override fun run() {
            if (signVisible && prefs.getString(KEY_MARQUEE, "").orEmpty().isNotBlank()) {
                marqueeOffset -= 6f
                if (marqueeOffset < -1400f) marqueeOffset = 1280f
                refreshSign()
                handler.postDelayed(this, 120)
            }
        }
    }

    private val logoFilters = arrayOfNulls<ImageFilterRender>(3)
    private var signFilter: ImageFilterRender? = null
    private var sceneFilter: ImageFilterRender? = null
    private var pendingLogoIndex = -1

    private val pickLogoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null && pendingLogoIndex in 0..2) {
            saveLogoFromUri(pendingLogoIndex, uri)
        }
        pendingLogoIndex = -1
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    showToast("เสียบอุปกรณ์ USB แล้ว กดปุ่มกล้องเพื่อเลือก Capture Card")
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (usingUvc) {
                        showToast("Capture Card ถูกถอด กลับไปกล้องมือถือให้แล้ว")
                        switchToPhoneCamera()
                    }
                }
            }
        }
    }

    private val streamWidth: Int
        get() = (resolutionHeight * aspectOptions[aspectIndex].second).toInt().let { if (it % 2 == 0) it else it + 1 }
    private val streamHeight: Int
        get() = resolutionHeight

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        root = findViewById(R.id.rootLayout)
        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        loadPrefs()
        buildUi()
        createStream()
        loadLogoBitmaps()
        refreshAllOverlays()
        registerUsbReceiver()
        requestPermissionsIfNeeded()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun bg(color: Int, radiusDp: Int = 10, strokeColor: Int? = null): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }
    }

    private fun makeButton(text: String, bgColor: Int = 0xCC1F2937.toInt()): Button {
        return Button(this).apply {
            this.text = text
            isAllCaps = false
            setTextColor(Color.WHITE)
            textSize = 15f
            background = bg(bgColor, 10, 0x66FFFFFF)
            minHeight = dp(48)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
    }

    private fun makeLabel(text: String, size: Float = 15f, bold: Boolean = false): TextView {
        return TextView(this).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = size
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }
    }

    private fun buildUi() {
        previewView = SurfaceView(this)
        root.addView(
            previewView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        )
        overlayBox = FrameLayout(this)
        root.addView(
            overlayBox,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        )

        sceneView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            visibility = View.GONE
        }
        overlayBox.addView(sceneView, FrameLayout.LayoutParams(-1, -1))

        signView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            visibility = View.GONE
        }
        overlayBox.addView(signView, FrameLayout.LayoutParams(dp(300), dp(60)))
        makeDraggable(signView) { x, y ->
            signX = x; signY = y; updateSignFilter(); savePrefs()
        }

        logoSlots.forEachIndexed { index, _ ->
            val view = ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                visibility = View.GONE
            }
            logoViews.add(view)
            overlayBox.addView(view, FrameLayout.LayoutParams(dp(120), dp(120)))
            makeDraggable(view) { x, y ->
                logoSlots[index].xPercent = x
                logoSlots[index].yPercent = y
                updateLogoFilter(index)
                savePrefs()
            }
        }

        buildTopBar()
        buildRightControls()
        buildSummaryPanel()
        buildChatPanel()
        setupPreviewTouch()
        setupSurfaceCallback()
    }

    private fun buildTopBar() {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        val brand = makeLabel("LiveBox Pro By AA", 13f, true).apply {
            background = bg(0xB3000000.toInt(), 999, 0x66FFFFFF)
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        bar.addView(brand)
        statusText = makeLabel("● ยังไม่ไลฟ์", 15f, true).apply {
            background = bg(0xB3000000.toInt(), 999, 0x66FFFFFF)
            setPadding(dp(14), dp(6), dp(14), dp(6))
        }
        bar.addView(statusText, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })

        val menus = listOf<Pair<String, () -> Unit>>(
            "แพลตฟอร์ม" to { showPlatformDialog() },
            "กล้อง" to { showCameraDialog() },
            "โลโก้" to { showLogoMenuDialog() },
            "ป้ายคอนเสิร์ต" to { showSignDialog() },
            "แชท" to { showChatDialog() },
            "ตั้งค่า" to { showSettingsDialog() },
            "เกี่ยวกับแอป" to { showAboutDialog() }
        )
        menus.forEach { (title, action) ->
            val button = makeButton(title)
            button.setOnClickListener { action() }
            bar.addView(button, LinearLayout.LayoutParams(-2, dp(50)).apply { leftMargin = dp(7) })
        }
        lockButton = makeButton("ล็อกแสง/โฟกัส")
        lockButton.setOnClickListener { toggleLightLock() }
        bar.addView(lockButton, LinearLayout.LayoutParams(-2, dp(50)).apply { leftMargin = dp(7) })

        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(bar)
        }
        root.addView(
            scroll,
            FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.START)
        )
    }

    private fun buildRightControls() {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        val zoomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val zoomOut = makeButton("ซูม −")
        zoomOut.setOnClickListener { changeZoom(-0.25f) }
        zoomText = makeLabel("1.0x", 16f, true).apply { gravity = Gravity.CENTER }
        val zoomIn = makeButton("ซูม +")
        zoomIn.setOnClickListener { changeZoom(0.25f) }
        zoomRow.addView(zoomOut, LinearLayout.LayoutParams(dp(64), dp(52)))
        zoomRow.addView(zoomText, LinearLayout.LayoutParams(dp(54), -2))
        zoomRow.addView(zoomIn, LinearLayout.LayoutParams(dp(64), dp(52)))
        column.addView(zoomRow)

        aspectButton = makeButton("อัตราส่วน 16:9")
        aspectButton.setOnClickListener { cycleAspect() }
        column.addView(aspectButton, LinearLayout.LayoutParams(dp(190), dp(52)).apply { topMargin = dp(8) })

        val switchButton = makeButton("สลับกล้องหน้าหลัง")
        switchButton.setOnClickListener { switchFrontBack() }
        column.addView(switchButton, LinearLayout.LayoutParams(dp(190), dp(52)).apply { topMargin = dp(8) })

        micButton = makeButton("ปิดเสียงไมค์")
        micButton.setOnClickListener { toggleMic() }
        column.addView(micButton, LinearLayout.LayoutParams(dp(190), dp(52)).apply { topMargin = dp(8) })

        liveButton = makeButton("เริ่มไลฟ์", 0xFFD92323.toInt()).apply {
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
        }
        liveButton.setOnClickListener {
            if (activeIndices.isNotEmpty()) stopLive() else startLive()
        }
        column.addView(liveButton, LinearLayout.LayoutParams(dp(190), dp(68)).apply { topMargin = dp(10) })

        root.addView(column, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = dp(8); bottomMargin = dp(8)
        })
        updateAspectButton()
    }

    private fun buildSummaryPanel() {
        summaryText = makeLabel("", 14f).apply {
            background = bg(0xB3000000.toInt(), 12, 0x44FFFFFF)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        root.addView(
            summaryText,
            FrameLayout.LayoutParams(dp(360), -2, Gravity.BOTTOM or Gravity.START).apply {
                leftMargin = dp(10); bottomMargin = dp(10)
            }
        )
        updateSummary()
    }

    private fun buildChatPanel() {
        chatPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg(0xCC000000.toInt(), 12, 0x44FFFFFF)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            visibility = View.GONE
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(makeLabel("แชท (เห็นเฉพาะในแอป)", 15f, true), LinearLayout.LayoutParams(0, -2, 1f))
        val hideButton = makeButton("ซ่อน")
        hideButton.setOnClickListener { chatPanel.visibility = View.GONE }
        titleRow.addView(hideButton, LinearLayout.LayoutParams(-2, dp(44)))
        chatPanel.addView(titleRow)

        chatText = makeLabel("", chatFontSize)
        chatScroll = ScrollView(this).apply { addView(chatText) }
        chatPanel.addView(chatScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(chatPanel, FrameLayout.LayoutParams(dp(320), -1, Gravity.END).apply {
            topMargin = dp(64); bottomMargin = dp(10); rightMargin = dp(8)
        })
    }

    private fun createStream() {
        val checkers = Array(platforms.size) { index -> makeChecker(index) }
        val source = Camera2Source(this)
        cameraSource = source
        multiStream = MultiStream(
            this,
            checkers,
            null,
            null,
            null,
            source,
            MicrophoneSource()
        )
    }

    private fun makeChecker(index: Int): ConnectChecker {
        return object : ConnectChecker {
            override fun onConnectionStarted(url: String) {
                runOnUiThread {
                    platforms[index].state = "กำลังเชื่อมต่อ"
                    updateSummary()
                }
            }
            override fun onConnectionSuccess() {
                runOnUiThread {
                    connectedIndices.add(index)
                    platforms[index].state = "ไลฟ์อยู่"
                    if (liveStartElapsed == 0L) liveStartElapsed = SystemClock.elapsedRealtime()
                    handler.removeCallbacks(timerRunnable)
                    handler.post(timerRunnable)
                    updateLiveUi()
                    updateSummary()
                    showToast("${platforms[index].name} เชื่อมต่อสำเร็จ")
                }
            }
            override fun onConnectionFailed(reason: String) {
                runOnUiThread {
                    val wasActive = activeIndices.remove(index)
                    connectedIndices.remove(index)
                    platforms[index].state = "เชื่อมต่อไม่สำเร็จ"
                    try { multiStream.stopStream(MultiType.RTMP, index) } catch (_: Exception) {}
                    if (wasActive) showToast("${platforms[index].name} เชื่อมต่อไม่สำเร็จ: $reason")
                    if (activeIndices.isEmpty()) onAllStreamsStopped()
                    updateLiveUi()
                    updateSummary()
                }
            }
            override fun onDisconnect() {
                runOnUiThread {
                    if (index !in activeIndices) {
                        platforms[index].state = if (platforms[index].enabled) "พร้อม" else "ปิด"
                        updateSummary()
                    }
                }
            }
            override fun onAuthError() {
                runOnUiThread { showToast("${platforms[index].name} ยืนยันรหัสไม่สำเร็จ ตรวจ Stream Key") }
            }
            override fun onAuthSuccess() {
                runOnUiThread {
                    platforms[index].state = "ยืนยันรหัสสำเร็จ"
                    updateSummary()
                }
            }
            override fun onNewBitrate(bitrate: Long) {
                runOnUiThread {
                    if (index in connectedIndices) {
                        platforms[index].state = "ไลฟ์อยู่ ${bitrate / 1000} kbps"
                        updateSummary()
                    }
                }
            }
        }
    }

    private fun setupSurfaceCallback() {
        previewView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceReady = true
                resizePreview()
                ensurePreparedAndPreview()
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                surfaceReady = true
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
                if (activeIndices.isEmpty()) {
                    try { if (multiStream.isOnPreview) multiStream.stopPreview() } catch (_: Exception) {}
                }
            }
        })
        root.post { resizePreview() }
    }

    private fun resizePreview() {
        root.post {
            val availableWidth = root.width
            val availableHeight = root.height
            if (availableWidth == 0 || availableHeight == 0) return@post
            val ratio = streamWidth.toFloat() / streamHeight.toFloat()
            var viewWidth = availableWidth
            var viewHeight = (viewWidth / ratio).toInt()
            if (viewHeight > availableHeight) {
                viewHeight = availableHeight
                viewWidth = (viewHeight * ratio).toInt()
            }
            listOf(previewView, overlayBox).forEach { view ->
                val params = view.layoutParams as FrameLayout.LayoutParams
                params.width = viewWidth
                params.height = viewHeight
                params.gravity = Gravity.CENTER
                view.layoutParams = params
            }
            refreshAllOverlays()
        }
    }

    private fun ensurePreparedAndPreview() {
        if (!hasPermissions() || !surfaceReady) return
        val bitrate = bitrateKbps * 1024
        if (prepared && preparedWidth == streamWidth && preparedHeight == streamHeight && preparedBitrate == bitrate) {
            startPreviewIfNeeded()
            return
        }
        if (activeIndices.isNotEmpty()) return
        try {
            if (multiStream.isOnPreview) multiStream.stopPreview()
            // ปิดตัวตัดเสียงสะท้อนและเสียงรบกวน เพื่อไม่ให้เสียงดนตรีวูบ
            val audioReady = multiStream.prepareAudio(44100, true, 128 * 1024, false, false)
            val videoReady = multiStream.prepareVideo(streamWidth, streamHeight, bitrate, 30, 2, 0)
            if (!videoReady) {
                showToast("เครื่องนี้เตรียมภาพ ${streamWidth}x${streamHeight} ไม่สำเร็จ ลองลดความละเอียดในตั้งค่า")
                prepared = false
                return
            }
            if (!audioReady) showToast("เตรียมเสียงไม่สำเร็จ ลองปิดเปิดแอปใหม่")
            prepared = true
            preparedWidth = streamWidth
            preparedHeight = streamHeight
            preparedBitrate = bitrate
            applyAllFilters()
            startPreviewIfNeeded()
            if (micMuted) (multiStream.audioSource as? MicrophoneSource)?.mute()
        } catch (e: Exception) {
            prepared = false
            showToast("เปิดกล้องไม่สำเร็จ: ${e.message ?: "ไม่ทราบสาเหตุ"}")
        }
    }

    private fun startPreviewIfNeeded() {
        if (!surfaceReady || !prepared) return
        try {
            if (!multiStream.isOnPreview) multiStream.startPreview(previewView)
        } catch (e: Exception) {
            showToast("แสดงภาพกล้องไม่สำเร็จ: ${e.message ?: "ไม่ทราบสาเหตุ"}")
        }
    }

    private fun reprepare() {
        prepared = false
        resizePreview()
        ensurePreparedAndPreview()
    }

    private fun buildStreamUrl(server: String, key: String): String {
        val cleanServer = server.trim()
        val cleanKey = key.trim().trimStart('/')
        if (cleanServer.endsWith(cleanKey)) return cleanServer
        return cleanServer.trimEnd('/') + "/" + cleanKey
    }

    private fun startLive() {
        if (!hasPermissions()) {
            requestPermissionsIfNeeded()
            return
        }
        val selected = platforms.indices.filter {
            platforms[it].enabled && platforms[it].server.isNotBlank() && platforms[it].key.isNotBlank()
        }
        if (selected.isEmpty()) {
            showToast("ยังไม่ได้เลือกแพลตฟอร์ม หรือยังไม่ได้ใส่ Stream Key")
            showPlatformDialog()
            return
        }
        for (index in selected) {
            val server = platforms[index].server.trim()
            if (!server.startsWith("rtmp://") && !server.startsWith("rtmps://")) {
                showToast("${platforms[index].name} เซิร์ฟเวอร์ต้องขึ้นต้นด้วย rtmp:// หรือ rtmps://")
                showPlatformDialog()
                return
            }
        }
        ensurePreparedAndPreview()
        if (!prepared) return
        savePrefs()
        liveStartElapsed = 0L
        statusText.text = "● กำลังเชื่อมต่อ..."
        selected.forEach { index ->
            activeIndices.add(index)
            platforms[index].state = "กำลังเชื่อมต่อ"
            try {
                multiStream.startStream(
                    MultiType.RTMP, index,
                    buildStreamUrl(platforms[index].server, platforms[index].key)
                )
            } catch (e: Exception) {
                activeIndices.remove(index)
                platforms[index].state = "เริ่มไม่สำเร็จ"
                showToast("${platforms[index].name} เริ่มไลฟ์ไม่สำเร็จ: ${e.message ?: "ไม่ทราบสาเหตุ"}")
            }
        }
        if (activeIndices.isNotEmpty()) {
            startLiveService()
            if (micMuted) (multiStream.audioSource as? MicrophoneSource)?.mute()
        }
        updateLiveUi()
        updateSummary()
    }

    private fun stopLive() {
        val indices = activeIndices.toList()
        activeIndices.clear()
        connectedIndices.clear()
        indices.forEach { index ->
            try { multiStream.stopStream(MultiType.RTMP, index) } catch (_: Exception) {}
            platforms[index].state = if (platforms[index].enabled) "พร้อม" else "ปิด"
        }
        onAllStreamsStopped()
        updateLiveUi()
        updateSummary()
        showToast("หยุดไลฟ์แล้ว")
    }

    private fun onAllStreamsStopped() {
        handler.removeCallbacks(timerRunnable)
        liveStartElapsed = 0L
        statusText.text = "● ยังไม่ไลฟ์"
        stopLiveService()
        handler.postDelayed({ startPreviewIfNeeded() }, 350)
    }

    private fun updateLiveUi() {
        if (activeIndices.isEmpty()) {
            liveButton.text = "เริ่มไลฟ์"
            liveButton.background = bg(0xFFD92323.toInt(), 10, 0x66FFFFFF)
            if (connectedIndices.isEmpty()) statusText.text = "● ยังไม่ไลฟ์"
        } else {
            liveButton.text = "หยุดไลฟ์"
            liveButton.background = bg(0xFF374151.toInt(), 10, 0x66FFFFFF)
            if (connectedIndices.isEmpty()) statusText.text = "● กำลังเชื่อมต่อ..."
        }
    }

    private fun updateSummary() {
        val lines = platforms.map { platform ->
            val mark = if (platform.enabled) "เปิด" else "ปิด"
            "${platform.name}: $mark / ${platform.state}"
        }
        val source = if (usingUvc) "Capture Card USB" else "กล้องมือถือ"
        summaryText.text = "ภาพ: $source  ${streamWidth}x${streamHeight}  ${bitrateKbps} kbps\n" + lines.joinToString("\n")
    }

    private fun startLiveService() {
        try {
            val intent = Intent(this, LiveService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
            else startService(intent)
        } catch (_: Exception) {}
    }

    private fun stopLiveService() {
        try { stopService(Intent(this, LiveService::class.java)) } catch (_: Exception) {}
    }

    private fun makeEdit(hint: String, value: String, password: Boolean = false): EditText {
        return EditText(this).apply {
            this.hint = hint
            setText(value)
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF9CA3AF.toInt())
            background = bg(0xFF111827.toInt(), 8, 0x44FFFFFF)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            maxLines = 1
            inputType = if (password) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            }
        }
    }

    private fun showPlatformDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        container.addView(makeLabel("ติ๊กเปิดที่ที่จะไลฟ์ ใส่เซิร์ฟเวอร์กับ Stream Key ของแต่ละที่ เปิดหลายที่ได้พร้อมกัน", 14f))
        val serverEdits = mutableListOf<EditText>()
        val keyEdits = mutableListOf<EditText>()
        val checks = mutableListOf<CheckBox>()

        platforms.forEach { platform ->
            val titleRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val check = CheckBox(this).apply {
                text = platform.name
                setTextColor(Color.WHITE)
                textSize = 17f
                isChecked = platform.enabled
            }
            checks.add(check)
            titleRow.addView(check, LinearLayout.LayoutParams(0, -2, 1f))
            titleRow.addView(makeLabel(platform.state, 13f))
            container.addView(titleRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

            val serverEdit = makeEdit("เซิร์ฟเวอร์ RTMP", platform.server)
            serverEdits.add(serverEdit)
            container.addView(serverEdit, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(4) })

            val keyRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val keyEdit = makeEdit("Stream Key", platform.key, password = true)
            keyEdits.add(keyEdit)
            keyRow.addView(keyEdit, LinearLayout.LayoutParams(0, dp(50), 1f))
            var keyVisible = false
            val showButton = makeButton("แสดง")
            showButton.setOnClickListener {
                keyVisible = !keyVisible
                keyEdit.transformationMethod = if (keyVisible) {
                    HideReturnsTransformationMethod.getInstance()
                } else {
                    PasswordTransformationMethod.getInstance()
                }
                showButton.text = if (keyVisible) "ซ่อน" else "แสดง"
            }
            keyRow.addView(showButton, LinearLayout.LayoutParams(dp(76), dp(50)).apply { leftMargin = dp(8) })
            container.addView(keyRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

            if (platform.name == "TikTok" || platform.name == "X") {
                container.addView(makeLabel("ใส่เซิร์ฟเวอร์กับคีย์ที่แพลตฟอร์มให้มาในหน้า LIVE ของบัญชีนั้น", 12f))
            }
        }

        val scroll = ScrollView(this).apply { addView(container) }
        AlertDialog.Builder(this)
            .setTitle("แพลตฟอร์มที่จะไลฟ์")
            .setView(scroll)
            .setPositiveButton("บันทึก") { _, _ ->
                platforms.forEachIndexed { index, platform ->
                    platform.enabled = checks[index].isChecked
                    platform.server = serverEdits[index].text.toString().trim()
                    platform.key = keyEdits[index].text.toString().trim()
                    if (index !in activeIndices) {
                        platform.state = if (platform.enabled) "พร้อม" else "ปิด"
                    }
                }
                savePrefs()
                updateSummary()
                showToast("บันทึกแพลตฟอร์มแล้ว")
            }
            .setNegativeButton("ปิด", null)
            .show()
    }

    private fun setupPreviewTouch() {
        val detector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    zoomLevel = (zoomLevel * detector.scaleFactor).coerceIn(1.0f, 6.0f)
                    applyZoom()
                    return true
                }
            }
        )
        previewView.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            true
        }
    }

    private fun makeDraggable(view: View, onMoved: (Float, Float) -> Unit) {
        var downX = 0f
        var downY = 0f
        var startLeft = 0
        var startTop = 0
        view.setOnTouchListener { v, event ->
            val params = v.layoutParams as FrameLayout.LayoutParams
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startLeft = params.leftMargin
                    startTop = params.topMargin
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val maxLeft = (overlayBox.width - v.width).coerceAtLeast(0)
                    val maxTop = (overlayBox.height - v.height).coerceAtLeast(0)
                    params.leftMargin = (startLeft + (event.rawX - downX).toInt()).coerceIn(0, maxLeft)
                    params.topMargin = (startTop + (event.rawY - downY).toInt()).coerceIn(0, maxTop)
                    params.gravity = Gravity.TOP or Gravity.START
                    v.layoutParams = params
                    if (overlayBox.width > 0 && overlayBox.height > 0) {
                        onMoved(
                            params.leftMargin * 100f / overlayBox.width,
                            params.topMargin * 100f / overlayBox.height
                        )
                    }
                    true
                }
                else -> true
            }
        }
    }

    private fun changeZoom(delta: Float) {
        zoomLevel = (zoomLevel + delta).coerceIn(1.0f, 6.0f)
        applyZoom()
    }

    private fun applyZoom() {
        if (usingUvc) {
            showToast("ตอนใช้ Capture Card ให้ซูมที่กล้องต้นทาง")
        } else {
            try { cameraSource?.setZoom(zoomLevel) } catch (e: Exception) {
                showToast("ซูมไม่สำเร็จ: ${e.message ?: "ไม่ทราบสาเหตุ"}")
            }
        }
        zoomText.text = String.format(Locale.US, "%.1fx", zoomLevel)
    }

    private fun switchFrontBack() {
        if (usingUvc) {
            switchToPhoneCamera()
            return
        }
        try {
            cameraSource?.switchCamera()
            zoomLevel = 1.0f
            zoomText.text = "1.0x"
            lightLocked = false
            lockButton.text = "ล็อกแสง/โฟกัส"
            showToast(if (cameraSource?.isFrontCamera == true) "กล้องหน้า" else "กล้องหลัง")
        } catch (e: Exception) {
            showToast("สลับกล้องไม่สำเร็จ: ${e.message ?: "ไม่ทราบสาเหตุ"}")
        }
    }

    private fun toggleLightLock() {
        if (usingUvc) {
            showToast("ตอนใช้ Capture Card ให้ล็อกแสงที่กล้องต้นทาง")
            return
        }
        val source = cameraSource ?: return
        try {
            if (!lightLocked) {
                val exposureOk = source.enableExposureLock()
                source.enableWhiteBalanceLock()
                source.disableAutoFocus()
                lightLocked = true
                lockButton.text = "ปลดล็อกแสง"
                showToast(if (exposureOk) "ล็อกแสงและโฟกัสแล้ว" else "เครื่องนี้ล็อกแสงไม่ได้ แต่ล็อกโฟกัสให้แล้ว")
            } else {
                source.disableExposureLock()
                source.disableWhiteBalanceLock()
                source.enableAutoFocus()
                lightLocked = false
                lockButton.text = "ล็อกแสง/โฟกัส"
                showToast("ปลดล็อกแสงและโฟกัสแล้ว")
            }
        } catch (e: Exception) {
            showToast("ตั้งค่าแสงไม่สำเร็จ: ${e.message ?: "ไม่ทราบสาเหตุ"}")
        }
    }

    private fun toggleMic() {
        micMuted = !micMuted
        val mic = multiStream.audioSource as? MicrophoneSource
        if (micMuted) mic?.mute() else mic?.unMute()
        micButton.text = if (micMuted) "เปิดเสียงไมค์" else "ปิดเสียงไมค์"
        showToast(if (micMuted) "ปิดเสียงไมค์แล้ว" else "เปิดเสียงไมค์แล้ว")
    }

    private fun cycleAspect() {
        if (activeIndices.isNotEmpty()) {
            showToast("หยุดไลฟ์ก่อน แล้วค่อยเปลี่ยนอัตราส่วนภาพ")
            return
        }
        aspectIndex = (aspectIndex + 1) % aspectOptions.size
        updateAspectButton()
        savePrefs()
        reprepare()
        showToast("อัตราส่วนภาพ ${aspectOptions[aspectIndex].first}")
    }

    private fun updateAspectButton() {
        aspectButton.text = "อัตราส่วน ${aspectOptions[aspectIndex].first}"
    }

    private fun usbVideoDevices(): List<UsbDevice> {
        val manager = getSystemService(Context.USB_SERVICE) as UsbManager
        return manager.deviceList.values.filter { device ->
            (0 until device.interfaceCount).any { i ->
                val usbInterface = device.getInterface(i)
                usbInterface.interfaceClass == 14 || usbInterface.interfaceClass == 239
            }
        }
    }

    private fun showCameraDialog() {
        val devices = usbVideoDevices()
        val items = mutableListOf<String>()
        items.add("กล้องมือถือ (หน้า / หลัง)")
        devices.forEachIndexed { index, device ->
            val name = device.productName ?: device.deviceName
            items.add("Capture Card ${index + 1}: $name")
        }
        if (devices.isEmpty()) {
            items.add("ยังไม่พบ Capture Card เสียบสาย USB แล้วเปิดหน้านี้ใหม่")
        }
        AlertDialog.Builder(this)
            .setTitle("เลือกกล้อง")
            .setItems(items.toTypedArray()) { _, which ->
                when {
                    which == 0 -> switchToPhoneCamera()
                    devices.isNotEmpty() -> switchToUvc(devices[which - 1])
                    else -> showToast("ยังไม่พบ Capture Card ตรวจสายและตัวแปลง USB")
                }
            }
            .setNegativeButton("ปิด", null)
            .show()
    }

    private fun switchToUvc(device: UsbDevice) {
        ensurePreparedAndPreview()
        if (!prepared) {
            showToast("เตรียมภาพก่อนสลับกล้องไม่สำเร็จ")
            return
        }
        try {
            multiStream.changeVideoSource(CameraUvcSource())
            usingUvc = true
            cameraSource = null
            lightLocked = false
            lockButton.text = "ล็อกแสง/โฟกัส"
            updateSummary()
            showToast("สลับไป Capture Card แล้ว ถ้ามีหน้าต่างขออนุญาต USB ให้กดอนุญาต")
        } catch (e: Exception) {
            showToast("สลับไป Capture Card ไม่สำเร็จ: ${e.message ?: "ไม่ทราบสาเหตุ"}")
        }
    }

    private fun switchToPhoneCamera() {
        ensurePreparedAndPreview()
        if (!prepared) return
        try {
            val source = Camera2Source(this)
            multiStream.changeVideoSource(source)
            cameraSource = source
            usingUvc = false
            zoomLevel = 1.0f
            zoomText.text = "1.0x"
            updateSummary()
            showToast("กล้องมือถือ")
        } catch (e: Exception) {
            showToast("กลับไปกล้องมือถือไม่สำเร็จ: ${e.message ?: "ไม่ทราบสาเหตุ"}")
        }
    }

    private fun registerUsbReceiver() {
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(usbReceiver, filter)
        }
    }

    private fun showSettingsDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        container.addView(makeLabel("ความละเอียดภาพ (ความสูง)", 16f, true))
        var selectedHeight = resolutionHeight
        val resolutionButtons = mutableListOf<Button>()
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        resolutionOptions.forEach { height ->
            val button = makeButton("${height}p")
            button.setOnClickListener {
                selectedHeight = height
                resolutionButtons.forEach { it.background = bg(0xCC1F2937.toInt(), 10, 0x66FFFFFF) }
                button.background = bg(0xFFD92323.toInt(), 10, 0x66FFFFFF)
            }
            if (height == resolutionHeight) button.background = bg(0xFFD92323.toInt(), 10, 0x66FFFFFF)
            resolutionButtons.add(button)
            row.addView(button, LinearLayout.LayoutParams(0, dp(52), 1f).apply { rightMargin = dp(6) })
        }
        container.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        val bitrateLabel = makeLabel("บิตเรตภาพ: $bitrateKbps kbps", 16f, true)
        container.addView(bitrateLabel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
        container.addView(makeLabel("เน็ตอัปโหลดช้าให้ลดค่านี้ ภาพจะกระตุกน้อยลง", 13f))
        var selectedBitrate = bitrateKbps
        val seek = SeekBar(this).apply {
            max = 72
            progress = ((bitrateKbps - 800) / 100).coerceIn(0, 72)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    selectedBitrate = 800 + progress * 100
                    bitrateLabel.text = "บิตเรตภาพ: $selectedBitrate kbps"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        container.addView(seek, LinearLayout.LayoutParams(-1, dp(52)))
        container.addView(makeLabel("เสียงส่งแบบสเตอริโอ 128 kbps ปิดตัวตัดเสียงรบกวนไว้ให้เสียงดนตรีไม่วูบ", 13f))

        AlertDialog.Builder(this)
            .setTitle("ตั้งค่าภาพและเสียง")
            .setView(container)
            .setPositiveButton("บันทึก") { _, _ ->
                if (activeIndices.isNotEmpty()) {
                    showToast("หยุดไลฟ์ก่อน แล้วค่อยเปลี่ยนความละเอียดหรือบิตเรต")
                    return@setPositiveButton
                }
                resolutionHeight = selectedHeight
                bitrateKbps = selectedBitrate
                savePrefs()
                reprepare()
                updateSummary()
                showToast("บันทึกตั้งค่าแล้ว ภาพ ${streamWidth}x${streamHeight} $bitrateKbps kbps")
            }
            .setNegativeButton("ปิด", null)
            .show()
    }

    private fun showAboutDialog() {
        AlertDialog.Builder(this)
            .setTitle("เกี่ยวกับแอป")
            .setMessage(
                "LiveBox Pro By AA\n" +
                    "แอปไลฟ์สดคอนเสิร์ต ฉบับสมบูรณ์\n" +
                    "ไม่มีลายน้ำ ไม่บังคับสมัครสมาชิก ไม่มีโฆษณา\n" +
                    "ข้อความ LiveBox Pro By AA เห็นเฉพาะในแอป ไม่ออกไปในภาพไลฟ์\n" +
                    "ไลบรารีไลฟ์ RootEncoder 2.8.2"
            )
            .setPositiveButton("ตกลง", null)
            .show()
    }

    private fun logoFile(slot: LogoSlot): File = File(filesDir, slot.fileName)

    private fun loadLogoBitmaps() {
        logoSlots.forEach { slot ->
            val file = logoFile(slot)
            if (file.exists()) {
                slot.bitmap = BitmapFactory.decodeFile(file.absolutePath)
            }
        }
    }

    private fun saveLogoFromUri(index: Int, uri: Uri) {
        try {
            val input = contentResolver.openInputStream(uri) ?: throw IllegalStateException("เปิดรูปไม่ได้")
            val original = BitmapFactory.decodeStream(input)
            input.close()
            if (original == null) throw IllegalStateException("อ่านรูปไม่ได้")
            val maxSide = 1024
            val scale = minOf(1f, maxSide.toFloat() / maxOf(original.width, original.height))
            val bitmap = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    original,
                    (original.width * scale).toInt().coerceAtLeast(1),
                    (original.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else original
            FileOutputStream(logoFile(logoSlots[index])).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            logoSlots[index].bitmap = bitmap
            logoSlots[index].visible = true
            savePrefs()
            refreshAllOverlays()
            applyAllFilters()
            showToast("ใส่${logoSlots[index].name}แล้ว ลากย้ายบนภาพได้เลย")
            showLogoEditorDialog(index)
        } catch (e: Exception) {
            showToast("ใส่โลโก้ไม่สำเร็จ: ${e.message ?: "ไม่ทราบสาเหตุ"}")
        }
    }

    private fun showLogoMenuDialog() {
        val items = logoSlots.map { slot ->
            val state = when {
                slot.bitmap == null -> "ยังไม่มีรูป"
                slot.visible -> "โชว์อยู่"
                else -> "ซ่อนอยู่"
            }
            "${slot.name} ($state)"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("โลโก้ในภาพไลฟ์")
            .setItems(items) { _, which -> showLogoEditorDialog(which) }
            .setNegativeButton("ปิด", null)
            .show()
    }

    private fun repeatTouch(button: Button, action: () -> Unit) {
        val repeat = object : Runnable {
            override fun run() {
                action()
                handler.postDelayed(this, 90)
            }
        }
        button.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    action()
                    handler.postDelayed(repeat, 450)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(repeat)
                    true
                }
                else -> true
            }
        }
    }

    private fun showLogoEditorDialog(index: Int) {
        val slot = logoSlots[index]
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = bg(0xFF111827.toInt(), 10, 0x44FFFFFF)
            setImageBitmap(slot.bitmap)
        }
        container.addView(thumb, LinearLayout.LayoutParams(-1, dp(130)))

        val pickButton = makeButton(if (slot.bitmap == null) "เลือกรูปโลโก้" else "เปลี่ยนรูปโลโก้")
        container.addView(pickButton, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(10) })

        val sizeLabel = makeLabel("ขนาด: ${slot.sizePercent.toInt()}%", 16f, true)
        container.addView(sizeLabel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        val sizeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val minusButton = makeButton("ลดขนาด −")
        val plusButton = makeButton("เพิ่มขนาด +")
        sizeRow.addView(minusButton, LinearLayout.LayoutParams(0, dp(56), 1f).apply { rightMargin = dp(8) })
        sizeRow.addView(plusButton, LinearLayout.LayoutParams(0, dp(56), 1f))
        container.addView(sizeRow)
        container.addView(makeLabel("กดค้างปุ่มลดหรือเพิ่ม ขนาดจะเปลี่ยนต่อเนื่อง", 12f))

        val alphaLabel = makeLabel("ความเข้ม: ${slot.alphaPercent}%", 16f, true)
        container.addView(alphaLabel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        val alphaSeek = SeekBar(this).apply {
            max = 90
            progress = (slot.alphaPercent - 10).coerceIn(0, 90)
        }
        container.addView(alphaSeek, LinearLayout.LayoutParams(-1, dp(52)))

        val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val toggleButton = makeButton(if (slot.visible) "ซ่อนโลโก้" else "โชว์โลโก้")
        val deleteButton = makeButton("ลบโลโก้", 0xFF7F1D1D.toInt())
        actionRow.addView(toggleButton, LinearLayout.LayoutParams(0, dp(56), 1f).apply { rightMargin = dp(8) })
        actionRow.addView(deleteButton, LinearLayout.LayoutParams(0, dp(56), 1f))
        container.addView(actionRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        container.addView(makeLabel("ตำแหน่งโลโก้ลากย้ายบนภาพกล้องได้เลย", 12f))

        val dialog = AlertDialog.Builder(this)
            .setTitle(slot.name)
            .setView(container)
            .setPositiveButton("เสร็จ", null)
            .create()

        fun refreshEditor() {
            sizeLabel.text = "ขนาด: ${slot.sizePercent.toInt()}%"
            alphaLabel.text = "ความเข้ม: ${slot.alphaPercent}%"
            toggleButton.text = if (slot.visible) "ซ่อนโลโก้" else "โชว์โลโก้"
            thumb.setImageBitmap(slot.bitmap)
            thumb.alpha = slot.alphaPercent / 100f
        }
        refreshEditor()

        pickButton.setOnClickListener {
            pendingLogoIndex = index
            dialog.dismiss()
            pickLogoLauncher.launch(arrayOf("image/*"))
        }
        repeatTouch(minusButton) {
            slot.sizePercent = (slot.sizePercent - 1f).coerceIn(5f, 80f)
            refreshEditor(); refreshLogoOverlay(index); updateLogoFilter(index); savePrefs()
        }
        repeatTouch(plusButton) {
            slot.sizePercent = (slot.sizePercent + 1f).coerceIn(5f, 80f)
            refreshEditor(); refreshLogoOverlay(index); updateLogoFilter(index); savePrefs()
        }
        alphaSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                slot.alphaPercent = progress + 10
                refreshEditor(); refreshLogoOverlay(index); updateLogoFilter(index); savePrefs()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        toggleButton.setOnClickListener {
            if (slot.bitmap == null) {
                showToast("ยังไม่มีรูปโลโก้ กดเลือกรูปก่อน")
                return@setOnClickListener
            }
            slot.visible = !slot.visible
            refreshEditor(); refreshLogoOverlay(index); applyAllFilters(); savePrefs()
        }
        deleteButton.setOnClickListener {
            if (slot.bitmap == null) {
                showToast("ช่องนี้ยังไม่มีโลโก้")
                return@setOnClickListener
            }
            AlertDialog.Builder(this)
                .setTitle("ลบ${slot.name}ไหม")
                .setMessage("รูปโลโก้ในช่องนี้จะถูกลบออกจากแอป")
                .setPositiveButton("ลบ") { _, _ ->
                    logoFile(slot).delete()
                    slot.bitmap = null
                    slot.visible = true
                    refreshAllOverlays()
                    applyAllFilters()
                    savePrefs()
                    dialog.dismiss()
                    showToast("ลบ${slot.name}แล้ว")
                }
                .setNegativeButton("ยกเลิก", null)
                .show()
        }
        dialog.show()
    }

    private fun refreshAllOverlays() {
        logoSlots.indices.forEach { refreshLogoOverlay(it) }
        refreshSignOverlay()
        refreshSceneOverlay()
    }

    private fun refreshLogoOverlay(index: Int) {
        if (overlayBox.width == 0) return
        val slot = logoSlots[index]
        val view = logoViews[index]
        val bitmap = slot.bitmap
        if (bitmap == null || !slot.visible) {
            view.visibility = View.GONE
            return
        }
        view.visibility = View.VISIBLE
        view.setImageBitmap(bitmap)
        view.alpha = slot.alphaPercent / 100f
        val width = (overlayBox.width * slot.sizePercent / 100f).toInt().coerceAtLeast(dp(24))
        val height = (width * bitmap.height.toFloat() / bitmap.width.toFloat()).toInt().coerceAtLeast(dp(24))
        val params = view.layoutParams as FrameLayout.LayoutParams
        params.width = width
        params.height = height
        params.gravity = Gravity.TOP or Gravity.START
        params.leftMargin = (overlayBox.width * slot.xPercent / 100f).toInt()
            .coerceIn(0, (overlayBox.width - width).coerceAtLeast(0))
        params.topMargin = (overlayBox.height * slot.yPercent / 100f).toInt()
            .coerceIn(0, (overlayBox.height - height).coerceAtLeast(0))
        view.layoutParams = params
    }

    private fun applyAllFilters() {
        if (!prepared) return
        try {
            val gl = multiStream.getGlInterface() ?: return
            gl.clearFilters()
            logoFilters.fill(null)
            signFilter = null
            sceneFilter = null

            if (sceneIndex in 0..3) {
                val filter = ImageFilterRender()
                filter.setImage(renderSceneBitmap())
                filter.setPosition(0f, 0f)
                filter.setScale(100f, 100f)
                filter.alpha = 1f
                gl.addFilter(filter)
                sceneFilter = filter
            }
            logoSlots.forEachIndexed { index, slot ->
                val bitmap = slot.bitmap
                if (bitmap != null && slot.visible) {
                    val filter = ImageFilterRender()
                    filter.setImage(bitmap)
                    gl.addFilter(filter)
                    logoFilters[index] = filter
                    updateLogoFilter(index)
                }
            }
            if (signVisible) {
                val filter = ImageFilterRender()
                filter.setImage(renderSignBitmap())
                gl.addFilter(filter)
                signFilter = filter
                updateSignFilter()
            }
        } catch (e: Exception) {
            showToast("ใส่ภาพซ้อนในไลฟ์ไม่สำเร็จ: ${e.message ?: "ไม่ทราบสาเหตุ"}")
        }
    }

    private fun updateLogoFilter(index: Int) {
        val slot = logoSlots[index]
        val bitmap = slot.bitmap ?: return
        val filter = logoFilters[index] ?: return
        try {
            val heightPercent = slot.sizePercent *
                (bitmap.height.toFloat() / bitmap.width.toFloat()) *
                (streamWidth.toFloat() / streamHeight.toFloat())
            filter.setPosition(slot.xPercent, slot.yPercent)
            filter.setScale(slot.sizePercent, heightPercent)
            filter.alpha = slot.alphaPercent / 100f
        } catch (_: Exception) {}
    }

    private fun updateSignFilter() {
        val filter = signFilter ?: return
        try {
            val heightPercent = signSize * (180f / 1280f) *
                (streamWidth.toFloat() / streamHeight.toFloat())
            filter.setPosition(signX, signY)
            filter.setScale(signSize, heightPercent)
            filter.alpha = signAlpha / 100f
        } catch (_: Exception) {}
    }
