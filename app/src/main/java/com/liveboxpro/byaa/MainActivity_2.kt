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
