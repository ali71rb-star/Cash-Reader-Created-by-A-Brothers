package com.abrothers.cashreader

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.util.Size
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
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
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var torchOn = false
    private var scanning = false

    private var lastFrameAt = 0L
    private val recent = ArrayDeque<Int?>()
    private var lastAnnounced: Int? = null
    private var lastAnnounceAt = 0L
    private var emptyFrames = 0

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
    }

    override fun onResume() {
        super.onResume()
        statusText.text = "Scanning…"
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
        beeper.stop()
        speaker.stop()
        try { provider?.unbindAll() } catch (e: Throwable) { ErrorLog.error(this, "Camera unbind", e) }
        camera = null
    }

    override fun onDestroy() {
        super.onDestroy()
        speaker.shutdown()
        try { recognizer.close() } catch (_: Throwable) { }
        executor.shutdown()
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val p = future.get()
                provider = p
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(1280, 720))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(executor) { proxy -> analyze(proxy) }
                p.unbindAll()
                camera = p.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                applyTorch()
                scanning = true
                recent.clear(); emptyFrames = 0; lastAnnounced = null
                beeper.start()
            } catch (e: Throwable) {
                ErrorLog.error(this, "Camera start", e)
                statusText.text = "Camera error - see Error Log"
            }
        }, ContextCompat.getMainExecutor(this))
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
        if (media == null || !scanning || speaker.busy || now - lastFrameAt < 350) {
            proxy.close()
            return
        }
        lastFrameAt = now
        try {
            val input = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
            recognizer.process(input)
                .addOnSuccessListener { text -> onDetected(DenominationParser.best(DenominationParser.pieces(text))) }
                .addOnFailureListener { e -> ErrorLog.error(this, "OCR", e) }
                .addOnCompleteListener { proxy.close() }
        } catch (e: Throwable) {
            ErrorLog.error(this, "Analyze", e)
            proxy.close()
        }
    }

    private fun onDetected(best: Int?) {
        if (!scanning) return
        recent.addLast(best)
        while (recent.size > 4) recent.removeFirst()

        if (best == null) {
            emptyFrames++
            if (emptyFrames >= 6) lastAnnounced = null   // note taken away: ready to announce again
            return
        }
        emptyFrames = 0
        val agree = recent.takeLast(3).count { it == best }
        if (agree < 2) return

        val now = SystemClock.elapsedRealtime()
        if (best == lastAnnounced && now - lastAnnounceAt < 8000) return
        announce(best)
        lastAnnounced = best
        lastAnnounceAt = now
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
        resultCard.visibility = android.view.View.VISIBLE
        speaker.speakAmount(amount, settings.ttsDefault, settings.voice) {
            if (scanning) statusText.text = "Scanning…"
        }
    }
}
