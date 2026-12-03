package com.abrothers.cashreader

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.camera2.CaptureRequest
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExtendableBuilder
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var statusText: TextView
    private lateinit var resultCard: LinearLayout
    private lateinit var resultImage: ImageView
    private lateinit var resultText: TextView
    private lateinit var flashButton: Button

    private lateinit var settings: AppSettings
    private lateinit var speaker: Speaker
    private lateinit var beeper: Beeper
    private lateinit var executor: ExecutorService
    private val handler = Handler(Looper.getMainLooper())
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var torchOn = false
    private var scanning = false
    private var startAttempts = 0

    private var lastFrameAt = 0L
    private val votes = ArrayDeque<Pair<Int, Int>>()   // (amount, weight) of the last frames
    private var lastAnnounced: Int? = null
    private var lastFinishedAt = 0L
    private var emptyFrames = 0
    private var lastLogged = -1

    // A note held upside down / sideways is found by also trying the image rotated: 0, 180, 0, 90, 0, 270 ...
    private val rotSeq = intArrayOf(0, 180, 0, 90, 0, 270)
    private var rotIdx = 0
    private var nullStreak = 0
    private var lastGuideAt = 0L

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera() else statusText.text = "Camera permission is needed"
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        previewView = findViewById(R.id.previewView)
        statusText = findViewById(R.id.statusText)
        resultCard = findViewById(R.id.resultCard)
        resultImage = findViewById(R.id.resultImage)
        resultText = findViewById(R.id.resultText)
        flashButton = findViewById(R.id.flashButton)

        settings = AppSettings(this)
        speaker = Speaker(this)
        beeper = Beeper(this) { scanning && !speaker.busy }
        executor = Executors.newSingleThreadExecutor()
        torchOn = settings.autoFlash

        flashButton.setOnClickListener { toggleTorch() }
        findViewById<Button>(R.id.settingsButton).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        // Tap the preview to focus on that spot
        previewView.setOnTouchListener { v, ev ->
            if (ev.action == MotionEvent.ACTION_UP) { focusAt(ev.x, ev.y); v.performClick() }
            true
        }
    }

    override fun onResume() {
        super.onResume()
        statusText.text = "Scanning…"
        startAttempts = 0
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // Leaving for Settings (or any other screen) stops scanning and the beep; coming back starts them again in onResume.
    override fun onPause() {
        super.onPause()
        scanning = false
        handler.removeCallbacksAndMessages(null)
        beeper.stop()
        speaker.stop()
        try { provider?.unbindAll() } catch (e: Throwable) { ErrorLog.error(this, "Camera unbind", e) }
        camera = null
        ErrorLog.info(this, "Camera", "stopped")
    }

    override fun onDestroy() {
        super.onDestroy()
        speaker.shutdown()
        try { recognizer.close() } catch (_: Throwable) { }
        executor.shutdown()
    }

    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    private fun <T> tune(builder: ExtendableBuilder<T>) {
        try {
            Camera2Interop.Extender(builder)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                .setCaptureRequestOption(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                )
        } catch (e: Throwable) {
            ErrorLog.error(this, "Camera tune", e)
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val p = future.get()
                provider = p
                val previewBuilder = Preview.Builder()
                val analysisBuilder = ImageAnalysis.Builder()
                    .setTargetResolution(Size(1280, 720))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                tune(previewBuilder)
                tune(analysisBuilder)
                val preview = previewBuilder.build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val analysis = analysisBuilder.build()
                analysis.setAnalyzer(executor) { proxy -> analyze(proxy) }
                p.unbindAll()
                camera = p.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                applyTorch()
                previewView.post { focusAt(previewView.width / 2f, previewView.height / 2f) }
                scanning = true
                startAttempts = 0
                votes.clear(); emptyFrames = 0; nullStreak = 0; lastAnnounced = null
                beeper.start()
                ErrorLog.info(this, "Camera", "started")
            } catch (e: Throwable) {
                ErrorLog.error(this, "Camera start", e)
                if (startAttempts < 3) {
                    startAttempts++
                    handler.postDelayed({
                        if (!isFinishing && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) startCamera()
                    }, 1000)
                } else {
                    statusText.text = "Camera error - see About > Error Log"
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun focusAt(x: Float, y: Float) {
        val cam = camera ?: return
        try {
            val point = previewView.meteringPointFactory.createPoint(x, y)
            cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
        } catch (e: Throwable) {
            ErrorLog.error(this, "Focus", e)
        }
    }

    private fun applyTorch() {
        val cam = camera ?: return
        if (!cam.cameraInfo.hasFlashUnit()) return
        try { cam.cameraControl.enableTorch(torchOn) } catch (e: Throwable) { ErrorLog.error(this, "Torch", e) }
    }

    private fun toggleTorch() {
        val cam = camera
        if (cam == null || !cam.cameraInfo.hasFlashUnit()) {
            statusText.text = "No flashlight available"
            return
        }
        torchOn = !torchOn
        applyTorch()
        statusText.text = if (torchOn) "Flashlight on" else "Flashlight off"
    }

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
    private fun analyze(proxy: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        val media = proxy.image
        if (media == null || !scanning || speaker.busy || now - lastFrameAt < 120) {
            proxy.close()
            return
        }
        lastFrameAt = now
        try {
            val extra = rotSeq[rotIdx]
            val total = (proxy.imageInfo.rotationDegrees + extra) % 360
            val w = if (total % 180 == 0) media.width else media.height
            val h = if (total % 180 == 0) media.height else media.width
            val input = InputImage.fromMediaImage(media, total)
            recognizer.process(input)
                .addOnSuccessListener { text -> handleText(text, extra, w, h) }
                .addOnFailureListener { e -> ErrorLog.error(this, "OCR", e) }
                .addOnCompleteListener { proxy.close() }
        } catch (e: Throwable) {
            ErrorLog.error(this, "Analyze", e)
            proxy.close()
        }
    }

    private fun handleText(text: com.google.mlkit.vision.text.Text, extra: Int, w: Int, h: Int) {
        if (!scanning) return
        val pieces = DenominationParser.pieces(text)
        val result = DenominationParser.analyze(pieces, minNumeral = (0.10f * minOf(w, h)).toInt())
        val amount = result.amount
        if (ErrorLog.enabled(this) && (amount ?: 0) != lastLogged) {
            lastLogged = amount ?: 0
            ErrorLog.info(
                this, "Scan",
                "detected=$amount confirmed=${result.confirmed} rot=$extra  text=" +
                    pieces.take(14).joinToString { "${it.text}(${it.size};r=${"%.1f".format(it.ratio)})" }
            )
        }
        if (amount != null) {
            nullStreak = 0
            onAmount(amount, result.confirmed)
        } else {
            nullStreak++
            if (nullStreak % 2 == 0) rotIdx = (rotIdx + 1) % rotSeq.size
            onNoAmount(text, extra, w, h)
        }
    }

    private fun onAmount(amount: Int, confirmed: Boolean) {
        emptyFrames = 0
        votes.addLast(amount to (if (confirmed) 3 else 1))
        while (votes.size > 5) votes.removeFirst()
        val sums = HashMap<Int, Int>()
        for ((a, wgt) in votes) sums[a] = (sums[a] ?: 0) + wgt
        val ranked = sums.entries.sortedByDescending { it.value }
        val top = ranked[0]
        val second = if (ranked.size > 1) ranked[1].value else 0
        // a frame confirmed by the printed words is enough; a plain number needs 3 agreeing frames and must be clearly ahead
        if (top.value < 3 || top.value <= second) return

        val best = top.key
        val now = SystemClock.elapsedRealtime()
        // same note still in front of the camera: repeat 2 seconds after the voice finished
        if (best == lastAnnounced && now - lastFinishedAt < 2000) return
        votes.clear()
        announce(best)
        lastAnnounced = best
    }

    private fun onNoAmount(text: com.google.mlkit.vision.text.Text, extra: Int, w: Int, h: Int) {
        emptyFrames++
        if (emptyFrames >= 6) {          // note taken away: next note is announced at once
            lastAnnounced = null
            votes.clear()
        }
        if (!settings.guide) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastGuideAt < 2500 || speaker.busy) return
        val rect = DenominationParser.bounds(text)
        val msg = if (rect == null) {
            if (emptyFrames < 4) return
            "Point the camera at the note"
        } else {
            guidanceFor(rect, w, h, extra)
        }
        lastGuideAt = now
        statusText.text = msg
        ErrorLog.info(this, "Guide", msg)
        speaker.speakTts(msg) { if (scanning) statusText.text = "Scanning…" }
    }

    /**
     * Where the note is on the screen -> which way to move the PHONE so the note comes to the middle.
     * Note on the right of the picture -> move the phone right, note low in the picture -> move the phone down, etc.
     */
    private fun guidanceFor(r: Rect, w: Int, h: Int, extra: Int): String {
        val nx = r.exactCenterX() / w - 0.5f
        val ny = r.exactCenterY() / h - 0.5f
        val dx: Float
        val dy: Float
        when (extra) {          // convert from the rotated OCR frame back to what the screen shows
            180 -> { dx = -nx; dy = -ny }
            90 -> { dx = ny; dy = -nx }
            270 -> { dx = -ny; dy = nx }
            else -> { dx = nx; dy = ny }
        }
        val size = maxOf(r.width() / w.toFloat(), r.height() / h.toFloat())
        val edge = r.left < w * 0.02f || r.top < h * 0.02f || r.right > w * 0.98f || r.bottom > h * 0.98f
        return when {
            dx > 0.15f -> "Move phone right"
            dx < -0.15f -> "Move phone left"
            dy > 0.15f -> "Move phone down"
            dy < -0.15f -> "Move phone up"
            edge -> "Move phone away"
            size < 0.40f -> "Move phone closer"
            else -> "Hold phone steady"
        }
    }

    private fun announce(amount: Int) {
        val text = "You have $amount rupees"
        statusText.text = text
        resultText.text = "Rs $amount"
        resultCard.contentDescription = text
        try {
            val bmp: Bitmap? = previewView.bitmap
            if (bmp != null) resultImage.setImageBitmap(bmp)
        } catch (e: Throwable) {
            ErrorLog.error(this, "Snapshot", e)
        }
        resultCard.visibility = View.VISIBLE
        ErrorLog.info(this, "Announce", "amount=$amount tts=${settings.ttsDefault} voice=${settings.voice}")
        lastFinishedAt = SystemClock.elapsedRealtime()
        speaker.speakAmount(amount, settings.ttsDefault, settings.voice) {
            lastFinishedAt = SystemClock.elapsedRealtime()
            if (scanning) statusText.text = "Scanning…"
        }
    }
}
