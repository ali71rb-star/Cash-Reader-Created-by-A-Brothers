package com.abrothers.cashreader

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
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
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExtendableBuilder
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.AspectRatio
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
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

    private class Vote(val amount: Int, val weight: Int, val source: Char, val at: Long)

    private val votes = ArrayDeque<Vote>()
    private var lastAnnounced: Int? = null
    private var lastFinishedAt = 0L
    private var emptyFrames = 0
    private var lastLogKey = ""
    private var vetoAmount: Int? = null
    private var vetoCount = 0
    private var lastFrameAt = 0L
    @Volatile private var lastColour: ColorClassifier.Result? = null
    private var lastFocusAt = 0L
    private var oisSupported = false
    private val hideResult = Runnable {
        resultCard.visibility = View.GONE
        if (scanning) statusText.text = "Scanning…"
    }
    private var tiltBusy = false
    private val tiltAngles = intArrayOf(-25, 25, -45, 45)
    private var tiltIdx = 0
    private val refocus = object : Runnable {
        override fun run() {
            if (!scanning) return
            if (emptyFrames >= 3) focusAt(previewView.width / 2f, previewView.height / 2f)
            handler.postDelayed(this, 3000)
        }
    }

    private val rotSeq = intArrayOf(0, 180, 0, 90, 0, 270)
    private var rotIdx = 0
    @Volatile private var nullStreak = 0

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
        oisSupported = DeviceInfo.backOisSupported(this)

        flashButton.setOnClickListener { toggleTorch() }
        findViewById<Button>(R.id.settingsButton).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        previewView.setOnTouchListener { v, ev ->
            if (ev.action == MotionEvent.ACTION_UP) { focusAt(ev.x, ev.y); v.performClick() }
            true
        }
    }

    override fun onResume() {
        super.onResume()
        statusText.text = "Scanning…"
        startAttempts = 0
        speaker.syncEngine()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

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
        if (!oisSupported) return
        try {
            Camera2Interop.Extender(builder).setCaptureRequestOption(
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
                val selector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy(AspectRatio.RATIO_4_3, AspectRatioStrategy.FALLBACK_RULE_AUTO))
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
                    )
                    .build()
                val analysisBuilder = ImageAnalysis.Builder()
                    .setResolutionSelector(selector)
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
                handler.postDelayed(refocus, 3000)
                val resolution = try { analysis.resolutionInfo?.resolution?.toString() } catch (e: Throwable) { null }
                ErrorLog.info(this, "Camera", "started analysis=$resolution ois=$oisSupported")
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

        speaker.stop()
        speaker.say(Phrases.flashEn(torchOn), Phrases.flashUr(torchOn)) {
            if (scanning) statusText.text = "Scanning…"
        }
    }

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
    private fun analyze(proxy: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        val media = proxy.image
        if (media == null || !scanning || speaker.busy || now - lastFrameAt < (if (nullStreak >= 12) 250 else 120)) {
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
                .addOnSuccessListener { text ->
                    var noteColour = colour
                    try {
                        val box = DenominationParser.bounds(text)
                        if (box != null) {
                            val region = rawRegion(box, total, media.width, media.height)
                            if (region != null) ColorClassifier.analyze(media, region)?.let { noteColour = it }
                        }
                    } catch (e: Throwable) {
                        ErrorLog.error(this, "Colour region", e)
                    }
                    handleText(text, extra, w, h, noteColour, null)
                }
                .addOnFailureListener { e -> ErrorLog.error(this, "OCR", e) }
                .addOnCompleteListener { proxy.close() }
        } catch (e: Throwable) {
            ErrorLog.error(this, "Analyze", e)
            proxy.close()
        }
    }

    private fun toRaw(x: Float, y: Float, t: Int, w0: Int, h0: Int): Pair<Float, Float> = when (t) {
        90 -> y to (h0 - 1 - x)
        180 -> (w0 - 1 - x) to (h0 - 1 - y)
        270 -> (w0 - 1 - y) to x
        else -> x to y
    }

    private fun rawRegion(r: Rect, t: Int, w0: Int, h0: Int): IntArray? {
        val corners = arrayOf(
            r.left.toFloat() to r.top.toFloat(), r.right.toFloat() to r.top.toFloat(),
            r.left.toFloat() to r.bottom.toFloat(), r.right.toFloat() to r.bottom.toFloat()
        )
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (c in corners) {
            val p = toRaw(c.first, c.second, t, w0, h0)
            if (p.first < minX) minX = p.first
            if (p.first > maxX) maxX = p.first
            if (p.second < minY) minY = p.second
            if (p.second > maxY) maxY = p.second
        }
        val padX = (maxX - minX) * 0.1f
        val padY = (maxY - minY) * 0.1f
        val left = (minX - padX).toInt().coerceIn(0, w0 - 1)
        val right = (maxX + padX).toInt().coerceIn(0, w0 - 1)
        val top = (minY - padY).toInt().coerceIn(0, h0 - 1)
        val bottom = (maxY + padY).toInt().coerceIn(0, h0 - 1)
        if (right - left < 40 || bottom - top < 40) return null
        return intArrayOf(left, top, right, bottom)
    }

    private fun focusOnText(box: Rect, extra: Int, w: Int, h: Int) {
        val nx = box.exactCenterX() / w
        val ny = box.exactCenterY() / h
        val dx: Float
        val dy: Float
        when (extra) {
            180 -> { dx = 1f - nx; dy = 1f - ny }
            90 -> { dx = ny; dy = 1f - nx }
            270 -> { dx = 1f - ny; dy = nx }
            else -> { dx = nx; dy = ny }
        }
        focusAt(dx * previewView.width, dy * previewView.height)
    }

    private fun tryTilt(colour: ColorClassifier.Result?) {
        if (tiltBusy || !scanning || speaker.busy) return
        val bmp: Bitmap = (try { previewView.bitmap } catch (e: Throwable) { null }) ?: return
        val angle = tiltAngles[tiltIdx]
        tiltIdx = (tiltIdx + 1) % tiltAngles.size
        tiltBusy = true
        try {
            val scale = 1000f / maxOf(bmp.width, bmp.height)
            val m = Matrix()
            if (scale < 1f) m.postScale(scale, scale)
            m.postRotate(angle.toFloat())
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (rotated !== bmp) bmp.recycle()
            recognizer.process(InputImage.fromBitmap(rotated, 0))
                .addOnSuccessListener { text -> handleText(text, 0, rotated.width, rotated.height, colour, angle) }
                .addOnFailureListener { e -> ErrorLog.error(this, "OCR tilt", e) }
                .addOnCompleteListener {
                    tiltBusy = false
                    rotated.recycle()
                }
        } catch (e: Throwable) {
            tiltBusy = false
            ErrorLog.error(this, "Tilt", e)
        }
    }

    private fun handleText(text: Text, extra: Int, w: Int, h: Int, colour: ColorClassifier.Result?, tilt: Int?) {
        if (!scanning) return
        if (tilt == null) lastColour = colour
        val now = SystemClock.elapsedRealtime()
        val rotLabel = if (tilt != null) "tilt$tilt" else extra.toString()
        val side = minOf(w, h)
        val pieces = DenominationParser.pieces(text)
        val result = DenominationParser.analyze(pieces, minNumeral = (0.10f * side).toInt())
        val hints = DenominationParser.hints(pieces, minSize = (0.03f * side).toInt().coerceAtLeast(14))
        val dom = colour?.dominant
        var amount = result.amount
        val colourFrac = if (dom != null && colour != null) colour.fractionOf(dom) else 0f
        val fresh = ArrayList<Vote>()
        var note = ""

        if (amount != null && !result.confirmed && dom != null && colourFrac >= 0.6f) {
            val fixed = ColorClassifier.resolve(amount, dom)
            if (fixed != null && fixed != amount) {
                note += "colour-corrected($amount->$fixed) "
                amount = fixed
            }
        }

        if (amount != null) {
            var weight = if (result.confirmed) 3 else 1
            if (dom != null) {
                if (ColorClassifier.compatible(amount, dom)) {
                    weight += 1
                    vetoAmount = null; vetoCount = 0
                    note += "colour-agrees "
                } else {

                    if (vetoAmount == amount) vetoCount++ else { vetoAmount = amount; vetoCount = 1 }
                    weight = if (result.confirmed) 3 else if (vetoCount >= 3) 1 else 0
                    note += "colour-conflict(x$vetoCount) "
                }
            } else {
                vetoAmount = null; vetoCount = 0
            }
            if (weight > 0) fresh.add(Vote(amount, weight, 'N', now))
        }

        var colourAmount: Int? = null
        if (colour != null && dom != null && hints.context) {
            val ca = ColorClassifier.amountFor(dom, hints, colourFrac)
            if (ca != null) {
                colourAmount = ca.first
                fresh.add(Vote(ca.first, ca.second, 'C', now))
            }
        }

        if (ErrorLog.enabled(this)) {
            val key = "${result.amount}|$amount|$dom|$colourAmount|$note"
            if (key != lastLogKey) {
                lastLogKey = key
                ErrorLog.info(
                    this, "Scan",
                    "read=${result.amount} used=$amount confirmed=${result.confirmed} rot=$rotLabel colour=${dom ?: "unclear"} " +
                        "mix=[${colour?.describe() ?: "n/a"}] context=${hints.context} colourAmount=$colourAmount " +
                        "note=${note.trim()}  text=" +
                        pieces.take(14).joinToString { "${it.text}(${it.size};r=${"%.1f".format(it.ratio)})" }
                )
            }
        }

        if (tilt == null) {
            if (result.amount != null) nullStreak = 0 else {
                nullStreak++
                if (nullStreak % 2 == 0) rotIdx = (rotIdx + 1) % rotSeq.size
                if (nullStreak >= 2 && nullStreak % 3 == 2) tryTilt(colour)
            }
        }

        if (tilt == null && result.amount == null && now - lastFocusAt > 2500) {
            val box = DenominationParser.bounds(text)
            if (box != null) {
                lastFocusAt = now
                focusOnText(box, extra, w, h)
            }
        }

        if (fresh.isEmpty()) {
            if (tilt == null) {
                emptyFrames++
                if (emptyFrames >= 6) {
                    lastAnnounced = null
                    votes.clear()
                }
            }
            return
        }
        emptyFrames = 0
        votes.addAll(fresh)
        while (votes.size > 30) votes.removeFirst()
        decide()
    }

    private fun decide() {
        val nowMs = SystemClock.elapsedRealtime()
        votes.removeAll { nowMs - it.at > 2500 }
        if (votes.isEmpty()) return
        val sums = HashMap<Int, Int>()
        for (v in votes) sums[v.amount] = (sums[v.amount] ?: 0) + v.weight
        val ranked = sums.entries.sortedByDescending { it.value }
        val top = ranked[0]
        val second = if (ranked.size > 1) ranked[1].value else 0

        if (top.value < 3 || top.value <= second) return

        val best = top.key
        val now = SystemClock.elapsedRealtime()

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
        handler.removeCallbacks(hideResult)
        val text = Phrases.amount(amount, if (settings.ttsDefault) settings.ttsLang else "en")
        statusText.text = text
        resultText.text = "Rs $amount"
        resultCard.contentDescription = text
        try {
            val bmp: Bitmap? = previewView.bitmap
            if (bmp != null) {
                val small = Bitmap.createScaledBitmap(bmp, (bmp.width / 4).coerceAtLeast(1), (bmp.height / 4).coerceAtLeast(1), true)
                resultImage.setImageBitmap(small)
                if (small !== bmp) bmp.recycle()
            }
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
            handler.removeCallbacks(hideResult)
            handler.postDelayed(hideResult, 3000)
        }
    }
}
