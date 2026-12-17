package com.dsa.test02

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 설정·권한 화면.
 *
 * 실제 캡처와 번역은 [CaptureService]가 맡고, 여기서는 다른 앱 위에 표시 권한과
 * 화면 공유 허용을 받아 서비스를 띄우는 일만 합니다.
 */
class MainActivity : Activity() {
    private lateinit var resultView: TextView
    private lateinit var endpointView: EditText
    private lateinit var partialView: CheckBox
    private lateinit var testView: TextView
    private val handler = Handler(Looper.getMainLooper())

    // 자동 권한 흐름 단계: 0=시작 전, 1=다른 앱 위에 표시 화면으로 보냄,
    // 2=화면 공유를 이미 요청함(허용/거부 후 다시 자동으로 묻지 않음)
    private var permissionStage = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("tr_prefs", MODE_PRIVATE)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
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
            text = "번역 서버 확인"
            setOnClickListener { checkEndpoint() }
        })
        testView = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFF555555.toInt())
        }
        root.addView(testView)
        root.addView(Button(this).apply {
            text = "플로팅 버튼 띄우기"
            setOnClickListener { requestCapture() }
        })
        resultView = TextView(this).apply {
            text = "버튼을 누르고 화면 공유를 허용한 뒤, 번역할 화면으로 이동하세요."
            textSize = 16f
            setTextIsSelectable(true)
        }
        root.addView(ScrollView(this).apply { addView(resultView) })
        setContentView(root)
        // 앱 실행 시 권한을 확인하고, 없으면 바로 권한 화면을 엽니다.
        handler.postDelayed({ checkPermissionsOnLaunch() }, 400)
    }

    private fun checkPermissionsOnLaunch() {
        if (permissionStage != 0) return
        if (!Settings.canDrawOverlays(this)) {
            permissionStage = 1
            resultView.text = "다른 앱 위에 표시 권한을 허용해 주세요."
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        } else if (ProjectionHolder.projection == null) {
            permissionStage = 2
            resultView.text = "화면 공유를 허용하면 플로팅 버튼이 뜹니다."
            requestCapture()
        }
    }

    override fun onResume() {
        super.onResume()
        // 다른 앱 위에 표시 권한 화면에서 돌아온 경우에만 다음 권한(화면 공유)으로
        // 이어갑니다. 화면 공유를 거부한 뒤 돌아올 때 다시 묻지 않습니다.
        if (permissionStage == 1 && Settings.canDrawOverlays(this) &&
            ProjectionHolder.projection == null && ::resultView.isInitialized
        ) {
            permissionStage = 2
            handler.postDelayed({ requestCapture() }, 400)
        }
    }

    private fun requestCapture() {
        if (!Settings.canDrawOverlays(this)) {
            permissionStage = 1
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
            as android.media.projection.MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), 1001)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1001 || resultCode != RESULT_OK || data == null) {
            resultView.text = "화면 공유가 허용되지 않았습니다."
            return
        }
        // Android 14+에서는 mediaProjection 타입 포그라운드 서비스를 먼저
        // 시작(startForeground)한 뒤에 getMediaProjection을 불러야 합니다.
        // 순서가 반대면 SecurityException으로 죽어 플로팅 버튼이 뜨지 않습니다.
        // 그래서 결과 코드와 데이터를 서비스에 넘기고, 서비스가 startForeground
        // 후 객체를 만듭니다.
        ProjectionHolder.endpoint = endpointView.text.toString().trim()
        val serviceIntent = Intent(this, CaptureService::class.java).apply {
            putExtra("resultCode", resultCode)
            putExtra("resultData", data)
        }
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        resultView.text = "플로팅 버튼이 떴습니다. 눌러서 전체/부분/원문 위치 번역을 고르세요."
        moveTaskToBack(true)
    }

    /** 설정한 번역 서버가 응답하는지 짧은 문장으로 확인합니다. */
    private fun checkEndpoint() {
        val endpoint = endpointView.text.toString().trim()
        getSharedPreferences("tr_prefs", MODE_PRIVATE).edit()
            .putString("endpoint", endpoint)
            .putBoolean("partial", partialView.isChecked)
            .apply()
        ProjectionHolder.endpoint = endpoint
        testView.text = "확인 중..."
        Thread({
            val started = System.currentTimeMillis()
            val translated = TranslationClient.translate("你好", endpoint)
            val elapsed = System.currentTimeMillis() - started
            handler.post {
                testView.text = if (translated == null) {
                    "번역 서버 응답 없음 (${elapsed}ms). 주소를 확인해 주세요."
                } else {
                    "정상 · 你好 → $translated (${elapsed}ms)"
                }
            }
        }, "endpoint-check").start()
    }
}
