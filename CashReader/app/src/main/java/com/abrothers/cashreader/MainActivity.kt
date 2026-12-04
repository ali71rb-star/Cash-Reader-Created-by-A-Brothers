package com.abrothers.cashreader

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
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
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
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
import com.google.mlkit.vision.text.Text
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

    /** One piece of evidence: number read from the note (N) or colour of the note (C). */
    private class Vote(val amount: Int, val weight: Int, val source: Char)

    private val votes = ArrayDeque<Vote>()
    private var lastAnnounced: Int? = null
    private var lastFinishedAt = 0L
    private var emptyFrames = 0
    private var lastLogKey = ""
    private var vetoAmount: Int? = null
    private var vetoCount = 0
    private var lastFrameAt = 0L

    // A note held upside down / sideways is found by also trying the image rotated: 0, 180, 0, 90, 0, 270 ...
    private val rotSeq = intArrayOf(0, 180, 0, 90, 0, 270)
    private var rotIdx = 0
    private var nullStreak = 0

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
        speaker.syncEngine()      // picks up a TTS engine changed in Settings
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

    private fun pick(en: String, ur: String) = if (settings.ttsLang == "ur") ur else en

    private fun toggleTorch() {
        val cam = camera
        if (cam == null || !cam.cameraInfo.hasFlashUnit()) {
            statusText.text = pick(Phrases.NO_FLASH_EN, Phrases.NO_FLASH_UR)
            speaker.stop()
            speaker.say(Phrases.NO_FLASH_EN, Phrases.NO_FLASH_UR)
            return
        }
        torchOn = !torchOn
        applyTorch()
        statusText.text = pick(Phrases.flashEn(torchOn), Phrases.flashUr(torchOn))
        flashButton.contentDescription = Phrases.flashEn(torchOn)
        ErrorLog.info(this, "Torch", if (torchOn) "on" else "off")
        // announce it, so a blind user knows what happened
        speaker.stop()
        speaker.say(Phrases.flashEn(torchOn), Phrases.flashUr(torchOn)) {
            if (scanning) statusText.text = "Scanning…"
        }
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
            val colour = try { ColorClassifier.analyze(media) } catch (e: Throwable) {
                ErrorLog.error(this, "Colour", e); null
            }
            val input = InputImage.fromMediaImage(media, total)
            recognizer.process(input)
                .addOnSuccessListener { text -> handleText(text, extra, w, h, colour) }
                .addOnFailureListener { e -> ErrorLog.error(this, "OCR", e) }
                .addOnCompleteListener { proxy.close() }
        } catch (e: Throwable) {
            ErrorLog.error(this, "Analyze", e)
            proxy.close()
        }
    }

    private fun handleText(text: Text, extra: Int, w: Int, h: Int, colour: ColorClassifier.Result?) {
        if (!scanning) return
        val side = minOf(w, h)
        val pieces = DenominationParser.pieces(text)
        val result = DenominationParser.analyze(pieces, minNumeral = (0.10f * side).toInt())
        val hints = DenominationParser.hints(pieces, minSize = (0.03f * side).toInt().coerceAtLeast(14))
        val dom = colour?.dominant
        val amount = result.amount
        val fresh = ArrayList<Vote>()
        var note = ""

        // 1) number read from the note, checked against its colour
        if (amount != null) {
            var weight = if (result.confirmed) 3 else 1
            if (dom != null) {
                if (ColorClassifier.compatible(amount, dom)) {
                    weight += 1
                    vetoAmount = null; vetoCount = 0
                    note += "colour-agrees "
                } else {
                    // number and colour disagree (e.g. "500" read on a brown note): the number is doubted,
                    // unless the same number keeps coming back (then the colour reading is probably wrong: background, light)
                    if (vetoAmount == amount) vetoCount++ else { vetoAmount = amount; vetoCount = 1 }
                    weight = if (vetoCount >= 6) 1 else if (result.confirmed) 2 else 0
                    note += "colour-conflict(x$vetoCount) "
                }
            } else {
                vetoAmount = null; vetoCount = 0
            }
            if (weight > 0) fresh.add(Vote(amount, weight, 'N'))
        }

        // 2) colour of the note (only when a note is really in view: STATE / BANK / PAKISTAN / RUPEES seen)
        var colourAmount: Int? = null
        if (colour != null && dom != null && hints.context) {
            val ca = ColorClassifier.amountFor(dom, hints)
            if (ca != null) {
                colourAmount = ca.first
                fresh.add(Vote(ca.first, ca.second, 'C'))
            }
        }

        if (ErrorLog.enabled(this)) {
            val key = "$amount|$dom|$colourAmount|$note"
            if (key != lastLogKey) {
                lastLogKey = key
                ErrorLog.info(
                    this, "Scan",
                    "number=$amount confirmed=${result.confirmed} rot=$extra colour=${dom ?: "unclear"} " +
                        "mix=[${colour?.describe() ?: "n/a"}] context=${hints.context} colourAmount=$colourAmount " +
                        "note=${note.trim()}  text=" +
                        pieces.take(14).joinToString { "${it.text}(${it.size};r=${"%.1f".format(it.ratio)})" }
                )
            }
        }

        if (amount != null) nullStreak = 0 else {
            nullStreak++
            if (nullStreak % 2 == 0) rotIdx = (rotIdx + 1) % rotSeq.size   // try the note upside down / sideways
        }

        if (fresh.isEmpty()) {
            emptyFrames++
            if (emptyFrames >= 6) {          // note taken away: next note is announced at once
                lastAnnounced = null
                votes.clear()
            }
            return
        }
        emptyFrames = 0
        votes.addAll(fresh)
        while (votes.size > 8) votes.removeFirst()
        decide()
    }

    private fun decide() {
        val sums = HashMap<Int, Int>()
        for (v in votes) sums[v.amount] = (sums[v.amount] ?: 0) + v.weight
        val ranked = sums.entries.sortedByDescending { it.value }
        val top = ranked[0]
        val second = if (ranked.size > 1) ranked[1].value else 0
        // enough evidence (number words, or several agreeing frames, or number + colour) and clearly ahead of any other reading
        if (top.value < 3 || top.value <= second) return

        val best = top.key
        val now = SystemClock.elapsedRealtime()
        // same note still in front of the camera: repeat 2 seconds after the voice finished
        if (best == lastAnnounced && now - lastFinishedAt < 2000) return
        val fromNumber = votes.any { it.amount == best && it.source == 'N' }
        val fromColour = votes.any { it.amount == best && it.source == 'C' }
        val source = when {
            fromNumber && fromColour -> "number+colour"
            fromColour -> "colour"
            else -> "number"
        }
        votes.clear()
        announce(best, source)
        lastAnnounced = best
    }

    private fun announce(amount: Int, source: String) {
        val text = Phrases.amount(amount, if (settings.ttsDefault) settings.ttsLang else "en")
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
        ErrorLog.info(
            this, "Announce",
            "amount=$amount source=$source tts=${settings.ttsDefault} voice=${settings.voice} lang=${settings.ttsLang}"
        )
        lastFinishedAt = SystemClock.elapsedRealtime()
        speaker.speakAmount(amount, settings.ttsDefault, settings.voice) {
            lastFinishedAt = SystemClock.elapsedRealtime()
            if (scanning) statusText.text = "Scanning…"
        }
    }
}
