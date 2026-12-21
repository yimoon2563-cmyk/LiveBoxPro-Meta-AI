package com.liveboxpro.byaa

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.text.method.HideReturnsTransformationMethod
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.ScaleGestureDetector
import android.view.SurfaceHolder
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.pedro.common.ConnectChecker
import com.pedro.library.rtmp.RtmpCamera2
import com.pedro.library.view.OpenGlView
import java.util.Locale

class MainActivity : AppCompatActivity(), ConnectChecker {

    private data class AspectOption(
        val label: String,
        val width: Int,
        val height: Int,
        val bitrate: Int
    )

    private val aspectOptions = listOf(
        AspectOption("16:9", 1280, 720, 2500 * 1024),
        AspectOption("4:3", 960, 720, 2200 * 1024),
        AspectOption("1:1", 720, 720, 2000 * 1024),
        AspectOption("9:16", 720, 1280, 2500 * 1024)
    )

    private lateinit var prefs: SharedPreferences
    private lateinit var rootLayout: FrameLayout
    private lateinit var openGlView: OpenGlView
    private lateinit var rtmpCamera: RtmpCamera2
    private lateinit var etServer: EditText
    private lateinit var etStreamKey: EditText
    private lateinit var tvSaved: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvBitrate: TextView
    private lateinit var tvZoom: TextView
    private lateinit var btnLive: Button
    private lateinit var btnAspect: Button
    private lateinit var btnMic: Button
    private lateinit var btnLockLight: Button
    private lateinit var btnShowKey: Button

    private var aspectIndex = 0
    private var zoomLevel = 1.0f
    private var surfaceReady = false
    private var isConnecting = false
    private var isLiveConnected = false
    private var micMuted = false
    private var lightLocked = false
    private var keyVisible = false
    private var liveStartElapsed = 0L

    private val handler = Handler(Looper.getMainLooper())
    private val timerRunnable = object : Runnable {
        override fun run() {
            if (isLiveConnected) {
                val seconds = ((SystemClock.elapsedRealtime() - liveStartElapsed) / 1000).toInt()
                tvStatus.text = "● ไลฟ์อยู่ " + formatTime(seconds)
                handler.postDelayed(this, 1000)
            }
        }
    }

    private val currentAspect: AspectOption
        get() = aspectOptions[aspectIndex]

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        aspectIndex = prefs.getInt(KEY_ASPECT_INDEX, 0).coerceIn(0, aspectOptions.lastIndex)

        bindViews()
        rtmpCamera = RtmpCamera2(openGlView, this)

        loadSavedValues()
        setupButtons()
        setupPinchZoom()
        setupSurfaceCallback()
        updateAspectButton()
        updateZoomLabel()
        updateIdleStatus()

        rootLayout.post { resizePreviewToAspect() }
        requestPermissionsIfNeeded()
    }

    private fun bindViews() {
        rootLayout = findViewById(R.id.rootLayout)
        openGlView = findViewById(R.id.openGlView)
        etServer = findViewById(R.id.etServer)
        etStreamKey = findViewById(R.id.etStreamKey)
        tvSaved = findViewById(R.id.tvSaved)
        tvStatus = findViewById(R.id.tvStatus)
        tvBitrate = findViewById(R.id.tvBitrate)
        tvZoom = findViewById(R.id.tvZoom)
        btnLive = findViewById(R.id.btnLive)
        btnAspect = findViewById(R.id.btnAspect)
        btnMic = findViewById(R.id.btnMic)
        btnLockLight = findViewById(R.id.btnLockLight)
        btnShowKey = findViewById(R.id.btnShowKey)
    }

    private fun loadSavedValues() {
        etServer.setText(prefs.getString(KEY_SERVER, ""))
        etStreamKey.setText(prefs.getString(KEY_STREAM_KEY, ""))

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                saveInputs()
            }
        }
        etServer.addTextChangedListener(watcher)
        etStreamKey.addTextChangedListener(watcher)
    }

    private fun saveInputs() {
        prefs.edit()
            .putString(KEY_SERVER, etServer.text.toString().trim())
            .putString(KEY_STREAM_KEY, etStreamKey.text.toString().trim())
            .apply()
        tvSaved.text = "บันทึกอัตโนมัติแล้ว"
    }

    private fun setupButtons() {
        btnShowKey.setOnClickListener {
            keyVisible = !keyVisible
            etStreamKey.transformationMethod = if (keyVisible) {
                HideReturnsTransformationMethod.getInstance()
            } else {
                PasswordTransformationMethod.getInstance()
            }
            btnShowKey.text = if (keyVisible) "ซ่อน" else "แสดง"
            etStreamKey.setSelection(etStreamKey.text.length)
        }

        findViewById<Button>(R.id.btnSwitchCamera).setOnClickListener {
            if (!hasPermissions()) {
                requestPermissionsIfNeeded()
                return@setOnClickListener
            }
            try {
                rtmpCamera.switchCamera()
                zoomLevel = 1.0f
                updateZoomLabel()
                lightLocked = false
                btnLockLight.text = "ล็อกแสง/โฟกัส"
                showToast(if (rtmpCamera.isFrontCamera) "กล้องหน้า" else "กล้องหลัง")
            } catch (e: Exception) {
                showToast("สลับกล้องไม่สำเร็จ: ${e.message ?: "ไม่ทราบสาเหตุ"}")
            }
        }

        findViewById<Button>(R.id.btnAbout).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("เกี่ยวกับแอป")
                .setMessage(
                    "LiveBox Pro By AA\n" +
                        "แอปไลฟ์สดคอนเสิร์ต\n" +
                        "เวอร์ชันส่วนที่ 1\n" +
                        "ไลบรารีไลฟ์ RootEncoder 2.8.2"
                )
                .setPositiveButton("ตกลง", null)
                .show()
        }

        btnLockLight.setOnClickListener {
            if (!hasPermissions()) {
                requestPermissionsIfNeeded()
                return@setOnClickListener
            }
            try {
                if (!lightLocked) {
                    val exposureOk = rtmpCamera.enableExposureLock()
                    rtmpCamera.enableWhiteBalanceLock()
                    rtmpCamera.disableAutoFocus()
                    lightLocked = true
                    btnLockLight.text = "ปลดล็อกแสง"
                    showToast(
                        if (exposureOk) "ล็อกแสงและโฟกัสแล้ว"
                        else "เครื่องนี้ล็อกแสงไม่ได้ แต่ล็อกโฟกัสให้แล้ว"
                    )
                } else {
                    rtmpCamera.disableExposureLock()
                    rtmpCamera.disableWhiteBalanceLock()
                    rtmpCamera.enableAutoFocus()
                    lightLocked = false
                    btnLockLight.text = "ล็อกแสง/โฟกัส"
                    showToast("ปลดล็อกแสงและโฟกัสแล้ว")
                }
            } catch (e: Exception) {
                showToast("ตั้งค่าแสงไม่สำเร็จ: ${e.message ?: "ไม่ทราบสาเหตุ"}")
            }
        }

        findViewById<Button>(R.id.btnZoomIn).setOnClickListener { changeZoom(0.25f) }
        findViewById<Button>(R.id.btnZoomOut).setOnClickListener { changeZoom(-0.25f) }

        btnAspect.setOnClickListener {
            if (rtmpCamera.isStreaming || isConnecting) {
                showToast("หยุดไลฟ์ก่อน แล้วค่อยเปลี่ยนอัตราส่วนภาพ")
                return@setOnClickListener
            }
            aspectIndex = (aspectIndex + 1) % aspectOptions.size
            prefs.edit().putInt(KEY_ASPECT_INDEX, aspectIndex).apply()
            updateAspectButton()
            resizePreviewToAspect()
            restartPreview()
            showToast("อัตราส่วนภาพ ${currentAspect.label}")
        }

        btnMic.setOnClickListener {
            micMuted = !micMuted
            try {
                if (micMuted) rtmpCamera.disableAudio() else rtmpCamera.enableAudio()
            } catch (e: Exception) {
                showToast("ตั้งค่าไมค์ไม่สำเร็จ: ${e.message ?: "ไม่ทราบสาเหตุ"}")
            }
            btnMic.text = if (micMuted) "เปิดเสียงไมค์" else "ปิดเสียงไมค์"
            showToast(if (micMuted) "ปิดเสียงไมค์แล้ว" else "เปิดเสียงไมค์แล้ว")
        }

        btnLive.setOnClickListener {
            if (rtmpCamera.isStreaming || isConnecting || isLiveConnected) {
                stopLive(showMessage = true)
            } else {
                startLive()
            }
        }
    }

    private fun setupPinchZoom() {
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
        openGlView.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            true
        }
    }

    private fun setupSurfaceCallback() {
        openGlView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceReady = true
                resizePreviewToAspect()
                startPreviewIfReady()
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                surfaceReady = true
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
                if (!rtmpCamera.isStreaming && rtmpCamera.isOnPreview) {
                    rtmpCamera.stopPreview()
                }
            }
        })
    }

    private fun hasPermissions(): Boolean {
        val cameraOk = ContextCompat.checkSelfPermission(
            this, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        val micOk = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        return cameraOk && micOk
    }

    private fun requestPermissionsIfNeeded() {
        if (hasPermissions()) {
            startPreviewIfReady()
            return
        }
        ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO),
            REQUEST_PERMISSIONS
        )
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_PERMISSIONS) return

        if (hasPermissions()) {
            startPreviewIfReady()
        } else {
            AlertDialog.Builder(this)
                .setTitle("ต้องอนุญาตกล้องและไมค์")
                .setMessage("LiveBox Pro ต้องใช้กล้องเพื่อแสดงภาพ และใช้ไมค์เพื่อส่งเสียงในไลฟ์ กรุณาอนุญาตทั้งสองอย่าง")
                .setPositiveButton("ขออนุญาตอีกครั้ง") { _, _ -> requestPermissionsIfNeeded() }
                .setNeutralButton("เปิดการตั้งค่า") { _, _ ->
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                }
                .setNegativeButton("ปิด", null)
                .show()
        }
    }

    private fun startPreviewIfReady() {
        if (!hasPermissions() || !surfaceReady) return
        if (rtmpCamera.isStreaming || rtmpCamera.isOnPreview) return
        try {
            rtmpCamera.startPreview(currentAspect.width, currentAspect.height)
        } catch (e: Exception) {
            showToast("เปิดกล้องไม่สำเร็จ: ${e.message ?: "ไม่ทราบสาเหตุ"}")
        }
    }

    private fun restartPreview() {
        if (!hasPermissions() || !surfaceReady || rtmpCamera.isStreaming) return
        try {
            if (rtmpCamera.isOnPreview) rtmpCamera.stopPreview()
            rtmpCamera.startPreview(currentAspect.width, currentAspect.height)
        } catch (e: Exception) {
            showToast("เปลี่ยนอัตราส่วนภาพไม่สำเร็จ: ${e.message ?: "ไม่ทราบสาเหตุ"}")
        }
    }

    private fun resizePreviewToAspect() {
        rootLayout.post {
            val availableWidth = rootLayout.width
            val availableHeight = rootLayout.height
            if (availableWidth == 0 || availableHeight == 0) return@post

            val ratio = currentAspect.width.toFloat() / currentAspect.height.toFloat()
            var viewWidth = availableWidth
            var viewHeight = (viewWidth / ratio).toInt()
            if (viewHeight > availableHeight) {
                viewHeight = availableHeight
                viewWidth = (viewHeight * ratio).toInt()
            }

            val params = openGlView.layoutParams as FrameLayout.LayoutParams
            params.width = viewWidth
            params.height = viewHeight
            params.gravity = Gravity.CENTER
            openGlView.layoutParams = params
        }
    }

    private fun changeZoom(delta: Float) {
        zoomLevel = (zoomLevel + delta).coerceIn(1.0f, 6.0f)
        applyZoom()
    }

    private fun applyZoom() {
        try {
            rtmpCamera.setZoom(zoomLevel)
        } catch (e: Exception) {
            showToast("ซูมไม่สำเร็จ: ${e.message ?: "ไม่ทราบสาเหตุ"}")
        }
        updateZoomLabel()
    }

    private fun updateZoomLabel() {
        tvZoom.text = String.format(Locale.US, "%.1fx", zoomLevel)
    }

    private fun updateAspectButton() {
        btnAspect.text = "อัตราส่วน ${currentAspect.label}"
    }

    private fun startLive() {
        if (!hasPermissions()) {
            requestPermissionsIfNeeded()
            return
        }

        val server = etServer.text.toString().trim()
        val streamKey = etStreamKey.text.toString().trim()

        if (server.isEmpty()) {
            etServer.requestFocus()
            showToast("กรุณาใส่เซิร์ฟเวอร์ RTMP ก่อน")
            return
        }
        if (!server.startsWith("rtmp://") && !server.startsWith("rtmps://")) {
            etServer.requestFocus()
            showToast("เซิร์ฟเวอร์ต้องขึ้นต้นด้วย rtmp:// หรือ rtmps://")
            return
        }
        if (streamKey.isEmpty()) {
            etStreamKey.requestFocus()
            showToast("กรุณาใส่ Stream Key ก่อน")
            return
        }

        saveInputs()
        val url = buildStreamUrl(server, streamKey)

        try {
            // ปิดตัวตัดเสียงสะท้อนและตัวตัดเสียงรบกวน เพื่อไม่ให้เสียงดนตรีวูบ
            val audioReady = rtmpCamera.prepareAudio(
                128 * 1024,
                44100,
                true,
                false,
                false
            )
            val videoReady = rtmpCamera.prepareVideo(
                currentAspect.width,
                currentAspect.height,
                30,
                currentAspect.bitrate,
                false,
                0
            )

            if (!audioReady || !videoReady) {
                showToast("เครื่องนี้เตรียมภาพหรือเสียงไม่สำเร็จ ลองเปลี่ยนอัตราส่วนภาพแล้วกดใหม่")
                updateIdleStatus()
                return
            }

            isConnecting = true
            isLiveConnected = false
            updateConnectingStatus()
            rtmpCamera.startStream(url)
            if (micMuted) rtmpCamera.disableAudio()
        } catch (e: Exception) {
            isConnecting = false
            isLiveConnected = false
            updateIdleStatus()
            showToast("เริ่มไลฟ์ไม่สำเร็จ: ${e.message ?: "ไม่ทราบสาเหตุ"}")
        }
    }

    private fun buildStreamUrl(server: String, streamKey: String): String {
        val cleanServer = server.trim()
        val cleanKey = streamKey.trim().trimStart('/')
        if (cleanServer.endsWith(cleanKey)) return cleanServer
        return cleanServer.trimEnd('/') + "/" + cleanKey
    }

    private fun stopLive(showMessage: Boolean) {
        val wasActive = isConnecting || isLiveConnected || rtmpCamera.isStreaming
        isConnecting = false
        isLiveConnected = false
        handler.removeCallbacks(timerRunnable)
        try {
            if (rtmpCamera.isStreaming) rtmpCamera.stopStream()
        } catch (e: Exception) {
            showToast("หยุดไลฟ์ไม่สำเร็จ: ${e.message ?: "ไม่ทราบสาเหตุ"}")
        }
        updateIdleStatus()
        if (showMessage && wasActive) showToast("หยุดไลฟ์แล้ว")
        handler.postDelayed({ startPreviewIfReady() }, 350)
    }

    private fun updateIdleStatus() {
        tvStatus.text = "● ยังไม่ไลฟ์"
        btnLive.text = "เริ่มไลฟ์"
        btnLive.setBackgroundResource(R.drawable.bg_live_start)
        tvBitrate.visibility = View.GONE
        tvBitrate.text = ""
    }

    private fun updateConnectingStatus() {
        tvStatus.text = "● กำลังเชื่อมต่อ..."
        btnLive.text = "ยกเลิก"
        btnLive.setBackgroundResource(R.drawable.bg_live_stop)
    }

    private fun updateLiveStatus() {
        tvStatus.text = "● ไลฟ์อยู่ 00:00:00"
        btnLive.text = "หยุดไลฟ์"
        btnLive.setBackgroundResource(R.drawable.bg_live_stop)
    }

    private fun formatTime(totalSeconds: Int): String {
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    override fun onConnectionStarted(url: String) {
        runOnUiThread {
            if (isConnecting) updateConnectingStatus()
        }
    }

    override fun onConnectionSuccess() {
        runOnUiThread {
            isConnecting = false
            isLiveConnected = true
            liveStartElapsed = SystemClock.elapsedRealtime()
            updateLiveStatus()
            handler.removeCallbacks(timerRunnable)
            handler.post(timerRunnable)
            showToast("เชื่อมต่อสำเร็จ กำลังไลฟ์อยู่")
        }
    }

    override fun onConnectionFailed(reason: String) {
        runOnUiThread {
            val wasActive = isConnecting || isLiveConnected
            isConnecting = false
            isLiveConnected = false
            handler.removeCallbacks(timerRunnable)
            try {
                if (rtmpCamera.isStreaming) rtmpCamera.stopStream()
            } catch (_: Exception) {
            }
            updateIdleStatus()
            if (wasActive) {
                showToast("เชื่อมต่อไม่สำเร็จ: $reason")
            }
            handler.postDelayed({ startPreviewIfReady() }, 350)
        }
    }

    override fun onDisconnect() {
        runOnUiThread {
            if (!isConnecting && !isLiveConnected) {
                updateIdleStatus()
            }
        }
    }

    override fun onAuthError() {
        runOnUiThread {
            showToast("ยืนยันรหัสไม่สำเร็จ กรุณาตรวจ Stream Key")
        }
    }

    override fun onAuthSuccess() {
        runOnUiThread {
            if (isConnecting) tvStatus.text = "● ยืนยันรหัสสำเร็จ กำลังเริ่มไลฟ์..."
        }
    }

    override fun onNewBitrate(bitrate: Long) {
        runOnUiThread {
            if (isLiveConnected) {
                tvBitrate.visibility = View.VISIBLE
                tvBitrate.text = "ส่งภาพประมาณ ${bitrate / 1000} kbps"
            }
        }
    }

    override fun onResume() {
        super.onResume()
        startPreviewIfReady()
    }

    override fun onPause() {
        saveInputs()
        if (!rtmpCamera.isStreaming && rtmpCamera.isOnPreview) {
            rtmpCamera.stopPreview()
        }
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(timerRunnable)
        try {
            if (rtmpCamera.isStreaming) rtmpCamera.stopStream()
            if (rtmpCamera.isOnPreview) rtmpCamera.stopPreview()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_PERMISSIONS = 1001
        private const val PREFS_NAME = "livebox_pro"
        private const val KEY_SERVER = "rtmp_server"
        private const val KEY_STREAM_KEY = "stream_key"
        private const val KEY_ASPECT_INDEX = "aspect_index"
    }
}
