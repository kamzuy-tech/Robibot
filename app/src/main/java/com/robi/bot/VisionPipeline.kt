package com.robi.bot

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Satu kamera, tiga fungsi: deteksi wajah (ikuti pemilik), deteksi gerak (pengawasan),
 * dan JPEG terbaru untuk streaming web / snapshot / Gemini.
 */
@androidx.annotation.OptIn(ExperimentalGetImage::class)
class VisionPipeline(
    private val ctx: android.content.Context,
    private val owner: LifecycleOwner,
    private val st: Settings
) {
    /** Koordinat dinormalisasi 0..1 pada frame tegak. h = tinggi wajah / tinggi frame. */
    data class Face(val cx: Float, val cy: Float, val h: Float, val smile: Float)

    @Volatile var lastJpeg: ByteArray? = null
    @Volatile var frameSeq = 0L
    @Volatile var running = false
    @Volatile var face: Face? = null
    @Volatile var faceTs = 0L
    val viewers = AtomicInteger(0)

    /** Dipanggil di main thread (callback ML Kit). */
    var onFace: ((Face?) -> Unit)? = null
    /** Dipanggil di thread kamera. */
    var onMotion: ((Float) -> Unit)? = null
    var motionThreshold = 6f

    private val exec = Executors.newSingleThreadExecutor()
    private val detector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .setMinFaceSize(0.08f)
            .build()
    )

    private var lastJpegMs = 0L
    private var lastFaceMs = 0L
    private var lastCmpMs = 0L
    private var lastMotionMs = 0L
    private var prev: IntArray? = null
    private val GW = 32
    private val GH = 24

    fun currentFace(now: Long): Face? = face?.takeIf { now - faceTs < 700 }

    fun snapshot(): ByteArray? = lastJpeg

    fun start() {
        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            try {
                val provider = future.get()
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(640, 480))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(exec, analyzer)
                val sel = if (st.useBackCamera) CameraSelector.DEFAULT_BACK_CAMERA
                else CameraSelector.DEFAULT_FRONT_CAMERA
                provider.unbindAll()
                provider.bindToLifecycle(owner, sel, analysis)
                running = true
            } catch (e: Exception) {
                Log.e("Vision", "kamera gagal", e)
            }
        }, ContextCompat.getMainExecutor(ctx))
    }

    private val analyzer = ImageAnalysis.Analyzer { proxy ->
        val now = SystemClock.elapsedRealtime()
        try {
            motion(proxy, now)
            val interval = if (viewers.get() > 0) 120L else 700L
            if (now - lastJpegMs >= interval) {
                lastJpegMs = now
                encode(proxy)
            }
        } catch (e: Exception) {
            Log.w("Vision", "frame", e)
        }

        val media = proxy.image
        if (media != null && now - lastFaceMs >= 140) {
            lastFaceMs = now
            val rot = proxy.imageInfo.rotationDegrees
            val upW = if (rot % 180 == 0) proxy.width else proxy.height
            val upH = if (rot % 180 == 0) proxy.height else proxy.width
            detector.process(InputImage.fromMediaImage(media, rot))
                .addOnSuccessListener { faces ->
                    val big = faces.maxByOrNull { it.boundingBox.height() }
                    val f = big?.let {
                        val b = it.boundingBox
                        Face(
                            b.exactCenterX() / upW,
                            b.exactCenterY() / upH,
                            b.height().toFloat() / upH,
                            it.smilingProbability ?: 0f
                        )
                    }
                    face = f
                    if (f != null) faceTs = SystemClock.elapsedRealtime()
                    onFace?.invoke(f)
                }
                .addOnCompleteListener { proxy.close() }
        } else {
            proxy.close()
        }
    }

    private fun motion(p: ImageProxy, now: Long) {
        if (now - lastCmpMs < 200) return
        lastCmpMs = now
        val y = p.planes[0]
        val buf = y.buffer
        val cur = IntArray(GW * GH)
        for (gy in 0 until GH) {
            for (gx in 0 until GW) {
                val px = gx * p.width / GW
                val py = gy * p.height / GH
                cur[gy * GW + gx] = buf.get(py * y.rowStride + px * y.pixelStride).toInt() and 0xFF
            }
        }
        val pv = prev
        prev = cur
        if (pv == null) return
        var sum = 0
        for (i in cur.indices) sum += abs(cur[i] - pv[i])
        val score = sum.toFloat() / cur.size
        if (score > motionThreshold && now - lastMotionMs > 1000) {
            lastMotionMs = now
            onMotion?.invoke(score)
        }
    }

    private fun encode(proxy: ImageProxy) {
        val w = proxy.width
        val h = proxy.height
        val yuv = YuvImage(toNv21(proxy), ImageFormat.NV21, w, h, null)
        val out = ByteArrayOutputStream(48_000)
        yuv.compressToJpeg(Rect(0, 0, w, h), 65, out)
        var jpeg = out.toByteArray()
        val rot = proxy.imageInfo.rotationDegrees
        if (rot != 0) {
            val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            val m = Matrix().apply { postRotate(rot.toFloat()) }
            val rb = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            val o2 = ByteArrayOutputStream(48_000)
            rb.compress(Bitmap.CompressFormat.JPEG, 70, o2)
            jpeg = o2.toByteArray()
            bmp.recycle()
            rb.recycle()
        }
        lastJpeg = jpeg
        frameSeq++
    }

    private fun toNv21(p: ImageProxy): ByteArray {
        val w = p.width
        val h = p.height
        val yP = p.planes[0]
        val uP = p.planes[1]
        val vP = p.planes[2]
        val out = ByteArray(w * h * 3 / 2)
        var pos = 0
        val yb = yP.buffer
        for (row in 0 until h) {
            yb.position(row * yP.rowStride)
            yb.get(out, pos, w)
            pos += w
        }
        val ub = uP.buffer
        val vb = vP.buffer
        for (row in 0 until h / 2) {
            for (col in 0 until w / 2) {
                out[pos++] = vb.get(row * vP.rowStride + col * vP.pixelStride)
                out[pos++] = ub.get(row * uP.rowStride + col * uP.pixelStride)
            }
        }
        return out
    }
}
