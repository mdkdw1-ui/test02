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
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView

/**
 * 설정·권한 화면.
 *
 * 실제 캡처와 번역은 [CaptureService]가 맡고, 여기서는 다른 앱 위에 표시 권한과
 * 화면 공유 허용을 받아 서비스를 띄우는 일, 그리고 언어·번역 엔진 설정을 다룹니다.
 */
class MainActivity : Activity() {
    private lateinit var resultView: TextView
    private lateinit var endpointView: EditText
    private lateinit var baiduAppIdView: EditText
    private lateinit var baiduKeyView: EditText
    private lateinit var aiProviderSpinner: Spinner
    private lateinit var aiEndpointView: EditText
    private lateinit var aiModelView: EditText
    private lateinit var aiKeyView: EditText
    private lateinit var partialView: CheckBox
    private lateinit var testView: TextView
    private lateinit var modelView: TextView
    private lateinit var sourceSpinner: Spinner
    private lateinit var targetSpinner: Spinner
    private lateinit var engineSpinner: Spinner
    private val handler = Handler(Looper.getMainLooper())

    // 자동 권한 흐름 단계: 0=시작 전, 1=다른 앱 위에 표시 화면으로 보냄,
    // 2=화면 공유를 이미 요청함(허용/거부 후 다시 자동으로 묻지 않음)
    private var permissionStage = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences(TranslationConfigStore.PREFS, MODE_PRIVATE)
        val config = TranslationConfigStore.load(prefs)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }
        content.addView(TextView(this).apply {
            text = "화면 글자 인식 + 자동 번역\n" +
                "화면을 캡처해 글자를 읽고 선택한 언어로 번역합니다. OCR은 기기 안에서 처리되고, " +
                "번역은 로컬(ML Kit) 우선, 모델이 없으면 Microsoft Edge 무료 번역(키·결제 없음, " +
                "중국에서도 동작) → MyMemory 순서로 동작합니다."
            textSize = 16f
        })

        content.addView(sectionLabel("화면 원문 언어 (OCR)"))
        sourceSpinner = buildSpinner(
            LanguageCatalog.sourceCodes,
            { LanguageCatalog.displayName(it) },
            LanguageCatalog.sourceCodes.indexOf(config.sourceLang)
        )
        content.addView(sourceSpinner)

        content.addView(sectionLabel("번역할 언어"))
        targetSpinner = buildSpinner(
            LanguageCatalog.targetCodes,
            { LanguageCatalog.displayName(it) },
            LanguageCatalog.targetCodes.indexOf(config.targetLang)
        )
        content.addView(targetSpinner)

        content.addView(sectionLabel("번역 엔진"))
        engineSpinner = buildSpinner(
            TranslationEngines.all,
            { TranslationEngines.displayName(it) },
            TranslationEngines.all.indexOf(config.engine)
        )
        content.addView(engineSpinner)

        content.addView(sectionLabel("사용자 번역 서버 주소 (비우면 기본 서버)"))
        endpointView = EditText(this).apply {
            hint = "https://... (MyMemory 형식 q, langpair)"
            setText(config.endpoint)
        }
        content.addView(endpointView)

        content.addView(sectionLabel("바이두 번역 APPID / 키 (바이두 엔진일 때)"))
        baiduAppIdView = EditText(this).apply {
            hint = "APPID"
            setText(config.baiduAppId)
        }
        content.addView(baiduAppIdView)
        baiduKeyView = EditText(this).apply {
            hint = "키(secretKey)"
            setText(config.baiduKey)
        }
        content.addView(baiduKeyView)

        content.addView(sectionLabel("AI 번역 (선택 · 무료 키만 넣으면 사용, 비우면 무료 엔진)"))
        aiProviderSpinner = buildSpinner(
            AiProviders.all,
            { AiTranslation.displayName(it) },
            AiProviders.all.indexOf(AiTranslation.normalizeProvider(config.aiProvider))
        )
        content.addView(aiProviderSpinner)
        aiEndpointView = EditText(this).apply {
            hint = "주소 (비우면 기본값: OpenAI 또는 Gemini)"
            setText(config.aiEndpoint)
        }
        content.addView(aiEndpointView)
        aiModelView = EditText(this).apply {
            hint = "모델 (비우면 기본값)"
            setText(config.aiModel)
        }
        content.addView(aiModelView)
        aiKeyView = EditText(this).apply {
            hint = "API 키 (없으면 여기서 무시하고 Edge 무료 번역 사용)"
            setText(config.aiKey)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        content.addView(aiKeyView)

        partialView = CheckBox(this).apply {
            text = "부분 화면만 (가운데 영역)"
            isChecked = prefs.getBoolean("partial", false)
        }
        content.addView(partialView)

        content.addView(Button(this).apply {
            text = "로컬(ML Kit) 번역 모델 받기"
            setOnClickListener { downloadLocalModels() }
        })
        modelView = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFF555555.toInt())
        }
        content.addView(modelView)

        content.addView(Button(this).apply {
            text = "번역 엔진 확인"
            setOnClickListener { checkEndpoint() }
        })
        testView = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFF555555.toInt())
        }
        content.addView(testView)

        content.addView(Button(this).apply {
            text = "플로팅 버튼 띄우기"
            setOnClickListener { requestCapture() }
        })
        resultView = TextView(this).apply {
            text = "버튼을 누르고 화면 공유를 허용한 뒤, 번역할 화면으로 이동하세요."
            textSize = 16f
            setTextIsSelectable(true)
        }
        content.addView(resultView)

        setContentView(ScrollView(this).apply { addView(content) })
        // 앱 실행 시 권한을 확인하고, 없으면 바로 권한 화면을 엽니다.
        handler.postDelayed({ checkPermissionsOnLaunch() }, 400)
    }

    private fun sectionLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(0xFF444444.toInt())
        setPadding(0, 18, 0, 4)
    }

    private fun <T> buildSpinner(items: List<T>, label: (T) -> String, selection: Int): Spinner =
        Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_item,
                items.map(label)
            ).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(selection.coerceIn(0, (items.size - 1).coerceAtLeast(0)))
        }

    private fun currentConfig(): TranslationConfig {
        val source = LanguageCatalog.sourceCodes.getOrElse(sourceSpinner.selectedItemPosition) {
            LanguageCatalog.AUTO
        }
        val target = LanguageCatalog.targetCodes.getOrElse(targetSpinner.selectedItemPosition) {
            LanguageCatalog.KO
        }
        val engine = TranslationEngines.all.getOrElse(engineSpinner.selectedItemPosition) {
            TranslationEngines.AUTO
        }
        return TranslationConfig(
            sourceLang = source,
            targetLang = target,
            engine = engine,
            endpoint = endpointView.text.toString().trim(),
            baiduAppId = baiduAppIdView.text.toString().trim(),
            baiduKey = baiduKeyView.text.toString().trim(),
            aiProvider = AiProviders.all.getOrElse(aiProviderSpinner.selectedItemPosition) {
                AiTranslation.PROVIDER_OPENAI
            },
            aiEndpoint = aiEndpointView.text.toString().trim(),
            aiModel = aiModelView.text.toString().trim(),
            aiKey = aiKeyView.text.toString().trim()
        )
    }

    private fun persistConfig(): TranslationConfig {
        val config = currentConfig()
        val prefs = getSharedPreferences(TranslationConfigStore.PREFS, MODE_PRIVATE)
        TranslationConfigStore.save(prefs, config)
        prefs.edit().putBoolean("partial", partialView.isChecked).apply()
        ProjectionHolder.config = config
        return config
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
        persistConfig()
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
        persistConfig()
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

    /** 현재 선택한 언어·엔진으로 짧은 문장을 번역해 동작을 확인합니다. */
    private fun checkEndpoint() {
        val config = persistConfig()
        testView.text = "확인 중... (${TranslationEngines.displayName(config.engine)})"
        Thread({
            val started = System.currentTimeMillis()
            val sample = LanguageCatalog.sampleText(config.sourceLang)
            val translated = TranslationClient.translate(sample, config)
            val elapsed = System.currentTimeMillis() - started
            handler.post {
                val name = TranslationEngines.displayName(config.engine)
                testView.text = if (translated == null) {
                    "번역 실패 · $name (${elapsed}ms). 설정을 확인해 주세요."
                } else {
                    val via = when (config.engine) {
                        TranslationEngines.AUTO -> " · 로컬 모델이 없으면 Edge 무료"
                        TranslationEngines.AI -> " · 키가 비면 Edge 무료"
                        else -> ""
                    }
                    "정상 · $name$via · $sample → $translated (${elapsed}ms)"
                }
            }
        }, "endpoint-check").start()
    }

    /** 현재 설정(원문 자동이면 중국어·한국어·일본어)에 필요한 로컬 모델을 내려받습니다. */
    private fun downloadLocalModels() {
        val config = persistConfig()
        val codes = LanguageCatalog.requiredDownloadLanguages(config.sourceLang, config.targetLang)
        if (codes.isEmpty()) {
            modelView.text = "받을 로컬 모델이 없습니다 (영어는 기본 포함)."
            return
        }
        modelView.text = "로컬 번역 모델 다운로드 중... (${codes.joinToString { LanguageCatalog.displayName(it) }})"
        Thread({
            val ok = MlKitLocalTranslator.downloadLanguages(codes, timeoutMs = 45_000L)
            handler.post {
                modelView.text = if (ok) {
                    "로컬 번역 모델 준비 완료 (${codes.joinToString { LanguageCatalog.displayName(it) }})"
                } else {
                    "로컬 번역 모델 다운로드 실패 · Google 접속(중국에서는 차단될 수 있음)을 확인하세요. 온라인 번역은 계속 사용할 수 있습니다."
                }
            }
        }, "mlkit-model-download-button").start()
    }
}
