package com.example.call_log_manager

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telephony.SmsManager
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.exifinterface.media.ExifInterface
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.io.File
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class OrderScanCaptureActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_SESSION_ID = "payment_session_id"
        const val EXTRA_PHONE = "payment_phone"
        const val EXTRA_AMOUNT = "payment_amount"
        const val EXTRA_MESSAGE = "payment_message"
        const val EXTRA_QR_IMAGE_PATH = "payment_qr_image_path"
        const val EXTRA_RETURN_TO_CHAT = "payment_return_to_chat"
        const val EXTRA_RECAPTURE_ONLY = "recapture_only"
        const val EXTRA_APPEND_POD = "payment_append_pod"
        const val EXTRA_SEND_SMS_AFTER_SCAN = "payment_send_sms_after_scan"
        const val EXTRA_SMS_BASE_TEMPLATE = "payment_sms_base_template"
        const val EXTRA_SMS_QUICK_NOTE = "payment_sms_quick_note"
        const val EXTRA_IS_ZERO_ORDER = "payment_is_zero_order"

        private const val TAG = "OrderScanCapture"
        private const val CAMERA_PERMISSION_REQUEST = 2401
        private const val MAX_STORED_IMAGE_SIDE = 2048
        private const val JPEG_QUALITY = 86
    }

    private data class CapturedPodEntry(
        val orderCode: String,
        val imagePath: String
    )

    private val sessionId: String by lazy { intent.getStringExtra(EXTRA_SESSION_ID).orEmpty() }
    private val phone: String by lazy { intent.getStringExtra(EXTRA_PHONE).orEmpty() }
    private val amount: String by lazy { intent.getStringExtra(EXTRA_AMOUNT).orEmpty() }
    private val initialSmsMessage: String by lazy { intent.getStringExtra(EXTRA_MESSAGE).orEmpty() }
    private val appendPod: Boolean by lazy { intent.getBooleanExtra(EXTRA_APPEND_POD, false) }
    private val recaptureOnly: Boolean by lazy {
        intent.getBooleanExtra(EXTRA_RECAPTURE_ONLY, false) && !appendPod
    }
    private val sendSmsAfterScan: Boolean by lazy {
        !recaptureOnly && !appendPod && intent.getBooleanExtra(EXTRA_SEND_SMS_AFTER_SCAN, false)
    }
    private val smsBaseTemplate: String by lazy { intent.getStringExtra(EXTRA_SMS_BASE_TEMPLATE).orEmpty() }
    private val smsQuickNote: String by lazy { intent.getStringExtra(EXTRA_SMS_QUICK_NOTE).orEmpty() }
    private val isZeroOrder: Boolean by lazy { intent.getBooleanExtra(EXTRA_IS_ZERO_ORDER, false) }
    private val returnToChat: Boolean by lazy {
        !recaptureOnly && !appendPod && !sendSmsAfterScan && intent.getBooleanExtra(EXTRA_RETURN_TO_CHAT, false)
    }

    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val statusHandler = Handler(Looper.getMainLooper())
    private val isAnalyzing = AtomicBoolean(false)
    private val captureStarted = AtomicBoolean(false)
    private val zaloFlowFinished = AtomicBoolean(false)
    private val smsDispatched = AtomicBoolean(false)
    private val cancelledByUser = AtomicBoolean(false)

    private val capturedPods = mutableListOf<CapturedPodEntry>()
    private var existingPodCountBeforeAppend = 0
    private var retakingLast = false
    private var lastCapturedFile: File? = null

    private val barcodeScannerDelegate = lazy {
        val options = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(
                Barcode.FORMAT_QR_CODE,
                Barcode.FORMAT_CODE_128,
                Barcode.FORMAT_CODE_39,
                Barcode.FORMAT_EAN_13,
                Barcode.FORMAT_EAN_8,
                Barcode.FORMAT_UPC_A,
                Barcode.FORMAT_UPC_E,
                Barcode.FORMAT_ITF,
                Barcode.FORMAT_PDF417,
                Barcode.FORMAT_AZTEC,
                Barcode.FORMAT_DATA_MATRIX
            )
            .build()
        BarcodeScanning.getClient(options)
    }
    private val barcodeScanner: BarcodeScanner by barcodeScannerDelegate
    private val scannerInitErrorShown = AtomicBoolean(false)

    private lateinit var previewFrame: FrameLayout
    private lateinit var previewView: PreviewView
    private lateinit var instructionView: TextView
    private lateinit var scanMessageView: TextView
    private lateinit var closeButton: Button
    private lateinit var flashButton: ImageButton
    private var manualCaptureButton: Button? = null
    private lateinit var resultPanel: ScrollView
    private lateinit var resultImage: ImageView
    private lateinit var resultStatus: TextView
    private lateinit var orderCodeView: TextView
    private lateinit var phoneView: TextView
    private lateinit var messageTitleView: TextView
    private lateinit var smsMessageView: TextView
    private lateinit var secondaryButtonsRow: LinearLayout
    private lateinit var addMoreButton: Button
    private lateinit var retakeButton: Button
    private lateinit var primaryActionButton: Button

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var isTorchOn = false
    private var imageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var previewBitmap: Bitmap? = null
    private var smsStatusPollAttempts = 0
    private val refreshSmsStatus = Runnable { pollSmsStatusOnce() }

    private fun pollSmsStatusOnce() {
        if (isFinishing || isDestroyed) return
        val appContext = applicationContext
        try {
            cameraExecutor.execute {
                val status = readSmsStatus(appContext)
                statusHandler.post {
                    if (isFinishing || isDestroyed || resultPanel.visibility != View.VISIBLE) return@post
                    resultStatus.text = status.second
                    if (status.first != "sending") return@post

                    smsStatusPollAttempts++
                    if (smsStatusPollAttempts < 30) {
                        statusHandler.postDelayed(refreshSmsStatus, 1000)
                    } else {
                        resultStatus.text = "Chưa nhận được kết quả gửi SMS. Hãy kiểm tra tin nhắn trên máy."
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (sessionId.isBlank()) {
            Toast.makeText(this, "Thiếu thông tin phiên tin nhắn", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        if (appendPod) {
            val existingRecord = PaymentTrackingStore.findRecord(this, sessionId)
            existingPodCountBeforeAppend = if (existingRecord != null) {
                PaymentTrackingStore.getPodItemsList(existingRecord).size
            } else {
                0
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = handleBackAction()
        })

        buildScreen()
        updatePreviewChrome()
        checkCameraPermissionAndStart()
    }

    private fun handleBackAction() {
        if (recaptureOnly) {
            cancelRecapture()
            return
        }
        if (appendPod) {
            if (previewFrame.visibility == View.VISIBLE && capturedPods.isNotEmpty() && lastCapturedFile != null) {
                retakingLast = false
                showMultiPodResultPanel(lastCapturedFile!!)
            } else if (capturedPods.isEmpty()) {
                cancelRecapture()
            } else {
                finish()
            }
            return
        }
        if (sendSmsAfterScan) {
            if (smsDispatched.get()) {
                finish()
                return
            }
            if (previewFrame.visibility == View.VISIBLE && capturedPods.isNotEmpty() && lastCapturedFile != null) {
                retakingLast = false
                showMultiPodResultPanel(lastCapturedFile!!)
                return
            }
            if (capturedPods.isEmpty()) {
                discardDraftAndFinish()
            } else {
                showUnsentSmsBackDialog()
            }
            return
        }
        if (returnToChat) {
            if (previewFrame.visibility == View.VISIBLE && capturedPods.isNotEmpty() && lastCapturedFile != null) {
                retakingLast = false
                showMultiPodResultPanel(lastCapturedFile!!)
                return
            }
            finishZaloFlow()
            return
        }
        finish()
    }

    private fun showUnsentSmsBackDialog() {
        val count = capturedPods.size
        AlertDialog.Builder(this)
            .setTitle("Chưa gửi SMS cho khách")
            .setMessage("Bạn đã chụp $count ảnh POD nhưng chưa gửi tin nhắn cho khách.")
            .setPositiveButton("Gửi SMS ($count đơn)") { _, _ ->
                confirmAndDispatchSms(finishImmediately = false)
            }
            .setNeutralButton("Ở lại", null)
            .setNegativeButton("Hủy & xóa ảnh") { _, _ ->
                discardDraftAndFinish()
            }
            .show()
    }

    private fun discardDraftAndFinish() {
        cancelledByUser.set(true)
        val appContext = applicationContext
        val targetId = sessionId
        Thread {
            PaymentTrackingStore.discardDraftSmsSession(appContext, targetId)
            PaymentTrackingEventBus.notifyRecordsChanged()
            FloatingWindowService.refreshPaymentQueueIfVisible()
        }.start()
        finish()
    }

    private fun cancelRecapture() {
        cancelledByUser.set(true)
        finish()
    }

    private fun buildScreen() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        previewFrame = FrameLayout(this)
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            setOnTouchListener { view, event ->
                if (event.action == MotionEvent.ACTION_UP) {
                    focusAt(event.x, event.y)
                    view.performClick()
                }
                true
            }
        }
        previewFrame.addView(
            previewView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(28), dp(16), dp(10))
        }

        flashButton = ImageButton(this).apply {
            setBackgroundResource(R.drawable.camera_control_btn_bg)
            setImageResource(R.drawable.ic_camera_flash_off)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(10), dp(10), dp(10), dp(10))
            contentDescription = "Bật/tắt đèn Flash"
            setOnClickListener { toggleFlash() }
        }
        topBar.addView(flashButton, LinearLayout.LayoutParams(dp(44), dp(44)))

        instructionView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = roundedBackground(Color.argb(190, 0, 0, 0), 12)
        }
        topBar.addView(
            instructionView,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(8), 0, dp(8), 0)
            }
        )

        closeButton = Button(this).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = roundedBackground(Color.argb(200, 38, 50, 56), 12)
            setOnClickListener { handleTopCloseButtonClick() }
        }
        topBar.addView(
            closeButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44))
        )

        previewFrame.addView(
            topBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        )

        val scanGuide = View(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(dp(2), Color.WHITE)
                cornerRadius = dp(12).toFloat()
            }
        }
        previewFrame.addView(
            scanGuide,
            FrameLayout.LayoutParams(dp(300), dp(170), Gravity.CENTER)
        )

        val bottomContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val amountDisplay = amount.trim().let { if (it.isEmpty()) "" else "$it đ" }
        val contextLabel = listOf(phone.trim(), amountDisplay)
            .filter { it.isNotEmpty() }
            .joinToString(" · ")
        if (contextLabel.isNotEmpty()) {
            val contextView = TextView(this).apply {
                text = contextLabel
                setTextColor(Color.WHITE)
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = roundedBackground(Color.argb(175, 0, 0, 0), 10)
            }
            bottomContainer.addView(
                contextView,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            )
        }

        scanMessageView = TextView(this).apply {
            text = "Đưa mã vào khung để quét tự động\nhoặc bấm Chụp ảnh ngay nếu mã mờ"
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = roundedBackground(Color.argb(190, 0, 0, 0), 10)
        }
        bottomContainer.addView(
            scanMessageView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        manualCaptureButton = Button(this).apply {
            text = "Chụp ảnh ngay"
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            setPadding(dp(20), dp(12), dp(20), dp(12))
            background = roundedBackground(Color.rgb(0, 137, 123), 12)
            setOnClickListener {
                if (!cancelledByUser.get() && captureStarted.compareAndSet(false, true)) {
                    captureAfterScan("")
                }
            }
        }
        bottomContainer.addView(
            manualCaptureButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        )

        val bottomContainerParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ).apply { setMargins(dp(22), 0, dp(22), dp(34)) }
        previewFrame.addView(bottomContainer, bottomContainerParams)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            topBar.setPadding(
                dp(16) + insets.left,
                maxOf(dp(28), insets.top + dp(10)),
                dp(16) + insets.right,
                dp(10)
            )
            bottomContainerParams.bottomMargin = dp(24) + insets.bottom
            bottomContainer.layoutParams = bottomContainerParams
            resultPanel.setPadding(
                insets.left,
                insets.top,
                insets.right,
                insets.bottom
            )
            windowInsets
        }

        resultPanel = ScrollView(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.rgb(18, 22, 27))
        }
        val resultContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(20))
        }
        resultImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Ảnh chụp sau khi quét mã đơn"
            setBackgroundColor(Color.BLACK)
        }
        resultContent.addView(
            resultImage,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(260))
        )

        resultStatus = resultText("", 13f, Color.rgb(128, 203, 196), bold = true)
        resultStatus.setPadding(0, dp(10), 0, dp(8))
        resultContent.addView(resultStatus)

        orderCodeView = resultText("", 16f, Color.WHITE, bold = true)
        resultContent.addView(orderCodeView)

        phoneView = resultText("", 14f, Color.rgb(207, 216, 220))
        phoneView.setPadding(0, dp(6), 0, dp(10))
        resultContent.addView(phoneView)

        messageTitleView = resultText("Nội dung tin nhắn", 13f, Color.LTGRAY, bold = true)
        resultContent.addView(messageTitleView)
        smsMessageView = resultText("", 14f, Color.WHITE).apply {
            setTextIsSelectable(true)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = roundedBackground(Color.rgb(32, 38, 46), 10)
        }
        resultContent.addView(
            smsMessageView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(14)
            }
        )

        secondaryButtonsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        addMoreButton = Button(this).apply {
            text = "+ Quét thêm đơn"
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = roundedBackground(Color.rgb(0, 137, 123), 10)
            setOnClickListener {
                retakingLast = false
                resumeScanning()
            }
        }
        retakeButton = Button(this).apply {
            text = "Chụp lại"
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = roundedBackground(Color.rgb(69, 90, 100), 10)
            setOnClickListener {
                retakingLast = true
                resumeScanning()
            }
        }
        secondaryButtonsRow.addView(
            addMoreButton,
            LinearLayout.LayoutParams(0, dp(46), 1.25f).apply { marginEnd = dp(8) }
        )
        secondaryButtonsRow.addView(
            retakeButton,
            LinearLayout.LayoutParams(0, dp(46), 0.75f)
        )
        resultContent.addView(
            secondaryButtonsRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        )

        primaryActionButton = Button(this).apply {
            text = "Xong"
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = roundedBackground(Color.rgb(21, 101, 192), 12)
            setOnClickListener { handlePrimaryActionClick() }
        }
        resultContent.addView(
            primaryActionButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50))
        )

        resultPanel.addView(resultContent)

        root.addView(
            previewFrame,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        root.addView(
            resultPanel,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        setContentView(root)
    }

    private fun updatePreviewChrome() {
        val nextNum = if (retakingLast) {
            maxOf(1, capturedPods.size)
        } else {
            capturedPods.size + 1
        }
        instructionView.text = when {
            recaptureOnly -> "Quét bù mã đơn & chụp lại ảnh POD"
            appendPod -> {
                val totalAfter = existingPodCountBeforeAppend + (if (retakingLast) maxOf(1, capturedPods.size) else capturedPods.size + 1)
                if (retakingLast) "Chụp lại POD #$totalAfter"
                else "Chụp thêm POD #$totalAfter"
            }
            sendSmsAfterScan -> {
                if (retakingLast) "Chụp lại đơn #$nextNum (chưa gửi SMS)"
                else if (capturedPods.isEmpty()) "Quét đơn #1 (chưa gửi SMS)"
                else "Quét đơn #$nextNum · Đã có ${capturedPods.size} POD"
            }
            returnToChat -> {
                if (retakingLast) "Chụp lại đơn #$nextNum cho Zalo"
                else if (capturedPods.isEmpty()) "Quét đơn #1 cho Zalo"
                else "Quét đơn #$nextNum · Đã có ${capturedPods.size} POD"
            }
            else -> "Quét QR / mã vạch đơn"
        }

        closeButton.text = when {
            recaptureOnly -> "Hủy"
            appendPod -> if (capturedPods.isEmpty()) "Hủy" else "Xong (${capturedPods.size})"
            sendSmsAfterScan -> if (capturedPods.isEmpty()) "Bỏ qua" else "Xem (${capturedPods.size})"
            returnToChat -> if (capturedPods.isEmpty()) "Bỏ qua" else "Xem (${capturedPods.size})"
            else -> "Đóng"
        }
    }

    private fun handleTopCloseButtonClick() {
        when {
            recaptureOnly -> cancelRecapture()
            appendPod -> {
                if (capturedPods.isEmpty()) {
                    cancelRecapture()
                } else if (lastCapturedFile != null) {
                    retakingLast = false
                    showMultiPodResultPanel(lastCapturedFile!!)
                } else {
                    finish()
                }
            }
            sendSmsAfterScan -> {
                if (capturedPods.isEmpty()) {
                    // Driver skipped scanning: default 1 order, NO "(1 don)" suffix, send SMS right away.
                    confirmAndDispatchSms(finishImmediately = true)
                } else if (lastCapturedFile != null) {
                    retakingLast = false
                    showMultiPodResultPanel(lastCapturedFile!!)
                } else {
                    confirmAndDispatchSms(finishImmediately = false)
                }
            }
            returnToChat -> {
                if (capturedPods.isEmpty()) {
                    finishZaloFlow()
                } else if (lastCapturedFile != null) {
                    retakingLast = false
                    showMultiPodResultPanel(lastCapturedFile!!)
                } else {
                    finishZaloFlow()
                }
            }
            else -> finish()
        }
    }

    private fun handlePrimaryActionClick() {
        when {
            appendPod -> finish()
            sendSmsAfterScan -> {
                if (smsDispatched.get()) {
                    finish()
                } else {
                    confirmAndDispatchSms(finishImmediately = false)
                }
            }
            returnToChat -> finishZaloFlow()
            else -> finish()
        }
    }

    private fun checkCameraPermissionAndStart() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.CAMERA),
                CAMERA_PERMISSION_REQUEST
            )
        }
    }

    @Deprecated("Deprecated in Android API; retained for compatibility with the app's min SDK")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != CAMERA_PERMISSION_REQUEST) return
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            Toast.makeText(this, "Cần quyền camera để quét mã đơn", Toast.LENGTH_LONG).show()
            if (sendSmsAfterScan && !smsDispatched.get() && capturedPods.isEmpty()) {
                discardDraftAndFinish()
            } else {
                finish()
            }
        }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                cameraProvider = provider

                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(cameraExecutor) { imageProxy -> analyzeFrame(imageProxy) }

                imageCapture = capture
                imageAnalysis = analysis
                provider.unbindAll()
                camera = provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    capture,
                    analysis
                )
                isTorchOn = false
                flashButton.setImageResource(R.drawable.ic_camera_flash_off)
                manualCaptureButton?.apply {
                    isEnabled = true
                    alpha = 1f
                }
                previewView.post {
                    if (previewView.width > 0 && previewView.height > 0) {
                        focusAt(previewView.width / 2f, previewView.height / 2f)
                    }
                }
            } catch (error: Exception) {
                Log.e(TAG, "Không thể mở camera quét mã", error)
                Toast.makeText(this, "Không thể khởi tạo camera", Toast.LENGTH_LONG).show()
                if (sendSmsAfterScan && !smsDispatched.get() && capturedPods.isEmpty()) {
                    discardDraftAndFinish()
                } else {
                    finish()
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun toggleFlash() {
        val cam = camera ?: return
        if (!cam.cameraInfo.hasFlashUnit()) {
            Toast.makeText(this, "Thiết bị không có đèn Flash", Toast.LENGTH_SHORT).show()
            return
        }
        isTorchOn = !isTorchOn
        cam.cameraControl.enableTorch(isTorchOn)
        flashButton.setImageResource(
            if (isTorchOn) R.drawable.ic_camera_flash_on else R.drawable.ic_camera_flash_off
        )
    }

    private fun focusAt(x: Float, y: Float) {
        val cam = camera ?: return
        try {
            val point = previewView.meteringPointFactory.createPoint(x, y)
            val action = FocusMeteringAction.Builder(
                point,
                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
            )
                .setAutoCancelDuration(2, TimeUnit.SECONDS)
                .build()
            cam.cameraControl.startFocusAndMetering(action)
        } catch (_: Exception) {}
    }

    private fun analyzeFrame(imageProxy: androidx.camera.core.ImageProxy) {
        if (cancelledByUser.get() || captureStarted.get() || !isAnalyzing.compareAndSet(false, true)) {
            imageProxy.close()
            return
        }

        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            isAnalyzing.set(false)
            imageProxy.close()
            return
        }

        val scanner = try {
            barcodeScanner
        } catch (error: Exception) {
            isAnalyzing.set(false)
            imageProxy.close()
            Log.e(TAG, "Không khởi tạo được bộ quét mã ML Kit", error)
            if (scannerInitErrorShown.compareAndSet(false, true)) {
                runOnUiThread {
                    if (!cancelledByUser.get() && !isFinishing && !isDestroyed) {
                        scanMessageView.text = "⚠️ Không khởi tạo được bộ quét mã — vẫn có thể chụp ảnh thủ công"
                    }
                }
            }
            return
        }

        var orderCode: String? = null
        try {
            val inputImage = InputImage.fromMediaImage(
                mediaImage,
                imageProxy.imageInfo.rotationDegrees
            )
            scanner.process(inputImage)
                .addOnSuccessListener { barcodes ->
                    orderCode = barcodes.firstOrNull { !it.rawValue.isNullOrBlank() }?.rawValue
                }
                .addOnFailureListener { error ->
                    Log.w(TAG, "Không đọc được mã trong khung hình", error)
                }
                .addOnCompleteListener {
                    imageProxy.close()
                    isAnalyzing.set(false)
                    val detected = orderCode?.trim().orEmpty()
                    if (detected.isNotEmpty()
                        && !cancelledByUser.get()
                        && captureStarted.compareAndSet(false, true)
                    ) {
                        runOnUiThread {
                            if (!cancelledByUser.get() && !isFinishing && !isDestroyed) {
                                captureAfterScan(detected)
                            }
                        }
                    }
                }
        } catch (error: Exception) {
            isAnalyzing.set(false)
            imageProxy.close()
            Log.w(TAG, "Lỗi phân tích khung hình", error)
        }
    }

    private fun captureAfterScan(orderCode: String) {
        imageAnalysis?.clearAnalyzer()
        val cleanOrderCode = orderCode.trim()
        manualCaptureButton?.apply {
            isEnabled = false
            alpha = 0.6f
        }
        scanMessageView.text = if (cleanOrderCode.isNotEmpty()) {
            "Đã quét $cleanOrderCode\nĐang chụp ảnh..."
        } else {
            "Đang chụp ảnh POD..."
        }

        val capture = imageCapture
        if (capture == null) {
            resetScanner("Camera chưa sẵn sàng, hãy quét lại")
            return
        }

        val folder = File(filesDir, "payment_receipts")
        if (!folder.exists() && !folder.mkdirs()) {
            resetScanner("Không tạo được thư mục lưu ảnh")
            return
        }
        val imageName = "${sessionId}_${System.currentTimeMillis()}_${capturedPods.size + 1}"
        val rawFile = File(folder, ".$imageName.capture.jpg")
        val outputFile = File(folder, "$imageName.jpg")

        val outputOptions = ImageCapture.OutputFileOptions.Builder(rawFile).build()
        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onError(exception: ImageCaptureException) {
                    rawFile.delete()
                    Log.e(TAG, "Chụp ảnh đơn hàng thất bại", exception)
                    if (!cancelledByUser.get()) {
                        resetScanner(
                            if (recaptureOnly) "Chụp ảnh lỗi, hãy thử lại"
                            else "Chụp ảnh lỗi, hãy quét lại"
                        )
                    }
                }

                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    if (cancelledByUser.get() || isFinishing || isDestroyed) {
                        rawFile.delete()
                        return
                    }
                    val capturedAt = System.currentTimeMillis()
                    scanMessageView.text = if (cleanOrderCode.isNotEmpty()) {
                        "Đã quét $cleanOrderCode\nĐang tối ưu ảnh..."
                    } else {
                        "Đang tối ưu ảnh POD..."
                    }

                    if (recaptureOnly) {
                        handleRecaptureSave(rawFile, outputFile, cleanOrderCode, capturedAt)
                        return
                    }

                    val isRetake = retakingLast && capturedPods.isNotEmpty()
                    try {
                        cameraExecutor.execute {
                            val savedFile = try {
                                optimizeCapturedImage(rawFile, outputFile)
                            } catch (error: Exception) {
                                Log.w(TAG, "Không nén được ảnh, giữ ảnh gốc", error)
                                rawFile
                            }
                            if (cancelledByUser.get()) {
                                savedFile.delete()
                                if (rawFile != savedFile) rawFile.delete()
                                return@execute
                            }
                            val appContext = applicationContext
                            val stored = if (isRetake) {
                                PaymentTrackingStore.replaceLastOrderCapture(
                                    appContext,
                                    sessionId,
                                    cleanOrderCode,
                                    savedFile.absolutePath,
                                    capturedAt
                                )
                            } else {
                                PaymentTrackingStore.appendOrderCapture(
                                    appContext,
                                    sessionId,
                                    cleanOrderCode,
                                    savedFile.absolutePath,
                                    capturedAt
                                )
                            }
                            if (stored) {
                                PaymentTrackingEventBus.notifyRecordsChanged()
                                FloatingWindowService.refreshPaymentQueueIfVisible()
                            } else {
                                savedFile.delete()
                                if (rawFile != savedFile) rawFile.delete()
                            }
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                if (!stored) {
                                    resetScanner("Không lưu được ảnh POD, hãy thử lại")
                                    return@runOnUiThread
                                }
                                val entry = CapturedPodEntry(cleanOrderCode, savedFile.absolutePath)
                                if (isRetake && capturedPods.isNotEmpty()) {
                                    capturedPods[capturedPods.lastIndex] = entry
                                } else {
                                    capturedPods.add(entry)
                                }
                                retakingLast = false
                                lastCapturedFile = savedFile
                                showMultiPodResultPanel(savedFile)
                            }
                        }
                    } catch (_: RejectedExecutionException) {
                        rawFile.delete()
                    }
                }
            }
        )
    }

    private fun handleRecaptureSave(
        rawFile: File,
        outputFile: File,
        cleanOrderCode: String,
        capturedAt: Long
    ) {
        try {
            cameraExecutor.execute {
                if (cancelledByUser.get()) {
                    rawFile.delete()
                    return@execute
                }
                val savedFile = try {
                    optimizeCapturedImage(rawFile, outputFile)
                } catch (error: Exception) {
                    Log.w(TAG, "Không nén được ảnh, giữ ảnh gốc", error)
                    rawFile
                }
                if (cancelledByUser.get()) {
                    savedFile.delete()
                    if (rawFile != savedFile) rawFile.delete()
                    return@execute
                }
                val appContext = applicationContext
                val updated = PaymentTrackingStore.updateOrderCapture(
                    appContext,
                    sessionId,
                    cleanOrderCode,
                    savedFile.absolutePath,
                    capturedAt
                )
                if (updated) {
                    FloatingWindowService.refreshPaymentQueueIfVisible()
                } else {
                    savedFile.delete()
                    if (rawFile != savedFile) rawFile.delete()
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val toastText = when {
                        !updated -> "Không tìm thấy khoản để cập nhật ảnh POD"
                        cleanOrderCode.isNotEmpty() -> "Đã cập nhật mã đơn & ảnh POD"
                        else -> "Đã cập nhật ảnh POD"
                    }
                    Toast.makeText(
                        this@OrderScanCaptureActivity,
                        toastText,
                        Toast.LENGTH_SHORT
                    ).show()
                    finish()
                }
            }
        } catch (_: RejectedExecutionException) {
            rawFile.delete()
        }
    }

    private fun showMultiPodResultPanel(imageFile: File) {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cameraProvider?.unbindAll()
        camera = null
        isTorchOn = false
        flashButton.setImageResource(R.drawable.ic_camera_flash_off)
        imageCapture = null
        imageAnalysis = null
        previewFrame.visibility = View.GONE
        resultPanel.visibility = View.VISIBLE
        previewBitmap?.recycle()
        previewBitmap = null
        resultImage.setImageDrawable(null)

        if (!isFinishing && !isDestroyed) {
            try {
                cameraExecutor.execute {
                    val decodedPreview = decodeResultPreview(imageFile)
                    runOnUiThread {
                        if (decodedPreview == null) return@runOnUiThread
                        if (isFinishing || isDestroyed || resultPanel.visibility != View.VISIBLE) {
                            decodedPreview.recycle()
                        } else {
                            previewBitmap?.recycle()
                            previewBitmap = decodedPreview
                            resultImage.setImageBitmap(decodedPreview)
                        }
                    }
                }
            } catch (_: RejectedExecutionException) {
            }
        }

        val capturedCount = maxOf(1, capturedPods.size)
        orderCodeView.text = buildCapturedOrdersSummary()

        val lastFour = phone.filter { it.isDigit() }.takeLast(4)
        val amountLabel = amount.trim().let { if (it.isEmpty()) "" else " · Tổng: $it đ" }
        phoneView.text = "SĐT: ...${if (lastFour.isEmpty()) "----" else lastFour}$amountLabel"

        when {
            appendPod -> {
                val totalPods = existingPodCountBeforeAppend + capturedPods.size
                resultStatus.setTextColor(Color.rgb(129, 199, 132))
                resultStatus.text = "✓ Đã lưu thêm ${capturedPods.size} ảnh POD (Tổng: $totalPods POD)"
                messageTitleView.visibility = View.GONE
                smsMessageView.visibility = View.GONE
                secondaryButtonsRow.visibility = View.VISIBLE
                primaryActionButton.text = "Xong ($totalPods POD)"
                primaryActionButton.background = roundedBackground(Color.rgb(46, 125, 50), 12)
            }
            sendSmsAfterScan -> {
                val previewSms = buildFinalSmsMessage(capturedCount)
                val partCount = computeSmsPartCount(previewSms)
                messageTitleView.visibility = View.VISIBLE
                smsMessageView.visibility = View.VISIBLE
                smsMessageView.text = previewSms.ifBlank { "(Không có nội dung)" }
                if (smsDispatched.get()) {
                    messageTitleView.text = "Nội dung SMS đã gửi (${previewSms.length} ký tự · $partCount tin)"
                    secondaryButtonsRow.visibility = View.GONE
                    primaryActionButton.text = "Xong"
                    primaryActionButton.background = roundedBackground(Color.rgb(46, 125, 50), 12)
                } else {
                    val partNote = if (partCount >= 2) {
                        "Nội dung SMS sẽ gửi (${previewSms.length} ký tự · ⚠ $partCount tin)"
                    } else {
                        "Nội dung SMS sẽ gửi (${previewSms.length} ký tự · 1 tin)"
                    }
                    messageTitleView.text = partNote
                    messageTitleView.setTextColor(
                        if (partCount >= 2) Color.rgb(255, 204, 128) else Color.LTGRAY
                    )
                    resultStatus.setTextColor(Color.rgb(128, 203, 196))
                    resultStatus.text = "Chưa gửi SMS · Chụp thêm đơn khác hoặc bấm Gửi SMS bên dưới"
                    secondaryButtonsRow.visibility = View.VISIBLE
                    primaryActionButton.text = "Gửi SMS ($capturedCount đơn)"
                    primaryActionButton.background = roundedBackground(Color.rgb(21, 101, 192), 12)
                }
            }
            returnToChat -> {
                resultStatus.setTextColor(Color.rgb(144, 202, 249))
                resultStatus.text = "Chụp xong $capturedCount POD · Chụp thêm đơn khác hoặc mở Zalo + QR"
                messageTitleView.visibility = View.VISIBLE
                smsMessageView.visibility = View.VISIBLE
                messageTitleView.text = "Thẻ QR chuyển khoản Zalo"
                smsMessageView.text = if (capturedCount >= 2) {
                    "Thẻ QR sẽ hiển thị: Số tiền cần chuyển ($capturedCount đơn) · ${amount.trim()} đ"
                } else {
                    "Thẻ QR sẽ hiển thị: Số tiền cần chuyển · ${amount.trim()} đ"
                }
                secondaryButtonsRow.visibility = View.VISIBLE
                primaryActionButton.text = "Mở Zalo + QR ($capturedCount đơn)"
                primaryActionButton.background = roundedBackground(Color.rgb(0, 104, 255), 12)
            }
            else -> {
                statusHandler.removeCallbacks(refreshSmsStatus)
                smsStatusPollAttempts = 0
                resultStatus.text = "Đang kiểm tra trạng thái tin nhắn..."
                pollSmsStatusOnce()
                messageTitleView.visibility = View.VISIBLE
                smsMessageView.visibility = View.VISIBLE
                messageTitleView.text = "Nội dung tin nhắn"
                smsMessageView.text = initialSmsMessage.ifBlank { "(Không có nội dung)" }
                secondaryButtonsRow.visibility = View.VISIBLE
                primaryActionButton.text = "Xong"
                primaryActionButton.background = roundedBackground(Color.rgb(46, 125, 50), 12)
            }
        }
    }

    private fun buildCapturedOrdersSummary(): String {
        if (capturedPods.isEmpty()) return "Chưa có ảnh POD nào"
        if (capturedPods.size == 1) {
            val code = capturedPods[0].orderCode
            return if (code.isNotEmpty()) "Đã chụp 1 đơn: $code"
            else "Đã chụp 1 ảnh POD (không có mã)"
        }
        val seen = HashSet<String>()
        val lines = StringBuilder("Đã chụp ${capturedPods.size} đơn:")
        capturedPods.forEachIndexed { idx, pod ->
            lines.append('\n').append(idx + 1).append(". ")
            if (pod.orderCode.isEmpty()) {
                lines.append("(Ảnh POD không có mã)")
            } else {
                val dup = !seen.add(pod.orderCode.uppercase())
                lines.append(pod.orderCode)
                if (dup) lines.append(" (trùng mã)")
            }
        }
        return lines.toString()
    }

    private fun buildFinalSmsMessage(orderCount: Int): String {
        if (smsBaseTemplate.isBlank() && !isZeroOrder && initialSmsMessage.isNotBlank()) {
            return initialSmsMessage
        }
        return SmsReplyMatcher.formatSmsPaymentMessage(
            smsBaseTemplate,
            amount,
            smsQuickNote,
            isZeroOrder,
            orderCount
        )
    }

    private fun resolveSmsManager(): SmsManager? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
    }

    private fun computeSmsPartCount(message: String): Int {
        if (message.isEmpty()) return 1
        return try {
            val parts = resolveSmsManager()?.divideMessage(message)
            if (parts != null && parts.isNotEmpty()) parts.size else 1
        } catch (_: Exception) {
            if (message.length > 160) 2 else 1
        }
    }

    private fun confirmAndDispatchSms(finishImmediately: Boolean) {
        if (smsDispatched.get()) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "⚠️ Chưa cấp quyền gửi SMS. Hãy cấp quyền trong App!", Toast.LENGTH_LONG).show()
            return
        }
        val effectiveOrderCount = maxOf(1, capturedPods.size)
        val finalMessage = buildFinalSmsMessage(effectiveOrderCount)
        val partCount = computeSmsPartCount(finalMessage)

        if (partCount >= 2) {
            AlertDialog.Builder(this)
                .setTitle("⚠️ Cảnh báo cước $partCount SMS")
                .setMessage(
                    "Tin nhắn dài (${finalMessage.length} ký tự) sẽ bị nhà mạng tính cước $partCount tin SMS viễn thông.\n\n" +
                        "Nội dung gửi:\n\"$finalMessage\"\n\nBạn có muốn gửi không?"
                )
                .setPositiveButton("Gửi ($partCount tin)") { _, _ ->
                    executeDispatchSms(finalMessage, effectiveOrderCount, partCount, finishImmediately)
                }
                .setNegativeButton("Hủy", null)
                .show()
        } else {
            executeDispatchSms(finalMessage, effectiveOrderCount, partCount, finishImmediately)
        }
    }

    private fun executeDispatchSms(
        finalMessage: String,
        effectiveOrderCount: Int,
        partCount: Int,
        finishImmediately: Boolean
    ) {
        if (!smsDispatched.compareAndSet(false, true)) return
        primaryActionButton.isEnabled = false
        secondaryButtonsRow.visibility = View.GONE
        closeButton.isEnabled = false

        val appContext = applicationContext
        val targetPhone = phone
        val targetSessionId = sessionId

        Thread {
            PaymentTrackingStore.finalizeDraftSmsSession(
                appContext,
                targetSessionId,
                finalMessage,
                effectiveOrderCount
            )
            try {
                val smsManager = resolveSmsManager()
                    ?: throw IllegalStateException("Không truy cập được SmsManager")
                val requestId = UUID.randomUUID().toString()
                val sentIntent = Intent(appContext, SmsSentResultReceiver::class.java).apply {
                    action = "${appContext.packageName}.SMS_SENT.$requestId"
                    putExtra("sessionId", targetSessionId)
                }
                val sentPendingIntent = PendingIntent.getBroadcast(
                    appContext,
                    requestId.hashCode(),
                    sentIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val smsParts = smsManager.divideMessage(finalMessage)
                if (smsParts != null && smsParts.size > 1) {
                    val sentIntents = ArrayList<PendingIntent?>()
                    sentIntents.add(sentPendingIntent)
                    for (i in 1 until smsParts.size) {
                        sentIntents.add(null)
                    }
                    smsManager.sendMultipartTextMessage(targetPhone, null, smsParts, sentIntents, null)
                } else {
                    smsManager.sendTextMessage(targetPhone, null, finalMessage, sentPendingIntent, null)
                }

                runOnUiThread {
                    val notice = if (partCount > 1) {
                        "Đang gửi $partCount SMS → $targetPhone"
                    } else {
                        "Đang gửi SMS → $targetPhone"
                    }
                    Toast.makeText(this@OrderScanCaptureActivity, notice, Toast.LENGTH_SHORT).show()
                    if (finishImmediately || isFinishing || isDestroyed) {
                        finish()
                    } else {
                        primaryActionButton.isEnabled = true
                        primaryActionButton.text = "Xong"
                        primaryActionButton.background = roundedBackground(Color.rgb(46, 125, 50), 12)
                        statusHandler.removeCallbacks(refreshSmsStatus)
                        smsStatusPollAttempts = 0
                        resultStatus.setTextColor(Color.rgb(129, 199, 132))
                        resultStatus.text = "Đang kiểm tra trạng thái tin nhắn..."
                        pollSmsStatusOnce()
                    }
                }
            } catch (error: Exception) {
                PaymentTrackingStore.setSmsStatus(appContext, targetSessionId, false)
                Log.e(TAG, "Lỗi gửi SMS sau khi quét", error)
                runOnUiThread {
                    Toast.makeText(
                        this@OrderScanCaptureActivity,
                        "❌ Lỗi gửi SMS: ${error.message}",
                        Toast.LENGTH_LONG
                    ).show()
                    if (finishImmediately) {
                        finish()
                    } else if (!isFinishing && !isDestroyed) {
                        primaryActionButton.isEnabled = true
                        primaryActionButton.text = "Đóng"
                        resultStatus.setTextColor(Color.rgb(239, 154, 154))
                        resultStatus.text = "SMS gửi thất bại · Ảnh POD đã được lưu"
                    }
                }
            }
        }.start()
    }

    private fun optimizeCapturedImage(sourceFile: File, outputFile: File): File {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(sourceFile.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalStateException("Không đọc được ảnh vừa chụp")
        }

        var sampleSize = 1
        while (maxOf(bounds.outWidth / sampleSize, bounds.outHeight / sampleSize)
            > MAX_STORED_IMAGE_SIDE * 3 / 2) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = BitmapFactory.decodeFile(sourceFile.absolutePath, options)
            ?: throw IllegalStateException("Không giải mã được ảnh vừa chụp")

        var bitmap = decoded
        try {
            val rotation = try {
                ExifInterface(sourceFile).rotationDegrees
            } catch (_: Exception) {
                0
            }
            if (rotation != 0) {
                val rotated = Bitmap.createBitmap(
                    bitmap, 0, 0, bitmap.width, bitmap.height,
                    Matrix().apply { postRotate(rotation.toFloat()) }, true,
                )
                if (rotated !== bitmap) bitmap.recycle()
                bitmap = rotated
            }

            val longestSide = maxOf(bitmap.width, bitmap.height)
            if (longestSide > MAX_STORED_IMAGE_SIDE) {
                val scale = MAX_STORED_IMAGE_SIDE.toFloat() / longestSide
                val scaled = Bitmap.createScaledBitmap(
                    bitmap,
                    maxOf(1, (bitmap.width * scale).toInt()),
                    maxOf(1, (bitmap.height * scale).toInt()),
                    true
                )
                if (scaled !== bitmap) bitmap.recycle()
                bitmap = scaled
            }

            val temporaryFile = File(outputFile.parentFile, ".${outputFile.name}.tmp")
            try {
                temporaryFile.outputStream().use { output ->
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)) {
                        throw IllegalStateException("Không nén được ảnh đơn hàng")
                    }
                    output.flush()
                }

                if (temporaryFile.length() >= sourceFile.length()) {
                    temporaryFile.delete()
                    if (outputFile.exists()) outputFile.delete()
                    return if (sourceFile.renameTo(outputFile)) outputFile else sourceFile
                }
                if (outputFile.exists() && !outputFile.delete()) {
                    throw IllegalStateException("Không thay thế được ảnh đơn hàng cũ")
                }
                if (!temporaryFile.renameTo(outputFile)) {
                    throw IllegalStateException("Không hoàn tất được ảnh đã nén")
                }
                val originalLength = sourceFile.length()
                sourceFile.delete()
                Log.i(TAG, "Ảnh đơn hàng: $originalLength → ${outputFile.length()} bytes")
                return outputFile
            } finally {
                temporaryFile.delete()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun finishZaloFlow() {
        if (!zaloFlowFinished.compareAndSet(false, true)) return
        imageAnalysis?.clearAnalyzer()
        scanMessageView.text = "Đang chuẩn bị ảnh QR Zalo..."
        closeButton.isEnabled = false
        closeButton.alpha = 0.6f
        flashButton.isEnabled = false
        primaryActionButton.isEnabled = false
        secondaryButtonsRow.visibility = View.GONE
        val appContext = applicationContext
        val fallbackQrPath = intent.getStringExtra(EXTRA_QR_IMAGE_PATH).orEmpty()
        val capturedCount = capturedPods.size
        val primaryCode = capturedPods.firstOrNull { it.orderCode.isNotEmpty() }?.orderCode
        Thread {
            val qrImagePath = try {
                PaymentQrShareManager.awaitZaloQrImage(appContext, sessionId, 11_000L)
            } catch (error: Exception) {
                Log.w(TAG, "Could not read the prepared Zalo QR", error)
                fallbackQrPath
            }
            runOnUiThread { completeZaloFlow(primaryCode, capturedCount, qrImagePath) }
        }.start()
    }

    private fun completeZaloFlow(primaryOrderCode: String?, capturedCount: Int, qrImagePath: String) {
        if (isFinishing || isDestroyed) return
        val appContext = applicationContext
        val hasQrImage = qrImagePath.isNotBlank()
        var qrCopied = false
        try {
            if (hasQrImage) {
                PaymentQrShareManager.copyTransferCardToZaloClipboard(appContext, qrImagePath)
                qrCopied = true
            }
        } catch (error: Exception) {
            Log.e(TAG, "Không sao chép được ảnh chuyển khoản vào clipboard", error)
        }

        val scanResult = when {
            capturedCount >= 2 -> "Đã chụp $capturedCount đơn."
            !primaryOrderCode.isNullOrBlank() -> "Đã quét đơn $primaryOrderCode."
            capturedCount == 1 -> "Đã chụp 1 ảnh POD."
            else -> "Đã bỏ qua quét đơn."
        }
        val message = when {
            qrCopied -> "$scanResult QR kèm số tiền đã sao chép; dán ảnh trong chat Zalo rồi bấm Gửi."
            hasQrImage -> "$scanResult Không sao chép được ảnh QR; đang mở Zalo theo số khách."
            else -> "$scanResult Không có ảnh QR sẵn sàng để sao chép; đang mở Zalo theo số khách."
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        var chatOpened = false
        try {
            openZaloChatByPhone()
            chatOpened = true
        } catch (error: Exception) {
            Log.e(TAG, "Không mở được chat Zalo theo số khách sau khi quét", error)
            Toast.makeText(this, "Đã lưu đơn nhưng không mở được Zalo theo số khách.", Toast.LENGTH_LONG).show()
        }
        val statusToSave = when {
            qrCopied -> "draft_ready"
            chatOpened -> "chat_opened"
            else -> null
        }
        if (statusToSave != null) {
            val targetSessionId = sessionId
            Thread {
                if (PaymentTrackingStore.setZaloDeliveryStatus(appContext, targetSessionId, statusToSave)) {
                    PaymentTrackingEventBus.notifyRecordsChanged()
                    FloatingWindowService.refreshPaymentQueueIfVisible()
                }
            }.start()
        }
        finish()
    }

    private fun openZaloChatByPhone() {
        var phoneDigits = phone.filter { it.isDigit() }
        if (phoneDigits.startsWith("84") && phoneDigits.length >= 11) {
            phoneDigits = "0" + phoneDigits.substring(2)
        }
        if (phoneDigits.isEmpty()) throw IllegalArgumentException("Số điện thoại khách không hợp lệ.")

        val zaloIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://zalo.me/${Uri.encode(phoneDigits)}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(zaloIntent)
    }

    private fun resumeScanning() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        captureStarted.set(false)
        previewBitmap?.recycle()
        previewBitmap = null
        resultImage.setImageDrawable(null)
        resultPanel.visibility = View.GONE
        previewFrame.visibility = View.VISIBLE
        updatePreviewChrome()
        scanMessageView.text = if (retakingLast) {
            "Đưa lại mã vào khung hoặc bấm Chụp ảnh ngay"
        } else {
            "Đưa mã đơn tiếp theo vào khung hoặc bấm Chụp ảnh ngay"
        }
        startCamera()
    }

    private fun decodeResultPreview(imageFile: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(imageFile.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        val maxPreviewSide = 1400
        while (maxOf(bounds.outWidth / sampleSize, bounds.outHeight / sampleSize)
            > maxPreviewSide * 3 / 2) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = BitmapFactory.decodeFile(imageFile.absolutePath, options) ?: return null
        val rotation = try {
            ExifInterface(imageFile).rotationDegrees
        } catch (_: Exception) {
            0
        }
        if (rotation == 0) return decoded
        val rotated = Bitmap.createBitmap(
            decoded, 0, 0, decoded.width, decoded.height,
            Matrix().apply { postRotate(rotation.toFloat()) }, true,
        )
        if (rotated !== decoded) decoded.recycle()
        return rotated
    }

    private fun resetScanner(message: String) {
        captureStarted.set(false)
        runOnUiThread {
            scanMessageView.text = message
            manualCaptureButton?.apply {
                isEnabled = true
                alpha = 1f
            }
            imageAnalysis?.setAnalyzer(cameraExecutor) { imageProxy -> analyzeFrame(imageProxy) }
        }
    }

    private fun readSmsStatus(appContext: Context): Pair<String, String> {
        val record = PaymentTrackingStore.findRecord(appContext, sessionId)
        if (record?.optString("channel") == "zalo") {
            val deliveryStatus = record.optString("deliveryStatus")
            val message = if (deliveryStatus == "sent_confirmed") {
                "Người dùng xác nhận đã gửi qua chat Zalo"
            } else {
                "QR kèm số tiền đã sao chép · dán vào chat Zalo rồi tự bấm Gửi"
            }
            return Pair("zalo", message)
        }
        val status = record?.optString("smsStatus")
        val message = when (status) {
            "sent" -> "SMS đã được gửi lên mạng · Ảnh lưu trên thiết bị"
            "simulated" -> "SMS ảo đã nằm trong mục Đã gửi, khách không nhận · Ảnh lưu trên thiết bị"
            "failed" -> "SMS gửi thất bại · Ảnh đã lưu, hãy kiểm tra trước khi dùng"
            else -> "Đang chờ kết quả gửi SMS · Ảnh lưu trên thiết bị"
        }
        return Pair(status ?: "sending", message)
    }

    private fun resultText(
        text: String,
        sizeSp: Float,
        color: Int,
        bold: Boolean = false
    ): TextView = TextView(this).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun roundedBackground(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        statusHandler.removeCallbacks(refreshSmsStatus)
        cameraProvider?.unbindAll()
        camera = null
        if (barcodeScannerDelegate.isInitialized()) {
            try {
                barcodeScanner.close()
            } catch (_: Exception) {}
        }
        previewBitmap?.recycle()
        previewBitmap = null
        cameraExecutor.shutdown()
        super.onDestroy()
    }
}
