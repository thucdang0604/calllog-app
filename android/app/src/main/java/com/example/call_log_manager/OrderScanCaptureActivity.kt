package com.example.call_log_manager

import android.Manifest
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
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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

        private const val TAG = "OrderScanCapture"
        private const val CAMERA_PERMISSION_REQUEST = 2401
        private const val MAX_STORED_IMAGE_SIDE = 2048
        private const val JPEG_QUALITY = 86
    }

    private val sessionId: String by lazy { intent.getStringExtra(EXTRA_SESSION_ID).orEmpty() }
    private val phone: String by lazy { intent.getStringExtra(EXTRA_PHONE).orEmpty() }
    private val amount: String by lazy { intent.getStringExtra(EXTRA_AMOUNT).orEmpty() }
    private val smsMessage: String by lazy { intent.getStringExtra(EXTRA_MESSAGE).orEmpty() }
    private val recaptureOnly: Boolean by lazy { intent.getBooleanExtra(EXTRA_RECAPTURE_ONLY, false) }
    private val returnToChat: Boolean by lazy {
        !recaptureOnly && intent.getBooleanExtra(EXTRA_RETURN_TO_CHAT, false)
    }

    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val statusHandler = Handler(Looper.getMainLooper())
    private val isAnalyzing = AtomicBoolean(false)
    private val captureStarted = AtomicBoolean(false)
    private val zaloFlowFinished = AtomicBoolean(false)
    private val cancelledByUser = AtomicBoolean(false)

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

    private lateinit var previewFrame: FrameLayout
    private lateinit var previewView: PreviewView
    private lateinit var scanMessageView: TextView
    private lateinit var closeButton: Button
    private lateinit var flashButton: ImageButton
    private var manualCaptureButton: Button? = null
    private lateinit var resultPanel: ScrollView
    private lateinit var resultImage: ImageView
    private lateinit var resultStatus: TextView
    private lateinit var orderCodeView: TextView
    private lateinit var phoneView: TextView
    private lateinit var smsMessageView: TextView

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

        if (recaptureOnly) {
            onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = cancelRecapture()
            })
        } else if (returnToChat) {
            onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = finishZaloFlow(null)
            })
        }

        buildScreen()
        checkCameraPermissionAndStart()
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

        val instruction = TextView(this).apply {
            text = if (recaptureOnly) {
                "Quét bù mã đơn & chụp lại ảnh POD"
            } else {
                "Quét QR / mã vạch đơn"
            }
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = roundedBackground(Color.argb(190, 0, 0, 0), 12)
        }
        topBar.addView(
            instruction,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(8), 0, dp(8), 0)
            }
        )

        closeButton = Button(this).apply {
            text = when {
                recaptureOnly -> "Hủy"
                returnToChat -> "Bỏ qua"
                else -> "Đóng"
            }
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
            setOnClickListener {
                when {
                    recaptureOnly -> cancelRecapture()
                    returnToChat -> finishZaloFlow(null)
                    else -> finish()
                }
            }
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

        if (recaptureOnly) {
            val contextLabel = listOf(phone.trim(), amount.trim())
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
        }

        scanMessageView = TextView(this).apply {
            text = if (recaptureOnly) {
                "Đưa mã vào khung để quét tự động\nhoặc bấm Chụp ảnh ngay nếu mã mờ"
            } else {
                "Đưa mã vào khung để quét"
            }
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

        if (recaptureOnly) {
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
        }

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
            setBackgroundColor(Color.BLACK)
        }
        val resultContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(18))
        }
        resultImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Ảnh chụp sau khi quét mã đơn"
        }
        resultContent.addView(
            resultImage,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(310))
        )

        resultStatus = resultText("", 13f, Color.LTGRAY)
        resultStatus.setPadding(0, dp(10), 0, dp(8))
        resultContent.addView(resultStatus)

        orderCodeView = resultText("", 18f, Color.WHITE, bold = true)
        resultContent.addView(orderCodeView)

        phoneView = resultText("", 15f, Color.WHITE)
        phoneView.setPadding(0, dp(6), 0, dp(10))
        resultContent.addView(phoneView)

        val messageTitle = resultText("Nội dung tin nhắn", 14f, Color.LTGRAY, bold = true)
        resultContent.addView(messageTitle)
        smsMessageView = resultText("", 15f, Color.WHITE)
        smsMessageView.setTextIsSelectable(true)
        smsMessageView.setPadding(0, dp(5), 0, dp(16))
        resultContent.addView(smsMessageView)

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val scanAgainButton = Button(this).apply {
            text = "Quét lại"
            setOnClickListener { resumeScanning() }
        }
        val doneButton = Button(this).apply {
            text = "Xong"
            setOnClickListener { finish() }
        }
        buttons.addView(scanAgainButton)
        buttons.addView(doneButton)
        resultContent.addView(buttons)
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
            finish()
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
                previewView.post {
                    if (previewView.width > 0 && previewView.height > 0) {
                        focusAt(previewView.width / 2f, previewView.height / 2f)
                    }
                }
            } catch (error: Exception) {
                Log.e(TAG, "Không thể mở camera quét mã", error)
                Toast.makeText(this, "Không thể khởi tạo camera", Toast.LENGTH_LONG).show()
                finish()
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

        var orderCode: String? = null
        try {
            val inputImage = InputImage.fromMediaImage(
                mediaImage,
                imageProxy.imageInfo.rotationDegrees
            )
            barcodeScanner.process(inputImage)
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
        val imageName = "${sessionId}_${System.currentTimeMillis()}"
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
                    if (recaptureOnly && (cancelledByUser.get() || isFinishing || isDestroyed)) {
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
                        return
                    }

                    try {
                        cameraExecutor.execute {
                            val savedFile = try {
                                optimizeCapturedImage(rawFile, outputFile)
                            } catch (error: Exception) {
                                Log.w(TAG, "Không nén được ảnh, giữ ảnh gốc", error)
                                rawFile
                            }
                            val appContext = applicationContext
                            val previousPath = PaymentTrackingStore.findRecord(appContext, sessionId)
                                ?.optString("imagePath")
                                .orEmpty()
                            PaymentTrackingStore.setOrderCapture(
                                appContext,
                                sessionId,
                                cleanOrderCode,
                                savedFile.absolutePath,
                                capturedAt
                            )
                            PaymentTrackingEventBus.notifyRecordsChanged()
                            FloatingWindowService.refreshPaymentQueueIfVisible()
                            if (previousPath.isNotBlank() && previousPath != savedFile.absolutePath) {
                                File(previousPath).delete()
                            }
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                if (returnToChat) {
                                    finishZaloFlow(cleanOrderCode)
                                } else {
                                    showCapturedResult(savedFile, cleanOrderCode)
                                }
                            }
                        }
                    } catch (error: RejectedExecutionException) {
                        PaymentTrackingStore.setOrderCapture(
                            applicationContext,
                            sessionId,
                            cleanOrderCode,
                            rawFile.absolutePath,
                            capturedAt
                        )
                        PaymentTrackingEventBus.notifyRecordsChanged()
                        FloatingWindowService.refreshPaymentQueueIfVisible()
                        if (!isFinishing && !isDestroyed) {
                            if (returnToChat) {
                                finishZaloFlow(cleanOrderCode)
                            } else {
                                showCapturedResult(rawFile, cleanOrderCode)
                            }
                        }
                    }
                }
            }
        )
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
                    Matrix().apply { postRotate(rotation.toFloat()) }, true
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

    private fun showCapturedResult(imageFile: File, orderCode: String) {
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
                // The activity may be closing while CameraX finishes its capture callback.
            }
        }
        statusHandler.removeCallbacks(refreshSmsStatus)
        smsStatusPollAttempts = 0
        resultStatus.text = "Đang kiểm tra trạng thái tin nhắn..."
        pollSmsStatusOnce()
        orderCodeView.text = "Mã đơn: $orderCode"
        val lastFour = phone.filter { it.isDigit() }.takeLast(4)
        phoneView.text = "4 số cuối SĐT: ${if (lastFour.isEmpty()) "----" else lastFour}"
        smsMessageView.text = smsMessage.ifBlank { "(Không có nội dung)" }
    }

    private fun finishZaloFlow(orderCode: String?) {
        if (!zaloFlowFinished.compareAndSet(false, true)) return
        imageAnalysis?.clearAnalyzer()
        scanMessageView.text = "Đang chuẩn bị ảnh QR Zalo..."
        closeButton.isEnabled = false
        closeButton.alpha = 0.6f
        flashButton.isEnabled = false
        val appContext = applicationContext
        val fallbackQrPath = intent.getStringExtra(EXTRA_QR_IMAGE_PATH).orEmpty()
        Thread {
            val qrImagePath = try {
                PaymentQrShareManager.awaitZaloQrImage(appContext, sessionId, 11_000L)
            } catch (error: Exception) {
                Log.w(TAG, "Could not read the prepared Zalo QR", error)
                fallbackQrPath
            }
            runOnUiThread { completeZaloFlow(orderCode, qrImagePath) }
        }.start()
    }

    private fun completeZaloFlow(orderCode: String?, qrImagePath: String) {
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

        val scanResult = orderCode?.takeIf { it.isNotBlank() }
            ?.let { "Đã quét đơn $it." }
            ?: "Đã bỏ qua quét đơn."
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
        scanMessageView.text = "Đưa mã vào khung để quét"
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
            Matrix().apply { postRotate(rotation.toFloat()) }, true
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
        if (barcodeScannerDelegate.isInitialized()) barcodeScanner.close()
        previewBitmap?.recycle()
        previewBitmap = null
        cameraExecutor.shutdown()
        super.onDestroy()
    }
}
