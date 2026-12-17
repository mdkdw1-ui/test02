package com.dsa.test02

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var resultView: TextView
    private lateinit var endpointView: EditText
    private lateinit var partialView: CheckBox
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("tr_prefs", MODE_PRIVATE)
        val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(32, 32, 32, 32)
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
        val bars = insets.getInsets(
        WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
        )
        v.setPadding(32 + bars.left, 32 + bars.top, 32 + bars.right, 32 + bars.bottom)
        insets
        }
        root.addView(TextView(this).apply {
            text = "화면 글자 인식 + 자동 번역\n중국어·한국어·영어 화면을 캡처해 글자를 읽고 한국어로 번역합니다. OCR은 기기 안에서 처리됩니다."
            textSize = 16f
        })
        partialView = CheckBox(this).apply {
            text = "부분 화면만 (가운데 영역)"
            isChecked = prefs.getBoolean("partial", false)
        }
        root.addView(partialView)
        endpointView = EditText(this).apply {
            hint = "번역 서버 주소 (비우면 기본 서버)"
            setText(prefs.getString("endpoint", ""))
        }
        root.addView(endpointView)
        root.addView(Button(this).apply {
            text = "플로팅 버튼 띄우기"
            setOnClickListener { requestCapture() }
        })
        resultView = TextView(this).apply {
            text = "버튼을 누르고 화면 공유를 허용한 뒤, 번역할 화면으로 이동하세요. 3초 뒤 캡처합니다."
            textSize = 16f
            setTextIsSelectable(true)
        }
        root.addView(ScrollView(this).apply { addView(resultView) })
        setContentView(root)
        // 앱 실행 시 권한을 확인하고, 없으면 바로 권한 화면을 엽니다.
        handler.postDelayed({ checkPermissionsOnLaunch() }, 400)
    }

    private var permissionFlowStarted = false

    private fun checkPermissionsOnLaunch() {
        if (permissionFlowStarted) return
        permissionFlowStarted = true
        if (!Settings.canDrawOverlays(this)) {
            resultView.text = "다른 앱 위에 표시 권한을 허용해 주세요."
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        } else if (ProjectionHolder.projection == null) {
            resultView.text = "화면 공유를 허용하면 플로팅 버튼이 뜹니다."
            requestCapture()
        }
    }

    override fun onResume() {
        super.onResume()
        // 권한 화면에서 돌아오면 다음 권한(화면 공유)으로 이어갑니다.
        if (permissionFlowStarted && Settings.canDrawOverlays(this) &&
            ProjectionHolder.projection == null && ::resultView.isInitialized
        ) {
            handler.postDelayed({ requestCapture() }, 400)
        }
    }

    private fun requestCapture() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            resultView.text = "다른 앱 위에 표시를 허용한 뒤 다시 눌러 주세요."
            return
        }
        val prefs = getSharedPreferences("tr_prefs", MODE_PRIVATE)
        prefs.edit()
            .putBoolean("partial", partialView.isChecked)
            .putString("endpoint", endpointView.text.toString().trim())
            .apply()
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE)
            as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), 1001)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1001 || resultCode != RESULT_OK || data == null) {
            resultView.text = "화면 공유가 허용되지 않았습니다."
            return
        }
        val serviceIntent = Intent(this, CaptureService::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE)
            as MediaProjectionManager
        projection = manager.getMediaProjection(resultCode, data).also { proj ->
            proj.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    virtualDisplay?.release()
                    virtualDisplay = null
                }
            }, handler)
        }
        ProjectionHolder.projection = projection
        ProjectionHolder.endpoint = endpointView.text.toString().trim()
        resultView.text = "플로팅 버튼이 떴습니다. 눌러서 전체/부분 번역을 고르세요."
        moveTaskToBack(true)
    }

    private fun capture() {
        val proj = projection ?: return
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val reader = ImageReader.newInstance(
            width, height, PixelFormat.RGBA_8888, 2
        )
        imageReader = reader
        virtualDisplay = proj.createVirtualDisplay(
            "screen-translate", width, height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface, null, handler
        )
        handler.postDelayed({
            val image = reader.acquireLatestImage()
            if (image == null) {
                showResult("캡처에 실패했습니다. 다시 시도해 주세요.")
                cleanup()
                return@postDelayed
            }
            val plane = image.planes[0]
            val rowPadding = plane.rowStride - plane.pixelStride * width
            val bitmap = Bitmap.createBitmap(
                width + rowPadding / plane.pixelStride, height,
                Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(plane.buffer)
            image.close()
            cleanup()
            val cropped = Bitmap.createBitmap(bitmap, 0, 0, width, height)
            val target = if (partialView.isChecked) {
                Bitmap.createBitmap(
                    cropped, width / 5, height / 4,
                    width * 3 / 5, height / 2
                )
            } else cropped
            recognize(target)
        }, 700)
    }

    private fun cleanup() {
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        projection?.stop()
        projection = null
        stopService(Intent(this, CaptureService::class.java))
    }

    private fun recognize(bitmap: Bitmap) {
        val image = InputImage.fromBitmap(bitmap, 0)
        val recognizers = listOf(
            TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()),
            TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()),
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        )
        val results = mutableListOf<String>()
        var remaining = recognizers.size
        for (recognizer in recognizers) {
            recognizer.process(image)
                .addOnSuccessListener { text ->
                    if (text.text.isNotBlank()) results.add(text.text)
                }
                .addOnCompleteListener {
                    remaining--
                    if (remaining == 0) {
                        val merged = results.distinct()
                            .maxByOrNull { it.length } ?: ""
                        if (merged.isBlank()) {
                            showResult("글자를 찾지 못했습니다.")
                        } else {
                            translate(merged)
                        }
                    }
                }
        }
    }

    private fun translate(source: String) {
        showResult("인식 결과:\n$source\n\n번역 중...")
        val endpoint = endpointView.text.toString().trim()
        thread {
            val translated = try {
                val url = if (endpoint.isNotBlank()) {
                    endpoint + "?q=" + URLEncoder.encode(source, "UTF-8") +
                        "&langpair=zh|ko"
                } else {
                    "https://api.mymemory.translated.net/get?q=" +
                        URLEncoder.encode(source.take(450), "UTF-8") +
                        "&langpair=zh|ko"
                }
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 10000
                conn.readTimeout = 15000
                val body = conn.inputStream.bufferedReader().readText()
                JSONObject(body).optJSONObject("responseData")
                    ?.optString("translatedText")?.ifBlank { null }
                    ?: body
            } catch (e: Exception) {
                "번역 서버 연결 실패: ${e.message}\n중국에서 막히면 설정에 다른 번역 서버 주소를 넣어 주세요."
            }
            handler.post {
                showResult("인식 결과:\n$source\n\n번역:\n$translated")
            }
        }
    }

    private fun showResult(text: String) {
        handler.post {
            resultView.text = text
            val intent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            }
            startActivity(intent)
        }
    }
}
