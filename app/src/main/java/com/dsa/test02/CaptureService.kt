package com.dsa.test02

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.LinearGradient
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.TextWatcher
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 화면 캡처 · 인식 · 번역 · 오버레이를 담당하는 포그라운드 서비스.
 *
 * 화면 처리 원칙(참고: ciddwd/overlay-translator):
 * - 캡처 직전에 우리 오버레이(플로팅 버튼·결과 창·번역 상자)를 모두 숨기고
 *   [FrameCapturePolicy.DEFAULT_SETTLE_MS]만 기다린 뒤 프레임을 받습니다. 예전 450ms 고정 대기 대신
 *   "숨긴 뒤 새로 들어온 프레임"을 기다리므로 더 빠르고, 숨기기 전 프레임이
 *   OCR에 섞이지 않습니다.
 * - v1.25: 프레임 대기·재시도 순서는 [FrameCapturePolicy] 가 정합니다. 큐 비우기는
 *   가리기 **직전** 한 번뿐이고, 가린 뒤 정지 화면이라 프레임이 오지 않으면 강제
 *   리프레시로 한 장을 만들어 최대 3번까지 시도합니다(예전에는 들어온 한 장을 버리고
 *   "캡처에 실패했습니다."로 끝났습니다).
 * - v1.29: 번역 상자는 블록마다 그 블록 크기만 한 작은 창 하나로 띄웁니다.
 *   (v1.28까지의 전체 화면 창 + FLAG_NOT_TOUCHABLE 은 Android 12+ 에서 시스템이 창 alpha 를
 *   0.8로 깎아 원문이 비쳐 보였습니다.) 상자 밖 터치는 아래 앱으로 그대로 통과합니다.
 * - 화면을 돌리면 ImageReader를 새로 만들어 VirtualDisplay 표면을 갈아 끼웁니다.
 *   예전처럼 크기만 resize하면 프레임이 잘리거나 늘어납니다.
 * - 비트맵은 쓰고 나면 즉시 recycle합니다(전체 화면 한 장이 10MB 안팎).
 */
class CaptureService : Service() {
    private lateinit var windowManager: WindowManager
    private var floatButton: TranslateBubbleView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var menuView: View? = null
    private var regionView: RegionView? = null
    private var resultView: ScrollView? = null
    // v1.29: 번역 블록마다 작은 창 하나(전체 화면 창 + NOT_TOUCHABLE 은 시스템이 알파를 0.8로 깎음)
    private val blockWindows = ArrayList<BlockWindow>()
    // v1.41: 손가락을 누르고 있는 블록 창은 ACTION_UP 탭이 끝날 때까지 지우지 않고 잠시 보류합니다.
    private val pendingTapRemoval = ArrayList<BlockCardView>()
    private var blockOverlaySignature = 0L
    // v1.30: 접근성 서비스가 연결되고 '카드 복사'가 꺼져 있으면 전체 화면 한 창(TYPE_ACCESSIBILITY_OVERLAY)
    private var accessibilityOverlayView: BlockOverlayView? = null
    private var lastRenderMode: OverlayRenderMode? = null
    private val accessibilityStateListener: () -> Unit = {
        mainHandler.post { onAccessibilityStateChanged() }
    }
    private var statusView: View? = null

    /**
     * v1.25: 정지 화면에서 SurfaceFlinger 에 새 프레임을 한 장 만들게 하는 1×1 투명 창.
     * 붙였다 떼는 것만으로 합성이 한 번 일어납니다.
     */
    private var refreshView: View? = null

    // v1.26: 연속 요청 취소(늦게 온 결과가 새 화면을 덮지 않게), 타임아웃 감시
    private val gate = RequestGate()
    private val captureTimeoutRunnable = Runnable { onCaptureTimeout() }

    // v1.26: 카드 탭으로 복사(v1.29부터는 블록 창이 직접 받음, 기본 꺼짐)
    private var cardTapEnabled = true

    // v1.26: 최근 번역 기록 · 결과 창 원문/번역문 전환
    private val history = TranslationHistory()
    private var historyPanel: ScrollView? = null
    private var lastBlocks: List<TranslatedBlock> = emptyList()

    // v1.36: 단어장·메모, 외형 설정, 읽어주기(TTS), 버블 접기·도킹, 지정 영역
    private var memoBook = MemoBook()
    private var memoPanel: ScrollView? = null
    private var appearance = OverlayAppearance()
    private var speaker: TranslationSpeaker? = null
    @Volatile
    private var bubbleCollapsed = false
    private var bubbleEdge = BubbleDockPolicy.Edge.LEFT
    private var bubbleAnimator: ValueAnimator? = null
    @Volatile
    private var customRegion: RegionFraction? = null
    private var historySearchOpen = false
    private var historyQuery = ""

    // v1.26: 화면 회전·분할 화면 감지
    private var displayListener: DisplayManager.DisplayListener? = null
    private var lastGeometryWidth = 0
    private var lastGeometryHeight = 0

    // v1.24: 마지막 성공 번역 기억(방금 번역 다시 보기), 움직임 숨김 판단, 버블 제스처
    private val recall = TranslationRecall()
    private val motionTracker = MotionHideTracker()
    private val bubbleTaps = BubbleTapTracker()
    private val bubbleTapRunnable = Runnable {
        if (bubbleTaps.confirmSingleTap(SystemClock.uptimeMillis())) toggleMenu()
    }

    /** 사용자가 '번역 고정'을 켜 두면 화면이 움직여도 번역 상자를 숨기지 않습니다. */
    @Volatile
    private var pinned = false

    // Android 14+에서는 MediaProjection 하나로 VirtualDisplay를 한 번만 만들 수
    // 있어, 디스플레이와 리더를 서비스가 사는 동안 유지하고 재사용합니다.
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureWidth = 0
    private var captureHeight = 0
    private var captureDensity = 0

    private val mainHandler = Handler(Looper.getMainLooper())
    private val captureThread = HandlerThread("screen-capture").apply { start() }
    private val captureHandler = Handler(captureThread.looper)

    private var lastRegion: Rect? = null
    private var blockMode = false
    @Volatile
    private var capturing = false
    @Volatile
    private var exiting = false

    // v1.33: 진행 중인 프레임 대기를 취소할 수 있게 들고 있습니다(회전·타임아웃·종료 뒤
    // 늦게 끝난 대기가 새 요청의 ImageReader 리스너를 지우지 않게).
    private var activeFrameWaiter: FrameWaiter? = null

    // 원문 위치 번역 상자가 화면에 떠 있는 동안 화면 변화(스크롤·화면 전환)를 감지하기 위한 상태
    @Volatile
    private var blockAnchorGrid: LuminanceGrid? = null
    @Volatile
    private var motionVisible: BooleanArray? = null
    @Volatile
    private var motionWatchActive = false
    private val motionPollRunnable = object : Runnable {
        override fun run() {
            if (!motionWatchActive) return
            pollMotionFrame()
            if (motionWatchActive) captureHandler.postDelayed(this, MotionHidePolicy.POLL_MS)
        }
    }

    // ------------------------------------------------- v1.34 동영상 자동 번역
    /** 동영상 자동 번역 모드가 켜져 있는지. */
    @Volatile
    private var videoAuto = false

    /** 동영상 자동 모드에서 읽을 영역(전체 화면 / 하단 자막 42%). */
    @Volatile
    private var videoArea = VideoAutoPolicy.DEFAULT_AREA

    /** 프레임 대기 + OCR 이 진행 중이면 다음 주기의 캡처를 건너뜁니다. */
    @Volatile
    private var videoOcrBusy = false

    /** 늦게 도착한 이전 OCR 콜백이 새 회차를 덮거나 상태를 풀지 못하게 하는 세대 번호. */
    @Volatile
    private var videoOcrSeq = 0L

    /** 프레임을 얻기 위해 우리 오버레이를 잠깐 숨긴 상태인지. */
    @Volatile
    private var videoFrameHidden = false

    /** 동영상 모드 세션 번호(끄기·다시 켜기 사이에 늦게 온 콜백을 무효화). */
    @Volatile
    private var videoSession = 0L

    private var videoWaiter: FrameWaiter? = null
    private val videoTracker = VideoSubtitleTracker()

    /** v1.35: 동영상 OCR의 Sticky(직전 성공 인식기 우선) 상태. */
    private val videoSticky = StickyOcrPolicy()

    /** v1.35: 자막 영역 초경량 밝기 변화 감지 상태(안 바뀐 프레임은 비트맵·OCR 생략). */
    private val videoDelta = SubtitleChangeDetector()

    /**
     * v1.37: `Image.Plane[0]` 바이트 버퍼에서 직접 읽는 3×6 그리드 고속 변화 감지.
     * 비트맵을 만들기 전에 정지 화면(동영상 일시정지 등)을 걸러 비트맵 생성·OCR을 건너뜁니다.
     */
    private val videoFrameMotion = FrameMotionTracker()

    /** v1.34: 새 자막마다 세대를 올려 옛 자막의 늦은 번역 결과가 화면을 덮지 않게 합니다. */
    private val videoGate = RequestGate()

    @Volatile
    private var lastVideoBlocks: List<TranslatedBlock> = emptyList()

    /** 빈 OCR 직후에는 빠르게 다시 확인해 사라진 자막을 즉시 지웁니다. */
    @Volatile
    private var videoPendingEmptyCheck = false

    /** v1.43: 화면이 바뀌지 않은 연속 회차(동영상 절전 백오프 판단용). */
    @Volatile
    private var videoIdleRounds = 0

    /**
     * v1.40: 우리 오버레이 창들을 화면 캡처에서 제외(SKIP_SCREENSHOT)할 수 있는지 확인한 결과.
     * null = 아직 탐침 전, true = 캡처 제외가 실제로 동작(숨기지 않고 캡처), false = 숨김 폴백.
     */
    @Volatile
    private var videoExclusionAvailable: Boolean? = null

    /** v1.40: 캡처 제외 확인용 탐침 창(확인 끝나면 바로 뗍니다). */
    private var exclusionProbeView: View? = null

    /** v1.40: 탐침이 진행 중인지(중복 시작 방지). */
    @Volatile
    private var exclusionProbeBusy = false

    private val videoTickRunnable = object : Runnable {
        override fun run() {
            if (!videoAuto) return
            videoTick()
            if (videoAuto) {
                val baseDelay = CaptureExclusionPolicy.tickDelayMs(
                    excludedMode = videoExclusionAvailable == true,
                    blocksVisible = lastVideoBlocks.isNotEmpty(),
                    pendingEmptyCheck = videoPendingEmptyCheck
                )
                // v1.43: 정지 화면이 오래 이어지면 확인 주기를 늦춰 배터리를 아낍니다(변화가 오면 즉시 원래 주기).
                val delay = VideoIdleBackoffPolicy.delayFor(
                    baseDelay,
                    videoIdleRounds,
                    pendingEmptyCheck = videoPendingEmptyCheck
                )
                mainHandler.postDelayed(this, delay)
            }
        }
    }

    /** OCR 콜백이 끝내 오지 않을 때 동영상 주기가 '번역 중'으로 굳지 않게 푸는 감시. */
    private val videoOcrTimeoutRunnable = Runnable { videoOcrSeq++; videoOcrBusy = false }

    // 같은 화면을 다시 번역할 때 OCR·번역을 건너뛰기 위한 지문/결과 캐시
    // v1.33: 캡처 스레드와 메인 스레드가 함께 읽고 써서 가시성을 보장합니다.
    @Volatile
    private var lastFingerprint = 0L
    @Volatile
    private var hasFingerprint = false
    @Volatile
    private var cachedRegion: Rect? = null
    @Volatile
    private var cachedBlockMode = false
    @Volatile
    private var cachedBlocks: List<TranslatedBlock>? = null
    @Volatile
    private var cachedText: String? = null
    // v1.33: pendingBlockRender/blockRenderQueued 는 메인 스레드에서만 만집니다(scheduleBlocks 가 메인에서 실행).
    private var pendingBlockRender: List<TranslatedBlock>? = null
    private var blockRenderQueued = false
    // v1.33: 최근 번역 기록 패널의 필터(전체 / 원문 위치 / 전체 화면)
    private var historyFilter = TranslationHistory.Filter.ALL
    /** v1.32: debounce 중인 블록 렌더 콜백. 새 캡처가 시작되면 반드시 취소합니다. */
    private val blockRenderRunnable = Runnable {
        blockRenderQueued = false
        val latest = pendingBlockRender
        pendingBlockRender = null
        if (latest != null) showBlocks(latest)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // v1.26: 지난 실행에서 쌓인 번역 캐시를 되살립니다(같은 문장은 바로 표시).
        TranslationClient.restoreCache(
            getSharedPreferences(TranslationConfigStore.PREFS, MODE_PRIVATE)
                .getString(KEY_CACHE, null)
        )
        // v1.36: 단어장·지정 영역·외형 설정 복원
        val prefs = getSharedPreferences(TranslationConfigStore.PREFS, MODE_PRIVATE)
        memoBook = MemoBook.decode(prefs.getString(KEY_MEMO_BOOK, null))
        customRegion = AutoRegionPolicy.parse(prefs.getString(AutoRegionPolicy.KEY_CUSTOM_REGION, null))
        appearance = AppearanceStore.load(prefs)
        // v1.37: 기기 안 용어집과 일본어 OCR 후처리 옵션을 읽어 둡니다.
        GlossaryStore.sync(prefs)
        Translator.ocrOptions = OcrSetting.loadOptions(prefs)
        // v1.30: 접근성 서비스가 켜지고/꺼질 때 번역 상자를 그 모드에 맞게 다시 그립니다.
        TranslationAccessibilityService.setStateListener(accessibilityStateListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            exitService()
            return START_NOT_STICKY
        }
        exiting = false
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                AppBrand.NOTIFICATION_CHANNEL,
                NotificationManager.IMPORTANCE_LOW
            )
        )
        val stopIntent = Intent(this, CaptureService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
            "종료",
            stopPending
        ).build()
        val notification = Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle(AppBrand.NOTIFICATION_TITLE)
            .setContentText(AppBrand.NOTIFICATION_TEXT)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setColor(FloatingUiSpec.COL_INDIGO)
            .addAction(stopAction)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, notification)
        }
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        cardTapEnabled = getSharedPreferences(TranslationConfigStore.PREFS, MODE_PRIVATE)
            .getBoolean(KEY_CARD_TAP, DEFAULT_CARD_TAP)
        registerDisplayListener()
        val geometry = physicalDisplaySize()
        lastGeometryWidth = geometry.x
        lastGeometryHeight = geometry.y

        // startForeground를 마친 뒤에야 화면 공유 객체를 만듭니다(Android 14+ 순서 규칙).
        // 새 토큰이 있으면 새 세션을 만들고, 없으면(설정 갱신·서비스 재호출) 살아 있는 세션을 그대로 씁니다.
        val resultCode = intent?.getIntExtra("resultCode", 0) ?: 0
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra("resultData", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("resultData")
        }
        val hasNewToken = resultCode != 0 && resultData != null
        var sessionCreated = false
        if (hasNewToken) {
            val previous = ProjectionHolder.projection
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                as MediaProjectionManager
            val created = runCatching {
                projectionManager.getMediaProjection(resultCode, resultData!!)
            }.getOrNull()
            if (created != null) {
                sessionCreated = true
                releaseDisplay()
                ProjectionHolder.projection = created
                runCatching {
                    created.registerCallback(object : MediaProjection.Callback() {
                        override fun onStop() {
                            onProjectionStopped(created)
                        }
                    }, mainHandler)
                }
                // 이전 세션 정리는 새 세션을 붙인 뒤에 합니다. 이전 콜백은 identity 검사로 무시됩니다.
                if (previous != null && previous !== created) {
                    runCatching { previous.stop() }
                }
                // v1.33: 새 화면 공유 세션이 시작되면 이전 세션의 진행 중 요청·상자를 정리합니다.
                gate.cancel()
                capturing = false
                mainHandler.removeCallbacks(captureTimeoutRunnable)
                cancelActiveFrameWaiter()
                clearBlocks()
                resetCaptureCache()
            }
        }

        if (!CaptureSessionPolicy.canKeepService(ProjectionHolder.projection != null, sessionCreated)) {
            // 화면 공유 토큰 없이(시스템 재시작 등) 깨어난 서비스는 캡처할 수 없으므로 정리합니다.
            isRunning = false
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
            return START_NOT_STICKY
        }

        ProjectionHolder.config = TranslationConfigStore.load(
            getSharedPreferences(TranslationConfigStore.PREFS, MODE_PRIVATE)
        )
        // v1.37: 설정 화면에서 바꾼 용어집·OCR 후처리 옵션을 바로 반영합니다(ACTION_REFRESH 포함).
        val refreshPrefs = getSharedPreferences(TranslationConfigStore.PREFS, MODE_PRIVATE)
        GlossaryStore.sync(refreshPrefs)
        Translator.ocrOptions = OcrSetting.loadOptions(refreshPrefs)
        if (intent?.action == ACTION_REFRESH && !videoFrameHidden) {
            floatButton?.visibility = View.VISIBLE
        }
        if (floatButton == null) showFloatButton()
        updateBubbleState()
        Translator.preload()
        isRunning = true
        // v1.34: 설정 화면·플로팅 메뉴의 동영상 자동 번역 스위치를 지금 상태에 맞춥니다.
        syncVideoFromPrefs()
        // v1.36: 설정 화면에서 바꾼 외형(테마·불투명도·글자·원문 함께)을 바로 반영합니다.
        appearance = AppearanceStore.load(videoPrefs())
        if (intent?.action == ACTION_REFRESH && lastBlocks.isNotEmpty() && !capturing && !videoFrameHidden) {
            showBlocks(lastBlocks)
        }
        return START_NOT_STICKY
    }

    // ------------------------------------------------- v1.34 동영상 자동 번역

    private fun videoPrefs() = getSharedPreferences(TranslationConfigStore.PREFS, MODE_PRIVATE)

    private fun saveVideoPref(enabled: Boolean) {
        videoPrefs().edit().putBoolean(VideoModeSetting.KEY_VIDEO_AUTO, enabled).apply()
    }

    private fun loadVideoArea(): String = VideoAutoPolicy.normalizeArea(
        videoPrefs().getString(VideoModeSetting.KEY_VIDEO_AREA_V135, VideoAutoPolicy.DEFAULT_AREA)
    )

    /** v1.36: 저장해 둔 커스텀 드래그 영역(정규화 비율). 없으면 null. */
    private fun loadCustomRegion(): RegionFraction? = AutoRegionPolicy.parse(
        videoPrefs().getString(AutoRegionPolicy.KEY_CUSTOM_REGION, null)
    )

    /** 설정 화면에서 바꾼 동영상 모드·영역 설정을 서비스에 반영합니다. */
    private fun syncVideoFromPrefs() {
        val prefs = videoPrefs()
        val wanted = prefs.getBoolean(VideoModeSetting.KEY_VIDEO_AUTO, false)
        val wantedArea = VideoAutoPolicy.normalizeArea(
            prefs.getString(VideoModeSetting.KEY_VIDEO_AREA_V135, VideoAutoPolicy.DEFAULT_AREA)
        )
        val wantedRegion = AutoRegionPolicy.parse(prefs.getString(AutoRegionPolicy.KEY_CUSTOM_REGION, null))
        if (wantedArea != videoArea || wantedRegion != customRegion) {
            // v1.35: 설정 화면에서 읽을 영역을 바꾸면 비교 기준과 Sticky 상태를 새로 시작합니다.
            videoArea = wantedArea
            customRegion = wantedRegion
            videoDelta.reset()
            videoSticky.reset()
            videoFrameMotion.reset()
        }
        if (wanted && ProjectionHolder.projection != null) {
            if (!videoAuto) startVideoMode(announce = false)
        } else if (!wanted && videoAuto) {
            stopVideoMode(announce = false)
        }
    }

    private fun startVideoMode(announce: Boolean = true) {
        if (videoAuto) return
        if (ProjectionHolder.projection == null) {
            requestProjectionFromUser()
            return
        }
        videoAuto = true
        videoSession++
        val loadedArea = loadVideoArea()
        val loadedRegion = loadCustomRegion()
        customRegion = loadedRegion
        videoArea = if (loadedArea == VideoAutoPolicy.AREA_CUSTOM && loadedRegion == null) {
            // 저장된 지정 영역이 없으면 하단 자막으로 안전하게 시작합니다.
            VideoAutoPolicy.AREA_SUBTITLE
        } else {
            loadedArea
        }
        videoOcrBusy = false
        videoFrameHidden = false
        videoTracker.reset()
        videoSticky.reset()
        videoDelta.reset()
        videoFrameMotion.reset()
        videoIdleRounds = 0
        videoGate.cancel()
        lastVideoBlocks = emptyList()
        saveVideoPref(true)
        // 동영상 재생 중에는 화면이 매번 바뀌므로 기존 움직임 숨김 감시는 끕니다.
        // 이전 수동 번역 상자가 남아 있으면 지우고 동영상 번역으로 새로 시작합니다.
        stopMotionWatch()
        clearBlocks()
        mainHandler.removeCallbacks(videoOcrTimeoutRunnable)
        hideHistoryPanel()
        hideMemoPanel()
        if (announce) {
            val message = if (videoArea == VideoAutoPolicy.AREA_CUSTOM) {
                AutoRegionPolicy.startMessage(customRegion)
            } else {
                VideoModeSetting.startMessage(videoArea)
            }
            showStatus(message, autoHideMs = 2_200)
        }
        updateBubbleState()
        mainHandler.removeCallbacks(videoTickRunnable)
        mainHandler.postDelayed(
            videoTickRunnable,
            if (announce) VideoAutoPolicy.START_DELAY_MS else 150L
        )
    }

    private fun stopVideoMode(announce: Boolean) {
        mainHandler.removeCallbacks(videoTickRunnable)
        if (!videoAuto) return
        videoAuto = false
        videoSession++
        videoOcrSeq++
        videoGate.cancel()
        mainHandler.removeCallbacks(videoOcrTimeoutRunnable)
        cancelVideoWaiter()
        cancelExclusionProbe()
        videoTracker.reset()
        videoSticky.reset()
        videoDelta.reset()
        videoFrameMotion.reset()
        videoIdleRounds = 0
        lastVideoBlocks = emptyList()
        // 끄면 번역 상자·상태를 즉시 정리합니다.
        clearBlocks()
        hideStatus()
        saveVideoPref(false)
        if (announce) {
            val message = if (videoArea == VideoAutoPolicy.AREA_CUSTOM) {
                AutoRegionPolicy.STOP_MESSAGE
            } else {
                VideoModeSetting.STOP_MESSAGE
            }
            showStatus(message, autoHideMs = 1_600)
        }
        updateBubbleState()
    }

    /** 진행 중인 동영상 프레임 대기를 조용히 취소하고 오버레이를 되돌립니다. */
    private fun cancelVideoWaiter() {
        val waiter = videoWaiter
        videoWaiter = null
        waiter?.cancel()
        videoOcrBusy = false
        if (videoFrameHidden) {
            videoFrameHidden = false
            restoreVideoOverlays()
        }
    }

    /** 일반 번역 요청이 들어오면 진행 중인 동영상 캡처 주기를 비켜 줍니다. */
    private fun interruptVideoCycle() {
        if (!videoAuto) return
        videoGate.cancel()
        videoSession++
        videoOcrSeq++
        cancelVideoWaiter()
        cancelExclusionProbe()
        videoOcrBusy = false
        // 수동 캡처 뒤 돌아오면 첫 프레임은 화면 비교 없이 바로 OCR합니다.
        videoDelta.reset()
        videoFrameMotion.reset()
    }

    /** 한 주기: 오버레이를 잠깐 숨기고 프레임 한 장을 기다립니다(프레임은 16~50ms 안에 옵니다). */
    private fun videoTick() {
        if (!videoAuto || exiting) return
        if (ProjectionHolder.projection == null) {
            stopVideoMode(announce = false)
            return
        }
        if (capturing || videoOcrBusy) return
        // 설정 화면(우리 앱)이 앞에 있으면 자기 화면은 번역하지 않습니다.
        if (MainActivity.isVisible) return
        // 사용자가 메뉴·기록·결과 창을 보고 있으면 방해하지 않습니다.
        if (menuView != null || historyPanel != null || memoPanel != null || regionView != null || resultView != null) return
        if (videoWaiter != null) return
        videoOcrBusy = true
        val session = videoSession
        val loadedArea = loadVideoArea()
        val loadedRegion = loadCustomRegion()
        // v1.35: 읽을 영역이 바뀌면(자막 영역 ↔ 전체 화면) 비교 기준과 Sticky 상태를 새로 시작합니다.
        // v1.36: 지정 영역(custom)은 드래그한 영역이 바뀌면 새로 시작합니다.
        if (loadedArea != videoArea || loadedRegion != customRegion) {
            videoArea = loadedArea
            customRegion = loadedRegion
            videoDelta.reset()
            videoSticky.reset()
            videoFrameMotion.reset()
        }
        // v1.40: 첫 회차에는 우리 창이 캡처에서 빠지는지 탐침 창으로 한 번 확인합니다.
        val exclusion = videoExclusionAvailable
        if (exclusion == null) {
            startExclusionProbe(session)
            return
        }
        // v1.40: 캡처 제외가 동작하면 오버레이를 한 번도 숨기지 않고 최신 프레임을 그대로 꺼냅니다(깜박임 0).
        if (exclusion) {
            videoTickExcluded(session)
            return
        }
        // 가리기 전에 큐의 옛 프레임을 먼저 비워, 숨김 대기(HIDE_SETTLE_MS) 중 도착한
        // 깨끗한 프레임을 버리지 않고 바로 꺼내 깜빡임 시간을 대폭 줄입니다.
        captureHandler.post {
            if (!videoAuto || exiting || session != videoSession) {
                videoOcrBusy = false
                return@post
            }
            drainReader()
            mainHandler.post {
                if (!videoAuto || exiting || session != videoSession) {
                    videoOcrBusy = false
                    return@post
                }
                hideOverlaysForVideoFrame(videoArea)
                val hiddenAtNanos = System.nanoTime()
                mainHandler.postDelayed({
                    if (!videoAuto || exiting || session != videoSession) {
                        videoOcrBusy = false
                        restoreVideoOverlays()
                        return@postDelayed
                    }
                    val hadReader = imageReader != null
                    val reader = ensureDisplay()
                    if (reader == null) {
                        videoOcrBusy = false
                        restoreVideoOverlays()
                        return@postDelayed
                    }
                    val waiter = FrameWaiter(
                        reader,
                        freshReader = !hadReader,
                        hiddenAtNanos = hiddenAtNanos,
                        policy = VideoAutoPolicy.framePolicy(),
                        drainBeforeWait = false
                    ) { image ->
                        videoWaiter = null
                        handleVideoFrame(image, session, videoArea)
                    }
                    videoWaiter = waiter
                    waiter.start()
                }, VideoAutoPolicy.HIDE_SETTLE_MS)
            }
        }
    }

    /**
     * v1.40: 오버레이를 숨기지 않고(캡처 제외 상태) 최신 프레임을 바로 꺼내 처리하는 주기.
     *
     * 가린 프레임을 기다리거나 상자를 되돌릴 필요가 없어 번역 상자가 깜박이지 않습니다.
     * 프레임이 새로 없으면(일시정지·정지 화면) 화면이 그대로라는 뜻이므로 이번 주기만 건너뜁니다.
     */
    private fun videoTickExcluded(session: Long) {
        mainHandler.post {
            if (!videoAuto || exiting || session != videoSession) {
                videoOcrBusy = false
                return@post
            }
            val reader = ensureDisplay()
            if (reader == null) {
                videoOcrBusy = false
                return@post
            }
            captureHandler.post {
                if (!videoAuto || exiting || session != videoSession) {
                    videoOcrBusy = false
                    return@post
                }
                grabExcludedFrame(reader, session, VideoAutoPolicy.EXCLUDE_MAX_RETRIES)
            }
        }
    }

    /** v1.40: 캡처 제외 모드에서 최신 프레임 한 장을 꺼냅니다(숨김·대기 없음). */
    private fun grabExcludedFrame(reader: ImageReader, session: Long, retriesLeft: Int) {
        val image = runCatching { reader.acquireLatestImage() }.getOrNull()
        val mismatch = image != null && captureWidth > 0 && captureHeight > 0 &&
            FrameSizePolicy.mismatch(image.width, image.height, captureWidth, captureHeight)
        when (CaptureExclusionPolicy.grabAction(image != null, mismatch, retriesLeft)) {
            CaptureExclusionPolicy.GrabAction.SKIP -> {
                // 큐가 비었음 = 직전에 꺼낸 뒤로 화면이 그대로. 오버레이는 그대로 두고 다음 주기에 다시 봅니다.
                videoIdleRounds++
                releaseScreenRefresh()
                videoOcrBusy = false
            }
            CaptureExclusionPolicy.GrabAction.RETRY_LATER -> {
                // 회전 직후 화면 크기와 다른 옛 프레임 → 버리고 강제 리프레시 뒤 다시 꺼냅니다.
                runCatching { image?.close() }
                requestScreenRefresh()
                captureHandler.postDelayed({
                    if (!videoAuto || exiting || session != videoSession) {
                        videoOcrBusy = false
                        return@postDelayed
                    }
                    grabExcludedFrame(reader, session, retriesLeft - 1)
                }, VideoAutoPolicy.EXCLUDE_RETRY_MS)
            }
            CaptureExclusionPolicy.GrabAction.USE -> {
                releaseScreenRefresh()
                handleVideoFrame(image, session, videoArea, overlaysHidden = false)
            }
        }
    }

    /**
     * v1.40: 우리 오버레이 창이 정말 화면 캡처에서 빠지는지 실제 프레임으로 확인합니다.
     *
     * 왼쪽 절반 자홍·오른쪽 절반 청록인 작은 탐침 창을 잠깐 띄워 [CaptureExclusion] 으로 캡처 제외를 걸고,
     * 잠시 뒤 강제 리프레시로 얻은 새 프레임에서 두 색이 모두 사라졌으면 제외가 동작하는 것으로 봅니다.
     * 두 색이 그대로 찍히거나(제외 미지원 기기) 판정할 수 없으면 기존 “잠깐 숨기기” 방식으로 폴백합니다.
     */
    private fun startExclusionProbe(session: Long) {
        if (exclusionProbeBusy) {
            videoOcrBusy = false
            return
        }
        exclusionProbeBusy = true
        val screen = physicalDisplaySize()
        val size = VideoAutoPolicy.EXCLUDE_PROBE_SIZE_PX
        val probe = ExclusionProbeView(this)
        // 주의: FLAG_NOT_TOUCHABLE 을 붙이면 Android 12+ DisplayPolicy 가 창 alpha 를 0.8로 깎아
        // 탐침 색이 배경과 섞입니다(블록 창과 같은 이유). FLAG_NOT_TOUCH_MODAL 로 두어 alpha 1.0 을 유지합니다.
        val params = overlayParams(
            size * 2,
            size,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screen.x - size * 2 - dpInt(10f)).coerceAtLeast(0)
            y = (screen.y / 2).coerceIn(0, (screen.y - size).coerceAtLeast(0))
            alpha = 1.0f
        }
        val added = runCatching { windowManager.addView(probe, params) }.isSuccess
        if (!added) {
            finishExclusionProbe(false, session)
            return
        }
        exclusionProbeView = probe
        CaptureExclusion.applyWhenReady(probe)
        mainHandler.postDelayed({
            if (exclusionProbeView !== probe) return@postDelayed
            if (!videoAuto || exiting || session != videoSession) {
                cancelExclusionProbe(probe)
                videoOcrBusy = false
                return@postDelayed
            }
            // 창의 실제 화면 좌표(인셋만큼 밀릴 수 있음)를 읽어 그 자리에서 탐침 색을 확인합니다.
            val loc = IntArray(2)
            probe.getLocationOnScreen(loc)
            if (!probe.isAttachedToWindow || loc[0] < 0 || loc[1] < 0 ||
                loc[0] + size * 2 > screen.x || loc[1] + size > screen.y
            ) {
                // 탐침 창이 화면 밖이거나 붙지 않았으면 픽셀 확인을 믿을 수 없어 폴백합니다.
                finishExclusionProbe(false, session)
                return@postDelayed
            }
            val probeLeft = loc[0]
            val probeTop = loc[1]
            val reader = ensureDisplay()
            if (reader == null) {
                finishExclusionProbe(false, session)
                return@postDelayed
            }
            captureHandler.post {
                if (exclusionProbeView !== probe) {
                    videoOcrBusy = false
                    return@post
                }
                if (!videoAuto || exiting || session != videoSession) {
                    mainHandler.post { cancelExclusionProbe(probe) }
                    videoOcrBusy = false
                    return@post
                }
                // apply 전에 만들어진 프레임(탐침이 찍힌 것)을 버리고 새 프레임을 받습니다.
                drainReader()
                mainHandler.post { requestScreenRefresh() }
                captureHandler.postDelayed({
                    pollExclusionProbe(
                        probe, reader, session, probeLeft, probeTop, size, VideoAutoPolicy.EXCLUDE_PROBE_POLLS
                    )
                }, VideoAutoPolicy.EXCLUDE_PROBE_POLL_MS)
            }
        }, VideoAutoPolicy.EXCLUDE_PROBE_START_MS)
    }

    /** v1.40: 탐침 프레임을 폴링해서 두 색이 사라졌는지 판정합니다. */
    private fun pollExclusionProbe(
        probe: View,
        reader: ImageReader,
        session: Long,
        left: Int,
        top: Int,
        size: Int,
        attemptsLeft: Int
    ) {
        if (exclusionProbeView !== probe) {
            videoOcrBusy = false
            return
        }
        if (!videoAuto || exiting || session != videoSession) {
            mainHandler.post { cancelExclusionProbe(probe) }
            videoOcrBusy = false
            return
        }
        val image = runCatching { reader.acquireLatestImage() }.getOrNull()
        if (image == null) {
            if (attemptsLeft <= 0) {
                finishExclusionProbe(false, session)
                return
            }
            captureHandler.postDelayed({
                pollExclusionProbe(probe, reader, session, left, top, size, attemptsLeft - 1)
            }, VideoAutoPolicy.EXCLUDE_PROBE_POLL_MS)
            return
        }
        val verdict = runCatching { readExclusionProbeVerdict(image, left, top, size) }
            .getOrDefault(CaptureExclusionPolicy.ProbeVerdict.UNKNOWN)
        runCatching { image.close() }
        finishExclusionProbe(verdict == CaptureExclusionPolicy.ProbeVerdict.EXCLUDED, session)
    }

    /** v1.40: 프레임 버퍼에서 탐침 창 자리의 두 색(자홍·청록) 표본을 읽어 판정합니다. */
    private fun readExclusionProbeVerdict(image: Image, left: Int, top: Int, size: Int): CaptureExclusionPolicy.ProbeVerdict {
        val plane = image.planes.firstOrNull() ?: return CaptureExclusionPolicy.ProbeVerdict.UNKNOWN
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val frameW = image.width
        val frameH = image.height
        if (frameW <= 0 || frameH <= 0 || rowStride <= 0 || pixelStride < 3) {
            return CaptureExclusionPolicy.ProbeVerdict.UNKNOWN
        }
        val baseW = if (captureWidth > 0) captureWidth else frameW
        val baseH = if (captureHeight > 0) captureHeight else frameH
        val limit = buffer.limit()
        var hitsA = 0
        var hitsB = 0
        var totalA = 0
        var totalB = 0
        for (sample in CaptureExclusionPolicy.probeSamples(left, top, size, size)) {
            val x = ((left + sample.x).toLong() * frameW / baseW).toInt()
            val y = ((top + sample.y).toLong() * frameH / baseH).toInt()
            if (x !in 0 until frameW || y !in 0 until frameH) continue
            val index = y.toLong() * rowStride + x.toLong() * pixelStride
            if (index < 0 || index + 2 >= limit) continue
            val i = index.toInt()
            val r = buffer.get(i).toInt() and 0xFF
            val g = buffer.get(i + 1).toInt() and 0xFF
            val b = buffer.get(i + 2).toInt() and 0xFF
            val target = if (sample.colorA) {
                CaptureExclusionPolicy.PROBE_COLOR_A
            } else {
                CaptureExclusionPolicy.PROBE_COLOR_B
            }
            val hit = CaptureExclusionPolicy.isNearColor(r, g, b, target)
            if (sample.colorA) {
                totalA++
                if (hit) hitsA++
            } else {
                totalB++
                if (hit) hitsB++
            }
        }
        return CaptureExclusionPolicy.probeVerdict(hitsA, hitsB, min(totalA, totalB))
    }

    /** v1.40: 탐침 판정을 저장하고 탐침 창을 뗍니다(어느 스레드에서 불러도 됩니다). */
    private fun finishExclusionProbe(excluded: Boolean, session: Long) {
        // 다음 주기가 곧바로 다시 탐침을 시작하지 않도록 결과를 먼저 확정합니다.
        videoExclusionAvailable = excluded
        exclusionProbeBusy = false
        videoOcrBusy = false
        mainHandler.post {
            releaseExclusionProbeView()
            releaseScreenRefresh()
            if (!videoAuto || exiting || session != videoSession) return@post
            // 다음 동영상 주기를 바로 시작합니다.
            mainHandler.removeCallbacks(videoTickRunnable)
            mainHandler.postDelayed(videoTickRunnable, VideoAutoPolicy.EXCLUDE_PROBE_NEXT_MS)
        }
    }

    /**
     * v1.40: 진행 중이던 탐침을 취소하고 탐침 창을 뗍니다(동영상 모드 끄기·수동 캡처 시작 때).
     * [expected] 를 주면 그 탐침이 아직 현재 탐침일 때만 취소합니다(늦게 깨어난 옛 탐침의 콜백이
     * 새 탐침을 지우지 않게).
     */
    private fun cancelExclusionProbe(expected: View? = null) {
        if (expected != null && exclusionProbeView !== expected) return
        exclusionProbeBusy = false
        releaseExclusionProbeView()
        releaseScreenRefresh()
    }

    private fun releaseExclusionProbeView() {
        val probe = exclusionProbeView ?: return
        exclusionProbeView = null
        removeOverlayImmediate(probe)
    }

    /**
     * 프레임을 읽기 직전 우리 오버레이(버블·번역 상자·상태 필·메뉴)를 잠깐 뗍니다.
     * 마지막 번역([lastVideoBlocks])은 메모리에 그대로 두어 프레임을 얻자마자 되돌립니다.
     *
     * v1.35: 번역 상자 창을 매 주기 지우고 다시 만들지 않고 `View.INVISIBLE` 로만 잠깐 가립니다
     * (창 생성·제거 비용과 깜빡임 시간을 줄입니다).
     */
    private fun hideOverlaysForVideoFrame(areaMode: String = videoArea) {
        videoFrameHidden = true
        // 버블이 캡처 영역(하단 자막/지정 영역) 밖에 있으면 숨기지 않아 깜빡임을 줄입니다.
        if (shouldHideBubbleForVideo(areaMode)) {
            floatButton?.visibility = View.INVISIBLE
        }
        setBlockOverlaysVisible(false)
        removeMenu()
        removeHistoryPanelView()
        hideMemoPanel()
        removeOverlayImmediate(resultView)
        resultView = null
        releaseScreenRefresh()
    }

    private fun shouldHideBubbleForVideo(areaMode: String): Boolean {
        val btn = floatButton ?: return false
        val params = bubbleParams ?: return true
        val screen = physicalDisplaySize()
        val crop = AutoRegionPolicy.cropRect(areaMode, screen.x, screen.y, customRegion) ?: return true
        val bw = if (btn.width > 0) btn.width else dpInt(60f)
        val bh = if (btn.height > 0) btn.height else dpInt(60f)
        val bLeft = params.x
        val bTop = params.y
        return bLeft < crop.right && bLeft + bw > crop.left && bTop < crop.bottom && bTop + bh > crop.top
    }

    /**
     * v1.35: 떠 있는 번역 상자 창들(블록별 창 또는 접근성 전체 화면 창)을 창을 떼지 않고
     * 그리기만 멈춥니다(INVISIBLE). 다음 프레임 합성에서 화면에 그려지지 않습니다.
     */
    private fun setBlockOverlaysVisible(visible: Boolean) {
        val target = if (visible) View.VISIBLE else View.INVISIBLE
        for (window in blockWindows) {
            runCatching { window.view.visibility = target }
        }
        runCatching { accessibilityOverlayView?.visibility = target }
    }

    private fun restoreVideoOverlays() {
        if (exiting || !::windowManager.isInitialized) return
        val render = {
            videoFrameHidden = false
            floatButton?.visibility = View.VISIBLE
            val blocks = lastVideoBlocks
            // v1.35: 프레임을 기다리는 사이 새 번역이 도착했는데 숨김 때문에 못 그렸거나,
            // 아직 상자 창이 없으면 지금 그립니다. 그 밖에는 창을 떼지 않고 보이기만 되돌립니다.
            if (videoAuto && blocks.isNotEmpty() &&
                (lastBlocks !== blocks || (blockWindows.isEmpty() && accessibilityOverlayView == null))
            ) {
                showBlocks(blocks)
            }
            setBlockOverlaysVisible(true)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) render() else mainHandler.post { render() }
    }

    /**
     * v1.35: 프레임 한 장을 얻은 직후(캡처 스레드).
     *
     * 1. 오버레이를 되돌리고
     * 2. 자막 영역에서 픽셀 표본만 드물게 읽어(초경량) 밝기 셀을 만든 뒤 직전 OCR 프레임과 비교합니다.
     *    안 바뀌었으면 비트맵 생성·OCR을 통째로 건너뜁니다.
     * 3. 바뀌었을 때만 자막 영역 높이만큼 비트맵을 만들고(전체 화면 복사 안 함) Sticky OCR → 번역으로 갑니다.
     */
    private fun handleVideoFrame(image: Image?, session: Long, area: String, overlaysHidden: Boolean = true) {
        if (image == null) {
            // 프레임 획득 실패 시 다음 회차에 큐를 비우고 빠른 주기(INTERVAL_MS)로 재시도합니다.
            videoPendingEmptyCheck = true
            drainReader()
            videoOcrBusy = false
            if (overlaysHidden) restoreVideoOverlays()
            return
        }
        val frameWidth = image.width
        val frameHeight = image.height
        val cropMode = VideoAutoPolicy.normalizeArea(area)
        // v1.36: 지정 영역(custom)이면 드래그해 저장한 네모만큼 자릅니다.
        val cropRegion = if (cropMode == VideoAutoPolicy.AREA_CUSTOM) loadCustomRegion() else null
        val cropFrame = AutoRegionPolicy.cropRect(cropMode, frameWidth, frameHeight, cropRegion)
        val topFrame = cropFrame?.top?.coerceIn(0, (frameHeight - 1).coerceAtLeast(0)) ?: 0
        val leftFrame = cropFrame?.left?.coerceIn(0, (frameWidth - 1).coerceAtLeast(0)) ?: 0
        val regionWidth = (cropFrame?.width ?: frameWidth)
            .coerceIn(1, (frameWidth - leftFrame).coerceAtLeast(1))
        val regionHeight = (cropFrame?.height ?: (frameHeight - topFrame))
            .coerceIn(1, (frameHeight - topFrame).coerceAtLeast(1))
        val customCrop = cropMode == VideoAutoPolicy.AREA_CUSTOM && cropFrame != null

        // v1.37: 비트맵을 만들기 전에 Image.Plane[0] 바이트 버퍼에서 3×6 그리드 평균 밝기를
        // 직접 읽어 직전 OCR 프레임과 비교합니다. 정지 화면(동영상 일시정지 등)이면 여기서
        // 비트맵 생성·OCR을 통째로 건너뜁니다. 수동 번역 버튼은 이 경로를 쓰지 않고 항상 실행됩니다.
        val motionSignature = runCatching {
            frameMotionSignature(image, topFrame, regionHeight, leftFrame, regionWidth)
        }.getOrNull()
        val motion = videoFrameMotion.evaluate(motionSignature, regionWidth, regionHeight)
        if (!FrameMotionTracker.needsOcr(motion)) {
            runCatching { image.close() }
            if (overlaysHidden) mainHandler.post { restoreVideoOverlays() }
            videoIdleRounds++
            videoOcrBusy = false
            return
        }

        // 1) 초경량 변화 감지: 자막 영역 표본 → 32×12 셀 평균 밝기.
        val cells = runCatching {
            val samples = if (customCrop) {
                sampleLuminance(image, topFrame, regionHeight, leftFrame, regionWidth)
            } else {
                sampleLuminance(image, topFrame, regionHeight)
            }
            FrameFingerprint.cellAverages(
                samples,
                SubtitleChangePolicy.SAMPLE_COLS,
                SubtitleChangePolicy.SAMPLE_ROWS,
                SubtitleChangePolicy.CELL_COLS,
                SubtitleChangePolicy.CELL_ROWS
            )
        }.getOrNull()
        val delta = if (cells != null) {
            videoDelta.evaluate(cells)
        } else {
            SubtitleChangeDetector.Decision.CHANGED
        }
        if (!SubtitleChangeDetector.needsOcr(delta)) {
            // 자막 영역이 그대로 → 비트맵·OCR 생략. 이미 떠 있는 번역 상자는 그대로 둡니다.
            runCatching { image.close() }
            if (overlaysHidden) mainHandler.post { restoreVideoOverlays() }
            videoIdleRounds++
            videoOcrBusy = false
            return
        }
        // v1.43: 화면이 바뀌었으니 절전 백오프를 즉시 풀고 원래 주기로 돌아갑니다.
        videoIdleRounds = 0

        // 2) 바뀐 프레임만 자막 영역 높이만큼 비트맵을 만듭니다(전체 화면 복사 생략).
        var bitmap = if (customCrop) {
            runCatching { imageToBitmapRegion(image, leftFrame, topFrame, regionWidth, regionHeight) }.getOrNull()
                ?: runCatching { imageToBitmapRegion(image, leftFrame, topFrame, regionWidth, regionHeight) }.getOrNull()
        } else {
            runCatching { imageToBitmap(image, topFrame, regionHeight) }.getOrNull()
                ?: runCatching { imageToBitmap(image, topFrame, regionHeight) }.getOrNull()
        }
        runCatching { image.close() }
        // v1.34: 프레임을 얻은 즉시 번역 상자를 되돌려 깜빡임 간격을 최소화합니다.
        // v1.40: 캡처 제외 모드(overlaysHidden=false)에서는 처음부터 숨긴 적이 없으므로 되돌릴 것도 없습니다.
        if (overlaysHidden) mainHandler.post { restoreVideoOverlays() }
        if (!videoAuto || session != videoSession || bitmap == null) {
            runCatching { bitmap?.recycle() }
            videoOcrBusy = false
            return
        }
        var work = bitmap
        var offsetY = if (cropFrame == null) 0 else topFrame
        var offsetX = if (cropFrame == null) 0 else leftFrame
        // v1.41: 지정 영역(custom)이면 OCR 블록도 이 영역 안에 엄격히 들어온 것만 번역합니다.
        var scopeBounds: VideoAutoPolicy.Box? = if (customCrop) cropFrame else null
        if (captureWidth > 0 && captureHeight > 0 &&
            FrameSizePolicy.mismatch(frameWidth, frameHeight, captureWidth, captureHeight)
        ) {
            val scaledCrop = AutoRegionPolicy.cropRect(cropMode, captureWidth, captureHeight, cropRegion)
            val targetWidth = if (scaledCrop != null) scaledCrop.width.coerceAtLeast(1) else captureWidth
            val targetHeight = if (scaledCrop != null) scaledCrop.height.coerceAtLeast(1) else captureHeight
            val resized = runCatching {
                Bitmap.createScaledBitmap(work, targetWidth, targetHeight, true)
            }.getOrNull()
            if (resized != null && resized !== work) {
                runCatching { work.recycle() }
                work = resized
            }
            offsetX = if (scaledCrop == null) 0 else scaledCrop.left
            offsetY = if (scaledCrop == null) 0 else scaledCrop.top
            if (customCrop) scopeBounds = scaledCrop
        }
        val ocrBitmap = work
        val config = TranslationConfigStore.load(videoPrefs())
        ProjectionHolder.config = config
        // OCR 콜백이 오지 않아도 다음 주기가 막히지 않게 8초 감시를 겁니다.
        val ocrSeq = ++videoOcrSeq
        mainHandler.removeCallbacks(videoOcrTimeoutRunnable)
        mainHandler.postDelayed(videoOcrTimeoutRunnable, VideoAutoPolicy.OCR_TIMEOUT_MS)
        val fullW = if (captureWidth > 0) captureWidth else frameWidth
        val fullH = if (captureHeight > 0) captureHeight else frameHeight
        // 사용자가 설정한 원문 언어를 존중합니다(AUTO일 때만 Sticky 3종 사용).
        Translator.recognizeVideoLines(
            ocrBitmap,
            config.targetLang,
            videoSticky,
            area,
            sourceLang = config.sourceLang,
            fullFrameWidth = fullW,
            fullFrameHeight = fullH,
            cropOffsetX = offsetX,
            cropOffsetY = offsetY
        ) { rawLines, _ ->
            if (!videoAuto || session != videoSession || ocrSeq != videoOcrSeq) {
                runCatching { ocrBitmap.recycle() }
                return@recognizeVideoLines
            }
            val lines = runCatching {
                AdaptiveOverlayAnalyzer.attachStyles(ocrBitmap, rawLines)
            }.getOrDefault(rawLines)
            runCatching { ocrBitmap.recycle() }
            mainHandler.removeCallbacks(videoOcrTimeoutRunnable)
            val shifted = if (offsetX == 0 && offsetY == 0) {
                lines
            } else {
                lines.map { line ->
                    RawLine(
                        line.text,
                        Rect(
                            line.rect.left + offsetX,
                            line.rect.top + offsetY,
                            line.rect.right + offsetX,
                            line.rect.bottom + offsetY
                        ),
                        line.style,
                        line.sourceRects.map { source ->
                            Rect(
                                source.left + offsetX,
                                source.top + offsetY,
                                source.right + offsetX,
                                source.bottom + offsetY
                            )
                        }
                    )
                }
            }
            val scope = scopeBounds
            val scoped = if (scope != null) {
                shifted.filter { line ->
                    AutoRegionPolicy.isStrictlyInside(
                        line.rect.left, line.rect.top, line.rect.right, line.rect.bottom, scope
                    )
                }
            } else {
                shifted
            }
            val scopedSignature = VideoAutoPolicy.signature(
                scoped.map { VideoAutoPolicy.TextLine(it.text, it.rect.left, it.rect.top) }
            )
            when (videoTracker.onOcr(scopedSignature)) {
                VideoSubtitleTracker.Decision.TRANSLATE -> {
                    videoPendingEmptyCheck = false
                    val generation = videoGate.begin()
                    // 사용자가 지정한 원문 언어 설정을 그대로 유지합니다.
                    Translator.translateBlocks(
                        scoped,
                        config,
                        // v1.42: 여러 줄 자막은 줄마다 번역이 끝나는 대로 그리면 새 자막이 조각조각 달라붙어
                        // 깜박입니다. 번역이 모두 모인 onDone 에서 한 번만 제자리 갱신해서
                        // 그 전까지는 이전 자막 상자를 그대로 유지합니다.
                        onUpdate = { _, _ -> },
                        onDone = { blocks, _, _ ->
                            if (videoAuto && session == videoSession && videoGate.isCurrent(generation) &&
                                blocks.isNotEmpty()
                            ) {
                                lastVideoBlocks = blocks
                                requestVideoRender(blocks, generation, session)
                            }
                        }
                    )
                }
                VideoSubtitleTracker.Decision.CLEAR -> {
                    videoPendingEmptyCheck = false
                    videoGate.cancel()
                    lastVideoBlocks = emptyList()
                    mainHandler.post {
                        // v1.35: 숨김 중이어도 상자를 지웁니다. 숨김만 되돌리면 옛 번역 상자가 남습니다.
                        if (videoAuto && session == videoSession) clearBlocks()
                    }
                }
                VideoSubtitleTracker.Decision.IGNORE_EMPTY -> {
                    // 자막이 사라진 것을 확인하려면 빈 OCR이 두 번 이어져야 합니다(EMPTY_CLEAR_FRAMES).
                    // v1.39: 노이즈 필터로 빈 결과가 나온 뒤 다음 회차가 3×6 모션 게이트·셀 변화 감지에서
                    // 건너뛰어지지 않도록 두 게이트 모두 강제로 통과시켜 상자를 빠르게 지웁니다.
                    if (videoTracker.lastSignature.isNotEmpty()) {
                        videoPendingEmptyCheck = true
                        videoDelta.forceNextOcr()
                        videoFrameMotion.forceNextOcr()
                    }
                }
                VideoSubtitleTracker.Decision.UNCHANGED -> {
                    videoPendingEmptyCheck = false
                }
            }
            videoOcrBusy = false
        }
    }

    /** 새 자막의 번역 결과를 메인 스레드에서 그립니다. 더 새 자막이 들어왔으면 그리지 않습니다. */
    private fun requestVideoRender(blocks: List<TranslatedBlock>, generation: Long, session: Long) {
        mainHandler.post {
            if (!videoAuto || exiting || session != videoSession || videoFrameHidden) return@post
            if (!videoGate.isCurrent(generation) || lastVideoBlocks !== blocks) return@post
            showBlocks(blocks)
        }
    }

    private fun onProjectionStopped(stopped: MediaProjection) {
        // 이전 세션의 늦은 콜백이 새 세션을 지우지 않도록 합니다.
        if (CaptureSessionPolicy.isStaleCallback(ProjectionHolder.projection, stopped)) return
        if (exiting) return
        ProjectionHolder.projection = null
        // v1.34: 화면 공유가 끊기면 동영상 자동 번역 주기도 멈춥니다.
        if (videoAuto) stopVideoMode(announce = false)
        // v1.33: 화면 공유가 끊기면 진행 중인 캡처·프레임 대기도 함께 취소하고,
        // 더 이상 갱신할 수 없는 번역 상자·영역 선택 창이 화면에 남지 않게 정리합니다.
        gate.cancel()
        mainHandler.removeCallbacks(captureTimeoutRunnable)
        if (capturing) {
            capturing = false
        }
        cancelActiveFrameWaiter()
        clearBlocks()
        removeMenu()
        hideHistoryPanel()
        hideMemoPanel()
        removeOverlayImmediate(regionView)
        regionView = null
        resetCaptureCache()
        releaseDisplay()
        mainHandler.post {
            if (exiting) return@post
            restoreChromeAfterCapture()
            updateBubbleState()
            showStatus("화면 공유가 끝났습니다. 번역 버튼을 누르면 다시 허용할 수 있습니다.", autoHideMs = 4_000)
        }
    }

    // ------------------------------------------------------------ overlays

    private fun overlayParams(
        width: Int,
        height: Int,
        extraFlags: Int = 0,
        fullScreen: Boolean = false,
        focusable: Boolean = false
    ): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        // v1.36: 기록 검색 입력칸을 쓸 때만 포커스를 받아 키보드를 띄웁니다(평소에는 터치 통과).
        val focusFlags = if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val flags = focusFlags or extraFlags or
            (if (fullScreen) WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS else 0)
        return WindowManager.LayoutParams(
            width, height, type,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (focusable) {
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
            }
            if (fullScreen) {
                // 오버레이 창의 (0,0)이 상태바·컷아웃 인셋에 밀리지 않고 물리 화면
                // (0,0)과 같아지게 합니다(overlay-translator의 newLayoutParams와 같은 설정).
                // 예전에는 이 설정이 없어서 전체 화면 번역 상자가 상태바 높이만큼
                // 아래로 밀려 원문과 어긋났습니다.
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    fitInsetsTypes = 0
                    fitInsetsSides = 0
                }
            }
        }
    }

    private fun removeOverlay(view: View?) {
        if (view == null || !::windowManager.isInitialized) return
        runCatching { windowManager.removeView(view) }
    }

    /**
     * v1.32: 창을 먼저 `INVISIBLE` 로 바꾼 뒤 `removeViewImmediate()` 로 즉시 뗍니다.
     * `removeView()` 는 다음 트래버설까지 창이 화면 합성에 남을 수 있어, 캡처 프레임에
     * 이전 번역 상자·결과 창이 찍혀 다시 번역되는 원인이 되었습니다.
     */
    private fun removeOverlayImmediate(view: View?) {
        if (view == null || !::windowManager.isInitialized) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runCatching { windowManager.removeView(view) }
            return
        }
        runCatching { view.visibility = View.INVISIBLE }
        val removed = runCatching { windowManager.removeViewImmediate(view) }.isSuccess
        if (!removed) runCatching { windowManager.removeView(view) }
    }

    private fun bubbleState(): FloatingUiSpec.BubbleState = when {
        ProjectionHolder.projection == null -> FloatingUiSpec.BubbleState.IDLE
        capturing -> FloatingUiSpec.BubbleState.WORKING
        else -> FloatingUiSpec.BubbleState.READY
    }

    private fun updateBubbleState() {
        val state = bubbleState()
        floatButton?.state = state
        menuStateView?.let { chip ->
            // v1.34: 동영상 자동 번역 중에는 상태 칩에 '영상 자동 중'을 또렷하게 보여 줍니다.
            val videoOn = videoAuto && state != FloatingUiSpec.BubbleState.WORKING
            val shownState = if (videoOn) FloatingUiSpec.BubbleState.READY else state
            chip.text = if (videoOn) VideoModeSetting.CHIP_LABEL else FloatingUiSpec.statusLabel(state)
            chip.setTextColor(
                if (videoOn) MenuStyle.statusChipText(FloatingUiSpec.BubbleState.READY)
                else MenuStyle.statusChipText(state)
            )
            chip.background = roundedBackground(
                if (videoOn) 0x330D9488 else MenuStyle.statusChipBg(state),
                dp(10f),
                if (videoOn) 0x880D9488.toInt() else MenuStyle.statusChipStroke(state),
                dp(1f)
            )
            chip.setCompoundDrawables(
                statusDotDrawable(FloatingUiSpec.badgeColor(shownState), dpInt(7f), 0x66FFFFFF, dp(1f)),
                null, null, null
            )
        }
    }

    /**
     * 플로팅 번역 버블.
     *
     * 기본 버튼 대신 앱 아이콘과 같은 모티프를 그린 원형 버블을 띄웁니다.
     * 끌어서 옮기면 화면 밖으로 나가지 않게 자르고, 손을 떼면 가까운 가장자리에 붙습니다.
     */
    private fun showFloatButton() {
        val bubble = TranslateBubbleView(this).apply {
            state = bubbleState()
            contentDescription =
                "${AppBrand.NAME} 번역 버튼 · 한 번 누르면 메뉴, 두 번 누르면 바로 번역, 길게 누르면 방금 번역 다시 보기"
            isClickable = true
        }
        val sizePx = dpInt(FloatingUiSpec.BUBBLE_SIZE_DP.toFloat())
        val collapsedW = dpInt(BubbleDockPolicy.COLLAPSED_WIDTH_DP.toFloat())
        val collapsedH = dpInt(BubbleDockPolicy.COLLAPSED_HEIGHT_DP.toFloat())
        val marginPx = dpInt(FloatingUiSpec.BUBBLE_MARGIN_DP.toFloat())
        val initialScreen = physicalDisplaySize()
        // v1.36: 지난 위치·가장자리·접힘 상태 복원
        val savedPrefs = videoPrefs()
        bubbleCollapsed = savedPrefs.getBoolean(KEY_BUBBLE_COLLAPSED, false)
        bubbleEdge = if (savedPrefs.getString(KEY_BUBBLE_EDGE, "left") == "right") {
            BubbleDockPolicy.Edge.RIGHT
        } else {
            BubbleDockPolicy.Edge.LEFT
        }
        val initW = if (bubbleCollapsed) collapsedW else sizePx
        val initH = if (bubbleCollapsed) collapsedH else sizePx
        val defaultY = (initialScreen.y * 0.32f).toInt()
        val savedY = savedPrefs.getInt(KEY_BUBBLE_Y, defaultY)
        val initial = if (bubbleCollapsed) {
            BubbleDockPolicy.collapsePosition(
                bubbleEdge, savedY, collapsedW, collapsedH, initialScreen.x, initialScreen.y, marginPx
            )
        } else {
            BubbleDockPolicy.dockPosition(
                bubbleEdge, savedY, sizePx, sizePx, initialScreen.x, initialScreen.y, marginPx
            )
        }
        bubble.collapsed = bubbleCollapsed
        bubble.dockRight = bubbleEdge == BubbleDockPolicy.Edge.RIGHT
        val params = overlayParams(initW, initH).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initial.x
            y = initial.y
        }
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var longPressed = false
        // v1.33: 화면을 돌린 뒤에도 드래그 경계가 지금 화면 크기를 쓰도록 제스처가 시작될 때마다 갱신합니다.
        var screen = initialScreen
        // v1.24: 길게 누르기 = 방금 번역 다시 보기(드래그로 판정되면 취소).
        val longPressRunnable = Runnable {
            if (!dragging && !longPressed) {
                longPressed = true
                bubbleTaps.cancel()
                mainHandler.removeCallbacks(bubbleTapRunnable)
                bubble.isPressed = false
                removeMenu()
                showLastTranslation()
            }
        }
        bubble.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = params.x; startY = params.y
                    // v1.33: 회전·분할 화면 변경 뒤의 최신 화면 크기로 경계를 다시 잡습니다.
                    screen = physicalDisplaySize()
                    dragging = false
                    longPressed = false
                    cancelBubbleAnimator()
                    view.isPressed = true
                    if (!bubbleCollapsed) {
                        mainHandler.postDelayed(longPressRunnable, BubbleGestureSpec.LONG_PRESS_MS)
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (bubbleCollapsed) return@setOnTouchListener true
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging &&
                        (abs(dx) > dp(FloatingUiSpec.BUBBLE_DRAG_SLOP_DP) ||
                            abs(dy) > dp(FloatingUiSpec.BUBBLE_DRAG_SLOP_DP))
                    ) {
                        dragging = true
                        view.isPressed = false
                        mainHandler.removeCallbacks(longPressRunnable)
                        bubbleTaps.cancel()
                        mainHandler.removeCallbacks(bubbleTapRunnable)
                        removeMenu()
                    }
                    if (dragging) {
                        val moved = FloatingUiSpec.clamp(
                            startX + dx.toInt(), startY + dy.toInt(),
                            sizePx, sizePx, screen.x, screen.y, marginPx
                        )
                        params.x = moved.x
                        params.y = moved.y
                        runCatching { windowManager.updateViewLayout(bubble, params) }
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    view.isPressed = false
                    if (bubbleCollapsed) {
                        // v1.36: 접힌 손잡이는 탭하면 원래 버블로 펴집니다.
                        if (event.actionMasked == MotionEvent.ACTION_UP) expandBubble()
                        return@setOnTouchListener true
                    }
                    if (dragging) {
                        screen = physicalDisplaySize()
                        // v1.36: 손을 떼면 가까운 왼쪽/오른쪽 가장자리로 미끄러지듯 붙습니다.
                        val takenSize = dpInt(FloatingUiSpec.BUBBLE_SIZE_DP.toFloat())
                        val edge = BubbleDockPolicy.nearestEdge(params.x, takenSize, screen.x)
                        bubbleEdge = edge
                        val settled = BubbleDockPolicy.dockPosition(
                            edge, params.y, takenSize, takenSize, screen.x, screen.y, marginPx
                        )
                        animateBubbleTo(bubble, params, settled.x, settled.y)
                        persistBubbleState()
                        dragging = false
                    } else if (event.actionMasked == MotionEvent.ACTION_UP && !longPressed) {
                        // 한 번 탭이면 두 번 탭일 가능성을 잠깐 기다렸다가 메뉴를 열고,
                        // 두 번째 탭이 곧바로 오면 메뉴 없이 전체 번역을 시작합니다.
                        if (bubbleTaps.onTap(SystemClock.uptimeMillis())) {
                            mainHandler.removeCallbacks(bubbleTapRunnable)
                            triggerFullTranslate()
                        } else {
                            mainHandler.removeCallbacks(bubbleTapRunnable)
                            mainHandler.postDelayed(bubbleTapRunnable, BubbleGestureSpec.DOUBLE_TAP_MS)
                        }
                    }
                    true
                }
                else -> false
            }
        }
        try {
            windowManager.addView(bubble, params)
            floatButton = bubble
            bubbleParams = params
            // v1.40: 버블도 화면 캡처에서 빼서 동영상 프레임에 찍히지 않게 합니다(숨김 깜박임 제거).
            applyVideoCaptureExclusion(bubble)
        } catch (e: RuntimeException) {
            floatButton = null
            bubbleParams = null
            toast("플로팅 버튼 실패: ${e.message}")
        }
    }

    private fun persistBubbleState() {
        val params = bubbleParams ?: return
        videoPrefs().edit()
            .putInt(KEY_BUBBLE_X, params.x)
            .putInt(KEY_BUBBLE_Y, params.y)
            .putBoolean(KEY_BUBBLE_COLLAPSED, bubbleCollapsed)
            .putString(KEY_BUBBLE_EDGE, if (bubbleEdge == BubbleDockPolicy.Edge.RIGHT) "right" else "left")
            .apply()
    }

    private fun cancelBubbleAnimator() {
        bubbleAnimator?.cancel()
        bubbleAnimator = null
    }

    /** v1.36: 가장자리 도킹 슬라이드 애니메이션. 화면이 바뀌었거나 버블이 사라졌으면 중단합니다. */
    private fun animateBubbleTo(
        bubble: TranslateBubbleView,
        params: WindowManager.LayoutParams,
        toX: Int,
        toY: Int
    ) {
        cancelBubbleAnimator()
        val fromX = params.x
        val fromY = params.y
        if (fromX == toX && fromY == toY) return
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = BubbleDockPolicy.DOCK_ANIM_MS
            addUpdateListener { animator ->
                if (floatButton !== bubble) return@addUpdateListener
                val fraction = animator.animatedValue as Float
                params.x = (fromX + (toX - fromX) * fraction).toInt()
                params.y = (fromY + (toY - fromY) * fraction).toInt()
                runCatching { windowManager.updateViewLayout(bubble, params) }
            }
        }
        bubbleAnimator = anim
        anim.start()
    }

    /** v1.36: 버블을 화면 옆의 얇은 손잡이로 접습니다. */
    private fun collapseBubble() {
        val bubble = floatButton ?: return
        val params = bubbleParams ?: return
        cancelBubbleAnimator()
        val screen = physicalDisplaySize()
        val sizePx = dpInt(FloatingUiSpec.BUBBLE_SIZE_DP.toFloat())
        val cw = dpInt(BubbleDockPolicy.COLLAPSED_WIDTH_DP.toFloat())
        val ch = dpInt(BubbleDockPolicy.COLLAPSED_HEIGHT_DP.toFloat())
        val marginPx = dpInt(FloatingUiSpec.BUBBLE_MARGIN_DP.toFloat())
        bubbleEdge = BubbleDockPolicy.nearestEdge(params.x, sizePx, screen.x)
        bubbleCollapsed = true
        bubble.collapsed = true
        bubble.dockRight = bubbleEdge == BubbleDockPolicy.Edge.RIGHT
        val target = BubbleDockPolicy.collapsePosition(
            bubbleEdge, params.y, cw, ch, screen.x, screen.y, marginPx
        )
        params.width = cw
        params.height = ch
        params.x = target.x
        params.y = target.y
        runCatching { windowManager.updateViewLayout(bubble, params) }
        persistBubbleState()
        showStatus("버블을 접었습니다 · 손잡이를 누르면 펴집니다", autoHideMs = 1_800)
    }

    /** v1.36: 접힌 손잡이를 원래 버블 크기로 펴고 가장자리에 붙입니다. */
    private fun expandBubble() {
        val bubble = floatButton ?: return
        val params = bubbleParams ?: return
        cancelBubbleAnimator()
        val screen = physicalDisplaySize()
        val sizePx = dpInt(FloatingUiSpec.BUBBLE_SIZE_DP.toFloat())
        val marginPx = dpInt(FloatingUiSpec.BUBBLE_MARGIN_DP.toFloat())
        val target = BubbleDockPolicy.expandPosition(
            bubbleEdge, params.y, sizePx, screen.x, screen.y, marginPx
        )
        params.width = sizePx
        params.height = sizePx
        params.x = target.x
        params.y = target.y
        bubbleCollapsed = false
        bubble.collapsed = false
        bubble.dockRight = bubbleEdge == BubbleDockPolicy.Edge.RIGHT
        runCatching { windowManager.updateViewLayout(bubble, params) }
        persistBubbleState()
    }

    // ------------------------------------------------------------- menu

    private var menuStateView: TextView? = null

    private fun toggleMenu() {
        if (menuView != null) {
            removeMenu()
            return
        }
        if (ProjectionHolder.projection == null) {
            // 화면 공유 세션이 없으면(프로세스 재시작 등) 안내만 하지 않고 MainActivity 권한 요청으로 연결합니다.
            requestProjectionFromUser()
            return
        }
        val menuWidthPx = dpInt(FloatingUiSpec.MENU_WIDTH_DP.toFloat())
        val shadowPad = dpInt(FloatingUiSpec.PANEL_SHADOW_PAD_DP.toFloat())
        val corner = dp(FloatingUiSpec.MENU_CORNER_DP)
        // v1.33: 세로 그라데이션 다크 글래스 패널 + 넉넉한 그림자
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = panelBackground(corner)
            elevation = dp(14f)
            setPadding(dpInt(8f), dpInt(10f), dpInt(8f), dpInt(8f))
        }
        card.addView(menuHeader())
        // v1.24: 상단에 다시 보기·고정을 둡니다. v1.26: 최근 기록과 토글 칩 추가.
        card.addView(recallRow())
        card.addView(historyRow())
        card.addView(toggleChipsRow())
        card.addView(menuSectionLabel("자동 번역"))
        // v1.34: 동영상 자동 번역 원탭 토글(영·중·일 자동 감지)
        card.addView(menuRow(
            MenuIconKind.VIDEO,
            VideoModeSetting.MENU_LABEL,
            tint = if (videoAuto && videoArea != VideoAutoPolicy.AREA_CUSTOM) FloatingUiSpec.COL_READY else FloatingUiSpec.COL_SKY,
            trailing = VideoModeSetting.toggleTrailing(videoAuto)
        ) {
            removeMenu()
            if (videoAuto) stopVideoMode(announce = true) else startVideoMode(announce = true)
        })
        // v1.36: 드래그한 네모 영역만 0.3초마다 자동 번역
        val customActive = videoAuto && videoArea == VideoAutoPolicy.AREA_CUSTOM
        card.addView(menuRow(
            MenuIconKind.CUSTOM_REGION,
            AutoRegionPolicy.MENU_LABEL,
            tint = if (customActive) FloatingUiSpec.COL_READY else FloatingUiSpec.COL_SKY,
            trailing = AutoRegionPolicy.trailing(customActive)
        ) {
            removeMenu(); selectRegion(watchMode = true)
        })
        card.addView(menuDivider())
        card.addView(menuSectionLabel("번역"))
        card.addView(menuRow(MenuIconKind.FULL, "전체 화면 번역") {
            removeMenu(); capture(null, force = true)
        })
        card.addView(menuRow(MenuIconKind.AREA, "부분 화면 번역") {
            removeMenu(); selectRegion()
        })
        card.addView(menuRow(MenuIconKind.TEXT, "원문 위치에 표시") {
            removeMenu(); blockMode = true; capture(null, force = true)
        })
        // v1.43: 메뉴에서 바로 번역 상자 투명도 조절(100% → 80% → 60%)
        val quickAppearance = AppearanceStore.load(videoPrefs())
        card.addView(menuRow(
            MenuIconKind.OPACITY,
            "상자 투명도",
            tint = FloatingUiSpec.COL_SKY,
            trailing = OverlayQuickOpacity.label(quickAppearance.bgOpacity)
        ) {
            removeMenu(); cycleOverlayOpacity()
        })
        card.addView(menuRow(MenuIconKind.CLEAR, "번역 상자 지우기") {
            removeMenu(); cancelActiveCaptureAndClear()
        })
        card.addView(menuDivider())
        card.addView(menuSectionLabel("도구 · 읽기"))
        // v1.36: 번역 읽어주기(TTS)
        card.addView(menuRow(MenuIconKind.SPEAK, "번역 읽어주기 (TTS)", trailing = "읽기") {
            removeMenu(); speakLatestTranslation()
        })
        // v1.36: 단어장·메모
        val memoCount = memoBook.size
        card.addView(menuRow(
            MenuIconKind.BOOK,
            if (memoCount > 0) "단어장·메모 · ${memoCount}개" else "단어장·메모 · 없음",
            tint = if (memoCount > 0) FloatingUiSpec.COL_TEXT else FloatingUiSpec.COL_TEXT_DIM,
            trailing = "\u203A"
        ) {
            removeMenu(); showMemoPanel()
        })
        card.addView(menuRow(MenuIconKind.SETTINGS, "언어·엔진 설정", trailing = "\u203A") {
            removeMenu()
            runCatching {
                startActivity(
                    Intent(this@CaptureService, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            }
        })
        // v1.36: 버블을 화면 옆 손잡이로 접기
        card.addView(menuRow(MenuIconKind.COLLAPSE, "버블 접기") {
            removeMenu(); collapseBubble()
        })
        card.addView(menuDivider())
        card.addView(menuRow(MenuIconKind.POWER, "완전 종료", FloatingUiSpec.COL_CORAL) {
            removeMenu(); exitService()
        })
        card.addView(menuRow(MenuIconKind.CLOSE, "닫기") { removeMenu() })

        // v1.33: 그림자가 잘리지 않게 바깥 여백을 가진 ScrollView 로 감쌉니다.
        // 화면이 작거나 가로 방향이면 메뉴 높이를 화면 안으로 제한하고 안에서 스크롤됩니다.
        val scroll = ScrollView(this).apply {
            isFillViewport = false
            clipToPadding = false
            setPadding(shadowPad, shadowPad, shadowPad, shadowPad)
            addView(
                card,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        val params = overlayParams(
            menuWidthPx + shadowPad * 2,
            WindowManager.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val bubble = bubbleParams
            x = bubble?.x ?: 24
            y = bubble?.y ?: 420
        }
        try {
            windowManager.addView(scroll, params)
            menuView = scroll
            CaptureExclusion.applyWhenReady(scroll)
            floatButton?.menuOpen = true
            updateBubbleState()
            // 실제 높이를 잰 뒤 화면 안으로 제한하고 버블 옆으로 자리를 잡습니다.
            scroll.post {
                if (menuView !== scroll) return@post
                val bubble = bubbleParams
                val sizePx = dpInt(FloatingUiSpec.BUBBLE_SIZE_DP.toFloat())
                val screen = physicalDisplaySize()
                val maxHeight = PanelLayoutPolicy.maxHeight(
                    screen.y, PanelLayoutPolicy.MENU_MAX_RATIO, dpInt(240f)
                )
                var finalHeight = scroll.height
                if (PanelLayoutPolicy.needsScroll(finalHeight, maxHeight)) {
                    params.height = maxHeight
                    runCatching { windowManager.updateViewLayout(scroll, params) }
                    finalHeight = maxHeight
                }
                val position = FloatingUiSpec.menuPosition(
                    bubble = FloatingUiSpec.Position(bubble?.x ?: 0, bubble?.y ?: 0),
                    bubbleSize = sizePx,
                    menuWidth = if (params.width > 0) params.width else menuWidthPx + shadowPad * 2,
                    menuHeight = if (finalHeight > 0) finalHeight else sizePx * 8,
                    screenWidth = screen.x,
                    screenHeight = screen.y,
                    gapPx = dpInt(FloatingUiSpec.MENU_GAP_DP.toFloat()),
                    marginPx = dpInt(FloatingUiSpec.MENU_MARGIN_DP.toFloat())
                )
                params.x = position.x
                params.y = position.y
                runCatching { windowManager.updateViewLayout(scroll, params) }
            }
        } catch (_: RuntimeException) {
            menuView = null
            menuStateView = null
        }
    }

    /** 메뉴 맨 위: 앱 이름·현재 상태 칩과, 지금 엔진·언어 요약(v1.26). */
    private fun menuHeader(): View {
        val state = bubbleState()
        val chip = TextView(this).apply {
            text = FloatingUiSpec.statusLabel(state)
            setTextColor(MenuStyle.statusChipText(state))
            textSize = MenuStyle.CHIP_SP
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dpInt(8f), dpInt(3f), dpInt(8f), dpInt(3f))
            background = roundedBackground(
                MenuStyle.statusChipBg(state), dp(10f), MenuStyle.statusChipStroke(state), dp(1f)
            )
            // v1.33: 상태 점을 글자 앞에 붙인 상태별 그라데이션 필 배지
            setCompoundDrawables(
                statusDotDrawable(FloatingUiSpec.badgeColor(state), dpInt(7f), 0x66FFFFFF, dp(1f)),
                null, null, null
            )
            compoundDrawablePadding = dpInt(5f)
        }
        menuStateView = chip
        val config = ProjectionHolder.config
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpInt(8f), dpInt(2f), dpInt(6f), dpInt(8f))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                // v1.43: 히어로 카드와 같은 브랜드 타일을 메뉴 머리글에도 놓아 두 화면이 이어져 보입니다.
                addView(BrandTileView(context), LinearLayout.LayoutParams(
                    dpInt(MenuStyle.HEADER_TILE_DP.toFloat()),
                    dpInt(MenuStyle.HEADER_TILE_DP.toFloat())
                ).apply { marginEnd = dpInt(8f) })
                addView(TextView(context).apply {
                    text = AppBrand.NAME
                    setTextColor(FloatingUiSpec.COL_TEXT)
                    textSize = MenuStyle.HEADER_TITLE_SP
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(0, WindowManager.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(chip)
            })
            // 둘째 줄: 지금 어떤 엔진으로 어느 언어를 번역하는지 한눈에.
            addView(TextView(context).apply {
                text = MenuStyle.summary(config.engine, config.sourceLang, config.targetLang)
                setTextColor(FloatingUiSpec.COL_TEXT_DIM)
                textSize = MenuStyle.HEADER_SUB_SP
                setPadding(0, dpInt(4f), 0, 0)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            // v1.43: Edge 무료가 연속 실패로 쉬는 중이면 지금 상태와 자동 재시도 시각을 알립니다.
            EdgeHealth.cooldownLabel()?.let { edgeLine ->
                addView(TextView(context).apply {
                    text = edgeLine
                    setTextColor(0xFFFFD66B.toInt())
                    textSize = MenuStyle.CHIP_SP
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setPadding(0, dpInt(4f), 0, 0)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
            // v1.34: 동영상 자동 번역 중 표시 — '영상 자동 중 · 영/중/일 감지'
            // v1.36: 지정 영역 자동이면 '지정 영역 자동 중 · 0.3초마다'
            val videoLine = if (videoAuto && videoArea == VideoAutoPolicy.AREA_CUSTOM) {
                AutoRegionPolicy.STATUS_LINE
            } else {
                VideoModeSetting.statusLine(videoAuto)
            }
            if (videoLine != null) {
                addView(TextView(context).apply {
                    text = videoLine
                    setTextColor(0xFF7DF0BE.toInt())
                    textSize = MenuStyle.CHIP_SP
                    setTypeface(typeface, Typeface.BOLD)
                    setPadding(0, dpInt(4f), 0, 0)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
        }
    }

    /** 메뉴 위쪽: 최근 번역 기록(v1.26). */
    private fun historyRow(): View {
        val count = history.size
        val label = if (count > 0) "최근 번역 기록 · ${count}건" else "최근 번역 기록 · 없음"
        return menuRow(
            MenuIconKind.HISTORY,
            label,
            tint = if (count > 0) FloatingUiSpec.COL_TEXT else FloatingUiSpec.COL_TEXT_DIM,
            dimmed = count <= 0
        ) {
            removeMenu()
            showHistoryPanel()
        }
    }

    /** 메뉴 위쪽: 방금 번역 다시 보기(기억해 둔 번역이 있을 때만 또렷하게). */
    private fun recallRow(): View {
        val available = recall.isAvailable
        return menuRow(
            MenuIconKind.RECALL,
            recall.label(),
            tint = if (available) FloatingUiSpec.COL_SKY else FloatingUiSpec.COL_TEXT_DIM,
            dimmed = !available
        ) {
            removeMenu()
            showLastTranslation()
        }
    }

    /**
     * 메뉴 위쪽: 알약 칩 둘 — 번역 고정 / 카드 탭 복사(v1.26).
     *
     * v1.24의 '번역 고정' 한 줄짜리 토글을 칩으로 줄여, 두 가지를 한 줄에 모았습니다.
     */
    private fun toggleChipsRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dpInt(8f), dpInt(4f), dpInt(8f), dpInt(4f))
        }
        row.addView(
            toggleChip(MenuIconKind.PIN, "고정", pinned) { value ->
                pinned = value
                // 고정을 풀면 다시 유예 시간부터 셉니다(끄자마자 사라지지 않게).
                if (!pinned) motionTracker.restart(SystemClock.uptimeMillis())
                updateBubbleState()
                showStatus(
                    if (pinned) "번역 고정 켜짐 · 화면이 움직여도 유지" else "번역 고정 꺼짐 · 화면이 움직이면 숨김",
                    autoHideMs = 1_800
                )
            },
            LinearLayout.LayoutParams(0, dpInt(FloatingUiSpec.MENU_ROW_HEIGHT_DP - 10f), 1f)
        )
        row.addView(
            toggleChip(MenuIconKind.COPY, "카드 복사", cardTapEnabled) { value ->
                cardTapEnabled = value
                getSharedPreferences(TranslationConfigStore.PREFS, MODE_PRIVATE)
                    .edit().putBoolean(KEY_CARD_TAP, value).apply()
                // v1.29: 블록 창이 직접 탭을 받으므로 켜짐/꺼짐만 반영하면 됩니다.
                refreshBlockTapEnabled()
                showStatus(
                    if (value) "카드 탭 복사 켜짐 · 카드를 누르면 번역문, 길게 누르면 원문" else "카드 탭 복사 꺼짐",
                    autoHideMs = 2_200
                )
            },
            LinearLayout.LayoutParams(0, dpInt(FloatingUiSpec.MENU_ROW_HEIGHT_DP - 10f), 1f).apply {
                marginStart = dpInt(6f)
            }
        )
        return row
    }

    /** 켜짐/꺼짐 알약 칩 하나. 누를 때마다 상태를 뒤집고 [onToggle]로 알립니다. */
    private fun toggleChip(
        kind: MenuIconKind,
        label: String,
        initial: Boolean,
        onToggle: (Boolean) -> Unit
    ): View {
        var value = initial
        val chipHeight = dpInt(FloatingUiSpec.MENU_ROW_HEIGHT_DP - 10f)
        val icon = MenuIconView(this).apply {
            this.kind = kind
            color = FloatingUiSpec.COL_TEXT
        }
        val textView = TextView(this).apply {
            this.text = label
            textSize = MenuStyle.CHIP_SP
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpInt(9f), 0, dpInt(9f), 0)
            isClickable = true
            elevation = dp(3f)
            addView(icon, LinearLayout.LayoutParams(dpInt(16f), dpInt(16f)).apply {
                marginEnd = dpInt(6f)
            })
            addView(textView, LinearLayout.LayoutParams(0, WindowManager.LayoutParams.WRAP_CONTENT, 1f))
            layoutParams = LinearLayout.LayoutParams(0, chipHeight, 1f)
        }
        fun applyStyle() {
            // v1.33: 켜짐 = 짙은 블루 그라데이션 + 흰 글씨, 꺼짐 = 반투명 회색 칩
            if (value) {
                chip.background = gradientRippleBackground(
                    FloatingUiSpec.COL_BLUE_DEEP, FloatingUiSpec.COL_INDIGO_DEEP,
                    dp(14f), 0x40FFFFFF
                )
                textView.setTextColor(0xFFFFFFFF.toInt())
                icon.color = 0xFFFFFFFF.toInt()
            } else {
                chip.background = rippleBackground(
                    MenuStyle.CHIP_OFF_BG, dp(14f), 0x2EFFFFFF, 0x33FFFFFF, dp(1f)
                )
                textView.setTextColor(FloatingUiSpec.COL_TEXT)
                icon.color = FloatingUiSpec.COL_TEXT
            }
        }
        chip.setOnClickListener {
            value = !value
            applyStyle()
            onToggle(value)
        }
        applyStyle()
        return chip
    }

    private fun menuDivider(): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, dpInt(1f)
        ).apply { setMargins(dpInt(10f), dpInt(6f), dpInt(10f), dpInt(6f)) }
        // v1.33: 가운데가 밝고 양끝이 사라지는 얇은 구분선
        background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(0x00FFFFFF, 0x33FFFFFF, 0x00FFFFFF)
        )
    }

    /** v1.36: 플로팅 메뉴의 섹션 제목(자동 번역 / 번역 / 도구·읽기). */
    private fun menuSectionLabel(text: String): View = TextView(this).apply {
        this.text = text
        setTextColor(0x99AFC0E8.toInt())
        textSize = 10f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        letterSpacing = 0.06f
        setPadding(dpInt(12f), dpInt(6f), dpInt(10f), dpInt(2f))
        layoutParams = LinearLayout.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT
        )
    }

    private fun menuRow(
        kind: MenuIconKind,
        label: String,
        accent: Int? = null,
        tint: Int? = null,
        dimmed: Boolean = false,
        trailing: String? = null,
        onClick: () -> Unit
    ): View {
        val baseTint = tint ?: accent ?: FloatingUiSpec.COL_TEXT
        // 기억해 둔 번역이 없을 때는 눌러도 되는지 한눈에 보이도록 흐리게 그립니다.
        val shown = if (dimmed) (baseTint and 0x00FFFFFF) or 0x66000000 else baseTint
        val icon = MenuIconView(this).apply {
            this.kind = kind
            color = shown
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpInt(10f), 0, dpInt(12f), 0)
            background = rippleBackground(
                if (accent != null) 0x14FF6B6B else 0x00000000,
                dp(14f),
                if (accent != null) 0x33FF6B6B else 0x2EFFFFFF
            )
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                dpInt(FloatingUiSpec.MENU_ROW_HEIGHT_DP.toFloat())
            )
            // v1.43: 아이콘 뒤에 작은 유리 타일을 깔아 줄마다 같은 리듬으로 정돈합니다.
            addView(FrameLayout(context).apply {
                background = roundedBackground(
                    when {
                        accent != null -> 0x1AFF6B6B
                        dimmed -> 0x0AFFFFFF
                        else -> 0x1AFFFFFF
                    },
                    dp(9f)
                )
                addView(icon, FrameLayout.LayoutParams(
                    dpInt(MenuStyle.ROW_ICON_SIZE_DP.toFloat()),
                    dpInt(MenuStyle.ROW_ICON_SIZE_DP.toFloat()),
                    Gravity.CENTER
                ))
            }, LinearLayout.LayoutParams(
                dpInt(MenuStyle.ROW_ICON_TILE_DP.toFloat()),
                dpInt(MenuStyle.ROW_ICON_TILE_DP.toFloat())
            ).apply { marginEnd = dpInt(10f) })
            addView(TextView(context).apply {
                text = label
                setTextColor(shown)
                textSize = MenuStyle.ROW_LABEL_SP
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, WindowManager.LayoutParams.WRAP_CONTENT, 1f))
            if (trailing != null) {
                addView(TextView(context).apply {
                    text = trailing
                    setTextColor(FloatingUiSpec.COL_TEXT_DIM)
                    textSize = 18f
                    setPadding(dpInt(6f), 0, 0, 0)
                })
            }
            setOnClickListener { onClick() }
        }
        return row
    }
    /**
     * 화면 공유 세션이 없을 때 MainActivity 를 열어 자연스럽게 OS 권한 요청 흐름으로 이어 줍니다.
     * (Android 정책상 프로세스가 새로 시작되면 새 토큰이 꼭 필요합니다.)
     */
    private fun requestProjectionFromUser() {
        showStatus("화면 공유를 허용해 주세요", autoHideMs = 2_500)
        runCatching {
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                    )
                    putExtra(MainActivity.EXTRA_REQUEST_CAPTURE, true)
                }
            )
        }
    }

    private fun removeMenu() {
        removeOverlayImmediate(menuView)
        menuView = null
        menuStateView = null
        floatButton?.menuOpen = false
    }

    /**
     * v1.43: 메뉴의 '상자 투명도' 한 줄 — 100% → 80% → 60% 순서로 다크 카드 배경 불투명도를 돌립니다.
     * 저장값은 설정 화면의 '배경 불투명도'와 같은 키(AppearanceStore)라 양쪽이 항상 같습니다.
     */
    private fun cycleOverlayOpacity() {
        val current = AppearanceStore.load(videoPrefs())
        val next = OverlayQuickOpacity.next(current.bgOpacity)
        val updated = current.copy(bgOpacity = next).normalized()
        AppearanceStore.save(videoPrefs(), updated)
        appearance = updated
        val styleMode = OverlayStyleModes.normalize(ProjectionHolder.config.overlayStyle)
        if (lastBlocks.isNotEmpty() && !capturing && !videoFrameHidden) {
            showBlocks(lastBlocks)
        }
        showStatus(OverlayQuickOpacity.appliedMessage(next, styleMode), autoHideMs = 2_000)
    }

    private fun toast(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    }

    /** 인식·번역 상태를 화면 아래에 잠깐 띄웁니다(터치 통과). */
    private fun showStatus(text: String, autoHideMs: Long = 0L) {
        if (exiting) return
        removeOverlayImmediate(statusView)
        statusView = null
        val shadowPad = dpInt(10f)
        val screenWidth = physicalDisplaySize().x
        // v1.43: 문구의 의미(진행 중·완료·주의·실패)에 따라 상태 점과 테두리 색을 바꿉니다.
        val feedbackKind = StatusFeedback.kindOf(text)
        // v1.33: 다크 글래스 그라데이션 + 상태 점이 들어간 필 배지(작은 그림자 포함)
        val pill = TextView(this).apply {
            this.text = text
            setTextColor(FloatingUiSpec.COL_TEXT)
            textSize = 12.5f
            setPadding(dpInt(18f), dpInt(9f), dpInt(18f), dpInt(9f))
            gravity = Gravity.CENTER
            // v1.33: 긴 안내문이 화면 밖으로 잘리지 않도록 너비를 제한하고 줄바꿈합니다.
            maxWidth = (screenWidth - dpInt(48f)).coerceAtLeast(dpInt(160f))
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(dp(1.5f), 1f)
            background = panelBackground(
                dp(FloatingUiSpec.STATUS_CORNER_DP.toFloat()),
                FloatingUiSpec.COL_PANEL_TOP, FloatingUiSpec.COL_PANEL_BOTTOM,
                StatusFeedback.borderColor(feedbackKind), dp(1f)
            )
            elevation = dp(10f)
            setCompoundDrawables(
                statusDotDrawable(StatusFeedback.dotColor(feedbackKind), dpInt(9f), 0x66FFFFFF, dp(1f)),
                null, null, null
            )
            compoundDrawablePadding = dpInt(8f)
        }
        val holder = FrameLayout(this).apply {
            setPadding(shadowPad, shadowPad, shadowPad, shadowPad)
            clipToPadding = false
            addView(
                pill,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        val params = overlayParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dpInt(96f)
        }
        try {
            windowManager.addView(holder, params)
            statusView = holder
            CaptureExclusion.applyWhenReady(holder)
            if (autoHideMs > 0L) {
                mainHandler.postDelayed({
                    if (statusView === holder) {
                        removeOverlayImmediate(holder)
                        statusView = null
                    }
                }, autoHideMs)
            }
        } catch (_: RuntimeException) {
            statusView = null
        }
    }

    private fun hideStatus() {
        removeOverlayImmediate(statusView)
        statusView = null
    }

    // ------------------------------------------------- v1.36 TTS · 단어장

    /** TTS 헬퍼를 처음 쓸 때 만듭니다. 엔진을 못 쓰면 상태로 안내합니다(예외로 죽지 않음). */
    private fun speaker(): TranslationSpeaker {
        val existing = speaker
        if (existing != null) return existing
        val created = TranslationSpeaker(this) {
            mainHandler.post {
                showStatus(SpeechTextPolicy.UNAVAILABLE_MESSAGE, autoHideMs = 2_600)
            }
        }
        speaker = created
        return created
    }

    /** 번역문을 대상 언어 발음으로 읽어줍니다. */
    private fun speakTranslation(text: String, langCode: String = ProjectionHolder.config.targetLang) {
        if (!SpeechTextPolicy.canSpeak(text)) {
            showStatus(SpeechTextPolicy.EMPTY_MESSAGE, autoHideMs = 1_800)
            return
        }
        speaker().speak(text, langCode)
    }

    /** 마지막 성공 번역(기억해 둔 번역 → 최근 기록)을 읽어줍니다. */
    private fun speakLatestTranslation() {
        val text = latestTranslationText()
        if (text.isNullOrBlank()) {
            showStatus(SpeechTextPolicy.EMPTY_MESSAGE, autoHideMs = 1_800)
            return
        }
        speakTranslation(text)
        showStatus(SpeechTextPolicy.READ_MESSAGE, autoHideMs = 1_400)
    }

    private fun latestTranslationText(): String? {
        val entry = recall.peek()
        when (entry?.kind) {
            TranslationRecall.Kind.BLOCKS -> {
                @Suppress("UNCHECKED_CAST")
                val blocks = entry.payload as? List<TranslatedBlock>
                val joined = blocks?.joinToString("\n") { it.translated }?.trim()
                if (!joined.isNullOrEmpty()) return joined
            }
            TranslationRecall.Kind.TEXT -> {
                val text = (entry.payload as? String)?.trim()
                if (!text.isNullOrEmpty()) return text
            }
            else -> {}
        }
        return history.newest()?.translated?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun persistMemo() {
        runCatching {
            videoPrefs().edit().putString(KEY_MEMO_BOOK, memoBook.encode()).apply()
        }
    }

    // ------------------------------------------------------ region picking

    private inner class RegionView(
        context: Context,
        private val watchMode: Boolean = false
    ) : View(context) {
        private var startX = 0f
        private var startY = 0f
        private var endX = 0f
        private var endY = 0f
        private var dragging = false
        private val selection = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0x1A2CB2F8
        }
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = FloatingUiSpec.COL_SKY
            style = Paint.Style.STROKE
            strokeWidth = dp(2.5f)
            pathEffect = DashPathEffect(floatArrayOf(dp(10f), dp(7f)), 0f)
        }
        private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
        }
        private val hintBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6121826.toInt() }
        private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = FloatingUiSpec.COL_TEXT
            textSize = dp(14f)
            isFakeBoldText = true
        }
        private val sizeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            textSize = dp(11f)
        }
        private val hintRect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(0x66081018)
            if (dragging) {
                val l = min(startX, endX)
                val t = min(startY, endY)
                val r = max(startX, endX)
                val b = max(startY, endY)
                val radius = dp(14f)
                canvas.drawRoundRect(l, t, r, b, radius, radius, selection)
                canvas.drawRoundRect(l, t, r, b, radius, radius, border)
                val h = dp(4f)
                canvas.drawCircle(l, t, h, handle)
                canvas.drawCircle(r, t, h, handle)
                canvas.drawCircle(l, b, h, handle)
                canvas.drawCircle(r, b, h, handle)
                // v1.36: 선택 영역 크기 배지
                val label = "${max(0, (r - l).toInt())} × ${max(0, (b - t).toInt())}"
                val pad = dp(8f)
                val tw = sizeText.measureText(label)
                val bh = dp(22f)
                val top = max(dp(8f), t - bh - dp(6f))
                hintRect.set(l, top, l + tw + pad * 2, top + bh)
                canvas.drawRoundRect(hintRect, bh / 2, bh / 2, hintBg)
                canvas.drawText(label, hintRect.left + pad, hintRect.centerY() + dp(4f), sizeText)
            } else {
                val text = if (watchMode) AutoRegionPolicy.REGION_HINT_WATCH else AutoRegionPolicy.REGION_HINT_PARTIAL
                val padX = dp(20f)
                val width = hint.measureText(text) + padX * 2
                val height = dp(44f)
                val left = (getWidth() - width) / 2f
                hintRect.set(left, dp(56f), left + width, dp(56f) + height)
                canvas.drawRoundRect(hintRect, height / 2, height / 2, hintBg)
                canvas.drawText(
                    text,
                    hintRect.left + padX,
                    hintRect.centerY() + dp(5f),
                    hint
                )
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x; startY = event.y
                    endX = event.x; endY = event.y
                    dragging = true
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    endX = event.x; endY = event.y
                    invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    endX = event.x; endY = event.y
                    val rect = Rect(
                        min(startX, endX).toInt(), min(startY, endY).toInt(),
                        max(startX, endX).toInt(), max(startY, endY).toInt()
                    )
                    // v1.33: 어두운 선택 막이 캡처 프레임에 섞이지 않도록 즉시 뗍니다.
                    removeOverlayImmediate(this)
                    regionView = null
                    if (event.action == MotionEvent.ACTION_UP &&
                        rect.width() > AutoRegionPolicy.MIN_DRAG_PX &&
                        rect.height() > AutoRegionPolicy.MIN_DRAG_PX
                    ) {
                        if (watchMode) {
                            onCustomRegionSelected(rect)
                        } else {
                            capture(rect, force = true)
                        }
                    }
                }
            }
            return true
        }
    }

    private fun selectRegion(watchMode: Boolean = false) {
        // v1.33: 이전 영역 선택 창이 남아 있으면 먼저 뗍니다.
        if (regionView != null) {
            removeOverlayImmediate(regionView)
            regionView = null
        }
        val view = RegionView(this, watchMode)
        regionView = view
        val size = physicalDisplaySize()
        val params = overlayParams(size.x, size.y, fullScreen = true)
        try {
            windowManager.addView(view, params)
            CaptureExclusion.applyWhenReady(view)
        } catch (_: RuntimeException) {
            regionView = null
        }
    }

    /**
     * v1.36: 드래그한 네모를 정규화 좌표로 저장하고 그 영역만 반복해서 자동 번역합니다.
     * (동영상 자동 번역과 같은 0.3초 변화 감지·Sticky OCR·세대 가드 파이프라인을 그대로 씁니다)
     */
    private fun onCustomRegionSelected(rect: Rect) {
        val screen = physicalDisplaySize()
        val fraction = AutoRegionPolicy.fromScreenRect(
            rect.left, rect.top, rect.right, rect.bottom, screen.x, screen.y
        )
        if (!fraction.isValid()) {
            showStatus("영역이 너무 작습니다 · 조금 더 크게 드래그해 주세요", autoHideMs = 2_000)
            return
        }
        customRegion = fraction
        videoPrefs().edit()
            .putString(AutoRegionPolicy.KEY_CUSTOM_REGION, AutoRegionPolicy.format(fraction))
            .putString(VideoModeSetting.KEY_VIDEO_AREA_V135, VideoAutoPolicy.AREA_CUSTOM)
            .apply()
        mainHandler.post {
            if (videoAuto) stopVideoMode(announce = false)
            startVideoMode(announce = true)
        }
    }

    // ------------------------------------------------------- capture setup

    private fun screenMetrics(): DisplayMetrics {
        val metrics = DisplayMetrics()
        val displayManager = getSystemService(DisplayManager::class.java)
        val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        if (display != null) {
            @Suppress("DEPRECATION")
            display.getRealMetrics(metrics)
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
        }
        if (metrics.widthPixels <= 0 || metrics.heightPixels <= 0) {
            metrics.widthPixels = resources.displayMetrics.widthPixels
            metrics.heightPixels = resources.displayMetrics.heightPixels
            metrics.densityDpi = resources.configuration.densityDpi
        }
        return metrics
    }

    /**
     * 상태바·내비게이션바·컷아웃까지 포함한 물리 화면 크기.
     * overlay-translator의 physicalDisplaySize처럼 WindowMetrics를 먼저 씁니다.
     */
    private fun physicalDisplaySize(): Point {
        if (Build.VERSION.SDK_INT >= 30) {
            val wm = getSystemService(WindowManager::class.java)
            val bounds = wm?.maximumWindowMetrics?.bounds
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return Point(bounds.width(), bounds.height())
            }
        }
        val metrics = screenMetrics()
        return Point(metrics.widthPixels, metrics.heightPixels)
    }

    private fun ensureDisplay(): ImageReader? {
        val metrics = screenMetrics()
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val density = if (metrics.densityDpi > 0) metrics.densityDpi else resources.configuration.densityDpi

        val existing = imageReader
        if (existing != null && virtualDisplay != null) {
            if (CaptureSessionPolicy.needsResize(
                    captureWidth, captureHeight, captureDensity, width, height, density
                )
            ) {
                // 화면을 돌렸거나 밀도가 바뀌었습니다. 가상 디스플레이를 새 크기로 바꿉니다.
                // 프레임 버퍼는 처음 만든 크기로 남으므로, 실제 이미지 크기가 화면
                // 크기와 다르면 handleFrame에서 화면 크기로 다시 늘려 맞춥니다.
                val newReader = runCatching {
                    ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
                }.getOrNull()
                if (newReader != null) {
                    val swapped = runCatching {
                        virtualDisplay?.resize(width, height, density)
                        virtualDisplay?.setSurface(newReader.surface)
                    }.isSuccess
                    if (swapped) {
                        runCatching { existing.setOnImageAvailableListener(null, null) }
                        runCatching { existing.close() }
                        imageReader = newReader
                        captureWidth = width
                        captureHeight = height
                        captureDensity = density
                        return newReader
                    } else {
                        runCatching { newReader.close() }
                    }
                }
                val resized = runCatching {
                    virtualDisplay?.resize(width, height, density)
                }.isSuccess
                if (resized) {
                    captureWidth = width
                    captureHeight = height
                    captureDensity = density
                }
            }
            return existing
        }

        val projection = ProjectionHolder.projection ?: return null
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        return try {
            virtualDisplay = projection.createVirtualDisplay(
                "screen-translate", width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface, null, mainHandler
            )
            imageReader = reader
            captureWidth = width
            captureHeight = height
            captureDensity = density
            reader
        } catch (e: Exception) {
            reader.close()
            // 일시적인 생성 실패로 세션을 지우지 않습니다(기존 코드는 여기서 projection 을 null 로 지워
            // 다음 번역 때 OS 권한을 다시 요구했습니다). 진짜 종료는 MediaProjection.Callback.onStop 이 받습니다.
            virtualDisplay = null
            captureWidth = 0
            captureHeight = 0
            captureDensity = 0
            null
        }
    }

    private fun releaseDisplay() {
        // 강제 리프레시용 창이 남아 있으면 디스플레이를 놓을 때 같이 정리합니다.
        releaseScreenRefresh()
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        runCatching { imageReader?.close() }
        imageReader = null
        captureWidth = 0
        captureHeight = 0
        captureDensity = 0
    }

    /**
     * 가린 뒤 도착한 프레임 한 장을 기다립니다 (v1.25 → v1.32).
     *
     * 예전에는 대기를 시작하면서 큐를 비워(drain) 정지 화면의 단 한 장을 버렸습니다.
     * v1.32는 `hideChromeForCapture()` 뒤 [FrameCapturePolicy.DEFAULT_SETTLE_MS] 만큼 기다렸다가
     * 큐에 남은 (오버레이가 찍힌) 옛 프레임을 모두 버리고, [requestScreenRefresh] 로 지금 화면의
     * 새 프레임 한 장을 강제로 만듭니다. 순서·횟수·제한 시간은 모두 [FrameCapturePolicy] 가 정합니다.
     */
    private inner class FrameWaiter(
        private val reader: ImageReader,
        private val freshReader: Boolean,
        private val hiddenAtNanos: Long,
        private val policy: FrameCapturePolicy = FrameCapturePolicy(),
        private val drainBeforeWait: Boolean = true,
        private val onFrame: (Image?) -> Unit
    ) {
        private val finished = AtomicBoolean(false)

        private val onImageAvailable =
            ImageReader.OnImageAvailableListener { grab() }

        /** v1.35: 지연 강제 리프레시(1×1 창). 재생 중 동영상에서는 프레임이 먼저 와 취소됩니다. */
        private val refreshRunnable = Runnable {
            if (!finished.get()) requestScreenRefresh()
        }

        private val onTimeout = Runnable {
            if (finished.get()) return@Runnable
            when (policy.onTimeout()) {
                FrameCapturePolicy.Action.REFRESH_AND_RETRY -> waitAgain(refresh = true)
                FrameCapturePolicy.Action.RETRY_LATER -> waitAgain(refresh = false)
                else -> finish(null)
            }
        }

        /**
         * v1.33: 대기를 조용히 끝냅니다. 콜백([onFrame])은 부르지 않습니다.
         * 회전·타임아웃·화면 공유 종료·새 캡처 시작 때 불러, 늦게 깨어난 대기가 새 요청의
         * ImageReader 리스너를 지우거나 엉뚱한 프레임을 넘기지 않게 합니다.
         */
        fun cancel() {
            if (!finished.compareAndSet(false, true)) return
            captureHandler.removeCallbacks(onTimeout)
            captureHandler.removeCallbacks(refreshRunnable)
            if (activeFrameWaiter === this || videoWaiter === this) {
                runCatching { reader.setOnImageAvailableListener(null, null) }
            }
            releaseScreenRefresh()
            if (activeFrameWaiter === this) activeFrameWaiter = null
            if (videoWaiter === this) videoWaiter = null
        }

        fun start() {
            captureHandler.post {
                if (finished.get()) return@post
                runCatching { reader.setOnImageAvailableListener(onImageAvailable, captureHandler) }
                // v1.32: 가린 뒤 SETTLE 시간 동안 큐에 남아 있던 프레임(오버레이가 찍힌 것 포함)을
                // 모두 버립니다. 그런 다음 강제 리프레시로 지금 화면의 새 프레임 한 장을 만듭니다.
                // (v1.25의 "가린 뒤 큐를 비우면 정지 화면의 한 장을 잃는다" 문제는 바로 이어서
                //  requestScreenRefresh 를 요청하므로 해결됩니다.)
                if (drainBeforeWait) {
                    drainReader()
                    if (finished.get()) return@post
                    waitAgain(refresh = true)
                } else {
                    // 가리기 전에 drainReader()를 마쳤으므로 대기 중 쌓인 깨끗한 프레임을 즉시 꺼냅니다.
                    // (기존처럼 리스너만 걸고 기다리면 maxImages가 차서 새 콜백이 안 와 타임아웃·고착됨)
                    if (finished.get()) return@post
                    grab()
                }
            }
        }

        /** 한 장 꺼내 봅니다. 쓸 수 있는 프레임이면 바로 끝내고, 아니면 다시 기다립니다. */
        private fun grab() {
            if (finished.get()) return
            val attempt = runCatching { reader.acquireLatestImage() }
            if (attempt.isFailure) {
                // maxImages 초과·닫힌 버퍼 등: 짧게 쉬었다 한 번 더 잡습니다.
                when (policy.onAcquireError()) {
                    FrameCapturePolicy.Action.RETRY_LATER -> captureHandler.postDelayed(
                        { grab() }, policy.acquireRetryDelayMs()
                    )
                    FrameCapturePolicy.Action.REFRESH_AND_RETRY -> waitAgain(refresh = true)
                    else -> finish(null)
                }
                return
            }
            val image = attempt.getOrNull()
            if (image == null) {
                waitAgain(refresh = policy.waits == 0)
                return
            }
            // v1.26: 회전·분할 화면 직후에는 화면 크기와 다른 옛 프레임이 한두 장 들어옵니다.
            // 그 프레임을 쓰면 번역 카드가 원문과 어긋나므로, 남은 시도가 있으면 버리고 다시 기다립니다.
            if (FrameSizePolicy.mismatch(image.width, image.height, captureWidth, captureHeight) &&
                policy.attemptsLeft() > 0
            ) {
                image.close()
                waitAgain(refresh = true)
                return
            }
            policy.onAcquireSuccess()
            when (policy.onFrame(image.timestamp, hiddenAtNanos)) {
                FrameCapturePolicy.Action.USE_FRAME -> finish(image)
                FrameCapturePolicy.Action.REFRESH_AND_RETRY -> {
                    image.close()
                    waitAgain(refresh = true)
                }
                FrameCapturePolicy.Action.RETRY_LATER -> {
                    image.close()
                    captureHandler.postDelayed({ grab() }, policy.acquireRetryDelayMs())
                }
                FrameCapturePolicy.Action.GIVE_UP -> {
                    image.close()
                    finish(null)
                }
            }
        }

        /** 다음 대기를 겁니다. [refresh] 면 그 사이 강제로 한 프레임을 만들게 합니다. */
        private fun waitAgain(refresh: Boolean) {
            if (finished.get()) return
            captureHandler.removeCallbacks(onTimeout)
            if (refresh) {
                captureHandler.removeCallbacks(refreshRunnable)
                if (policy.refreshDelayMs() <= 0L) {
                    requestScreenRefresh()
                } else {
                    captureHandler.postDelayed(refreshRunnable, policy.refreshDelayMs())
                }
            }
            policy.onWaitStarted()
            captureHandler.postDelayed(onTimeout, policy.timeoutMs(freshReader))
        }

        private fun finish(image: Image?) {
            if (!finished.compareAndSet(false, true)) {
                image?.close()
                return
            }
            val isCurrent = activeFrameWaiter === this || videoWaiter === this
            if (activeFrameWaiter === this) activeFrameWaiter = null
            if (videoWaiter === this) videoWaiter = null
            captureHandler.removeCallbacks(onTimeout)
            captureHandler.removeCallbacks(refreshRunnable)
            if (isCurrent) runCatching { reader.setOnImageAvailableListener(null, null) }
            releaseScreenRefresh()
            onFrame(image)
        }
    }

    /**
     * 가리기 직전, 큐에 남은(우리 오버레이가 찍힌) 옛 프레임을 버립니다.
     * v1.25 부터는 이 한 번만 비웁니다 — 가린 뒤에 비우면 정지 화면의 유일한 새 프레임을 잃습니다.
     */
    private fun drainReader() {
        val reader = imageReader ?: return
        while (true) {
            val old = runCatching { reader.acquireLatestImage() }.getOrNull() ?: break
            runCatching { old.close() }
        }
    }

    /**
     * 정지 화면에서 합성기가 새 프레임을 보내지 않을 때, 1×1 투명 창을 붙여 한 프레임을 만듭니다.
     * 창을 붙이는 일은 메인 스레드에서만 되므로 넘겨서 실행합니다.
     */
    private fun requestScreenRefresh() {
        mainHandler.post {
            if (exiting || !::windowManager.isInitialized) return@post
            releaseScreenRefresh()
            val view = View(this)
            val params = overlayParams(1, 1, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
                alpha = 0.01f
            }
            runCatching { windowManager.addView(view, params) }.onSuccess { refreshView = view }
        }
    }

    /** 강제 리프레시용 창을 뗍니다(어느 스레드에서 불러도 됩니다). */
    private fun releaseScreenRefresh() {
        val view = refreshView ?: return
        refreshView = null
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (::windowManager.isInitialized) runCatching { windowManager.removeView(view) }
        } else {
            mainHandler.post {
                if (::windowManager.isInitialized) runCatching { windowManager.removeView(view) }
            }
        }
    }

    /**
     * v1.35: 자막 영역([topRow]부터 [rows]줄)에서 드물게 픽셀을 표본해 밝기(0~255) 배열로 돌려줍니다.
     * [SubtitleChangePolicy.SAMPLE_COLS]×[SAMPLE_ROWS] 격자 한 점씩만 읽어 비트맵 복사·OCR 없이
     * 1ms 안에 화면이 바뀌었는지 보는 용도입니다. Buffer 위치는 건드리지 않는 절대 읽기를 씁니다.
     */
    private fun sampleLuminance(
        image: Image,
        topRow: Int,
        rows: Int,
        leftColumn: Int = 0,
        columnsWidth: Int = image.width
    ): IntArray {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val width = image.width
        val height = image.height
        val cols = SubtitleChangePolicy.SAMPLE_COLS
        val gridRows = SubtitleChangePolicy.SAMPLE_ROWS
        val out = IntArray(cols * gridRows)
        val safeTop = topRow.coerceIn(0, (height - 1).coerceAtLeast(0))
        val safeRows = rows.coerceIn(1, height - safeTop)
        // v1.36: 지정 영역이면 가로로도 [leftColumn]부터 [columnsWidth] 안에서 표본을 뽑습니다.
        val safeLeft = leftColumn.coerceIn(0, (width - 1).coerceAtLeast(0))
        val safeWidth = columnsWidth.coerceIn(1, (width - safeLeft).coerceAtLeast(1))
        for (gy in 0 until gridRows) {
            // 표본이 자막 영역 안쪽에 고르게 놓이도록 각 칸의 가운데에서 읽습니다.
            val y = safeTop + (((gy * 2 + 1) * safeRows) / (gridRows * 2)).coerceIn(0, safeRows - 1)
            val rowOffset = y * rowStride
            for (gx in 0 until cols) {
                val x = safeLeft + ((((gx * 2 + 1) * safeWidth) / (cols * 2))
                    .coerceIn(0, safeWidth - 1))
                val index = rowOffset + x * pixelStride
                if (index < 0 || index + 2 >= buffer.limit()) continue
                val r = buffer.get(index).toInt() and 0xFF
                val g = buffer.get(index + 1).toInt() and 0xFF
                val b = buffer.get(index + 2).toInt() and 0xFF
                out[gy * cols + gx] = (r * 299 + g * 587 + b * 114) / 1000
            }
        }
        return out
    }

    /**
     * v1.37: Image.Plane[0] 바이트 버퍼에서 직접 [FrameMotionPolicy] 의 3×6 그리드 밝기
     * 시그니처를 읽습니다. Buffer 위치는 건드리지 않는 절대 읽기입니다.
     */
    private fun frameMotionSignature(
        image: Image,
        topRow: Int,
        rows: Int,
        leftColumn: Int,
        columnsWidth: Int
    ): IntArray? {
        val plane = image.planes.firstOrNull() ?: return null
        return FrameMotionPolicy.signatureFromPlane(
            buffer = plane.buffer,
            width = image.width,
            height = image.height,
            rowStride = plane.rowStride,
            pixelStride = plane.pixelStride,
            top = topRow,
            rows = rows,
            left = leftColumn,
            columnsWidth = columnsWidth
        )
    }

    /**
     * v1.35: 프레임의 [topRow]부터 [rowCount]줄만 비트맵으로 복사합니다.
     * 자막 영역만 읽을 때 전체 화면(약 10MB)을 복사하지 않아 할당·복사 시간을 줄입니다.
     */
    private fun imageToBitmap(image: Image, topRow: Int = 0, rowCount: Int = image.height): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val width = image.width
        val height = image.height
        val startRow = topRow.coerceIn(0, (height - 1).coerceAtLeast(0))
        val rows = rowCount.coerceIn(1, height - startRow)
        val rowBytes = width * 4
        val bitmap = Bitmap.createBitmap(width, rows, Bitmap.Config.ARGB_8888)
        // 마지막 줄 뒤에 rowPadding이 없거나 pixelStride가 4가 아닌 기기에서도 Buffer 오류 없이 줄 단위로 복사합니다.
        val limit = buffer.limit()
        val copyRowBytes = width * pixelStride
        if (pixelStride == 4 && startRow == 0 && rowStride == rowBytes && limit >= rows * rowBytes) {
            buffer.rewind()
            bitmap.copyPixelsFromBuffer(buffer)
            return bitmap
        }
        val packed = java.nio.ByteBuffer.allocateDirect(rows * rowBytes)
        val rowTemp = ByteArray(copyRowBytes)
        val argbRow = ByteArray(rowBytes)
        for (r in 0 until rows) {
            val srcOffset = (startRow + r) * rowStride
            if (srcOffset >= limit) break
            val available = (limit - srcOffset).coerceAtMost(copyRowBytes)
            buffer.position(srcOffset)
            buffer.get(rowTemp, 0, available)
            if (available < copyRowBytes) rowTemp.fill(0, available, copyRowBytes)
            if (pixelStride == 4) {
                packed.put(rowTemp, 0, rowBytes)
            } else {
                var di = 0
                for (x in 0 until width) {
                    val si = x * pixelStride
                    argbRow[di++] = if (si < rowTemp.size) rowTemp[si] else 0
                    argbRow[di++] = if (si + 1 < rowTemp.size) rowTemp[si + 1] else 0
                    argbRow[di++] = if (si + 2 < rowTemp.size) rowTemp[si + 2] else 0
                    argbRow[di++] = if (pixelStride > 3 && si + 3 < rowTemp.size) rowTemp[si + 3] else 0xFF.toByte()
                }
                packed.put(argbRow, 0, rowBytes)
            }
        }
        packed.flip()
        bitmap.copyPixelsFromBuffer(packed)
        return bitmap
    }

    /**
     * v1.36: 프레임의 네모 영역([left], [top], [width], [height])만 비트맵으로 복사합니다.
     * 먼저 해당 세로 띠를 [imageToBitmap]으로 복사한 뒤 가로를 잘라냅니다(지정 영역 자동 번역용).
     * 원본 띠 비트맵은 즉시 recycle 합니다.
     */
    private fun imageToBitmapRegion(
        image: Image,
        left: Int,
        top: Int,
        width: Int,
        height: Int
    ): Bitmap {
        val safeLeft = left.coerceIn(0, (image.width - 1).coerceAtLeast(0))
        val safeTop = top.coerceIn(0, (image.height - 1).coerceAtLeast(0))
        val safeWidth = width.coerceIn(1, (image.width - safeLeft).coerceAtLeast(1))
        val safeHeight = height.coerceIn(1, (image.height - safeTop).coerceAtLeast(1))
        val band = imageToBitmap(image, safeTop, safeHeight)
        if (safeLeft == 0 && safeWidth >= band.width) return band
        val cropWidth = safeWidth.coerceAtMost((band.width - safeLeft).coerceAtLeast(1))
        val cropped = Bitmap.createBitmap(band, safeLeft, 0, cropWidth, band.height)
        if (cropped !== band) runCatching { band.recycle() }
        return cropped
    }

    // ------------------------------------------------------------- capture

    private fun capture(region: Rect?, force: Boolean = true, rememberRegion: Boolean = true) {
        if (capturing) {
            // v1.26: 조용히 무시하지 않고 지금 무엇이 진행 중인지 알려 줍니다.
            showStatus("번역 중입니다 · 끝난 뒤 다시 눌러 주세요", autoHideMs = 1_600)
            return
        }
        if (ProjectionHolder.projection == null) {
            requestProjectionFromUser()
            return
        }
        // v1.33: 요청이 실제로 받아들여진 뒤에만 blockMode 를 소비합니다.
        // (번역 중이라 무시된 '원문 위치에 표시' 요청이 blockMode 를 잃어버리던 문제 수정)
        val blockRequest = blockMode
        blockMode = false
        // v1.26: 새 요청 토큰. 이전 요청의 늦은 콜백은 이 토큰이 아니면 무시됩니다.
        val token = gate.begin()
        // v1.34: 동영상 자동 번역 중이면 진행 중인 프레임 대기를 비켜 줍니다.
        interruptVideoCycle()
        hideHistoryPanel()
        capturing = true
        armCaptureWatchdog()
        floatButton?.state = FloatingUiSpec.BubbleState.WORKING
        if (rememberRegion) lastRegion = region
        val config = TranslationConfigStore.load(
            getSharedPreferences(TranslationConfigStore.PREFS, MODE_PRIVATE)
        )
        ProjectionHolder.config = config
        // v1.25: 움직임 감시가 같은 ImageReader 를 동시에 잡으면 acquire 가 부딪힙니다
        // (maxImages 초과·엉뚱한 프레임 소비). 캡처 전에 반드시 멈춥니다.
        stopMotionWatch()
        // v1.25: 큐 비우기(→ 가리기) 순서를 지키려고 캡처 스레드에서 비운 뒤 메인에서 가립니다.
        captureHandler.post {
            // v1.33: 이전 요청의 프레임 대기가 남아 있으면 먼저 취소합니다.
            // 그대로 두면 늦게 깨어나 새 대기의 ImageReader 리스너를 지워 버립니다.
            cancelActiveFrameWaiter()
            drainReader()
            mainHandler.post {
                if (!gate.isCurrent(token) || !capturing) return@post
                hideChromeForCapture()
                // v1.32: 가린 시각은 hideChromeForCapture() 가 **끝난 뒤**에 기록합니다.
                // 예전에는 가리기 전에 기록해서, 그 사이(removeView 가 아직 반영되기 전)에
                // 합성된 오버레이 포함 프레임도 "가린 뒤 프레임"으로 통과했습니다.
                val hiddenAtNanos = System.nanoTime()
                mainHandler.postDelayed({
                    if (!gate.isCurrent(token) || !capturing) return@postDelayed
                    val hadReader = imageReader != null
                    val reader = ensureDisplay()
                    if (reader == null) {
                        finishCapture(token)
                        restoreChromeAfterCapture()
                        if (ProjectionHolder.projection == null) {
                            requestProjectionFromUser()
                        } else {
                            showResult("화면 캡처를 시작하지 못했습니다. 다시 시도해 주세요.")
                        }
                        return@postDelayed
                    }
                    val waiter = FrameWaiter(
                        reader, freshReader = !hadReader, hiddenAtNanos = hiddenAtNanos
                    ) { image ->
                        handleFrame(image, region, config, blockRequest, force, token)
                    }
                    activeFrameWaiter = waiter
                    waiter.start()
                }, FrameCapturePolicy.DEFAULT_SETTLE_MS)
            }
        }
    }

    /**
     * v1.26: 캡처 하나에 걸어 두는 시간 감시.
     * 네트워크가 응답 없이 끊기거나 OCR 콜백이 오지 않아도 '번역 중'으로 굳지 않게 합니다.
     */
    private fun armCaptureWatchdog() {
        mainHandler.removeCallbacks(captureTimeoutRunnable)
        mainHandler.postDelayed(
            captureTimeoutRunnable,
            CaptureWatchdogPolicy.timeoutFor(ProjectionHolder.config.engine)
        )
    }

    private fun onCaptureTimeout() {
        if (!capturing) return
        gate.cancel()
        capturing = false
        cancelActiveFrameWaiter()
        restoreChromeAfterCapture()
        updateBubbleState()
        showStatus("번역이 응답하지 않아 취소했습니다 · 다시 시도해 주세요", autoHideMs = 2_600)
    }

    /** v1.33: 진행 중인 프레임 대기를 조용히 취소합니다(늦은 콜백이 화면을 건드리지 않게). */
    private fun cancelActiveFrameWaiter() {
        val waiter = activeFrameWaiter
        activeFrameWaiter = null
        waiter?.cancel()
    }

    /**
     * v1.33: 메뉴의 '번역 상자 지우기' — 번역 도중이면 진행 중인 요청까지 취소해,
     * 늦게 도착한 번역 콜백이 지운 상자를 다시 띄우지 않게 합니다.
     */
    private fun cancelActiveCaptureAndClear() {
        // v1.33: 캡처 중이 아니어도 마지막 결과를 메인으로 넘기던 콜백까지 무효화합니다.
        gate.cancel()
        if (capturing) {
            capturing = false
            mainHandler.removeCallbacks(captureTimeoutRunnable)
            cancelActiveFrameWaiter()
            restoreChromeAfterCapture()
        }
        clearBlocks()
        resetCaptureCache()
        updateBubbleState()
    }

    /**
     * v1.26: 번역 한 건의 끝. 토큰이 최신일 때만 '번역 중' 상태를 풉니다.
     * (늦게 끝난 예전 요청이 새 요청의 상태를 건드리지 않게)
     */
    private fun finishCapture(token: Long) {
        if (!gate.isCurrent(token)) return
        capturing = false
        mainHandler.removeCallbacks(captureTimeoutRunnable)
        mainHandler.post { updateBubbleState() }
    }

    private fun handleFrame(
        image: Image?,
        region: Rect?,
        config: TranslationConfig,
        blockRequest: Boolean,
        force: Boolean,
        token: Long
    ) {
        // v1.26: 취소된(더 새로운 요청이 있거나 화면이 바뀐) 캡처의 늦은 프레임은 버립니다.
        if (!gate.isCurrent(token)) {
            runCatching { image?.close() }
            return
        }
        if (image == null) {
            finishCapture(token)
            mainHandler.post {
                if (!gate.isCurrent(token)) return@post
                restoreChromeAfterCapture()
                // v1.25: 여러 번 시도해도 프레임을 못 얻었을 때 바로 에러로 끝내지 않고,
                // 기억해 둔 직전 번역이라도 보여 줍니다(왜 그런지도 함께 알립니다).
                if (recall.isAvailable) {
                    showStatus("화면을 읽지 못해 방금 번역을 다시 표시합니다", autoHideMs = 2_600)
                    showLastTranslation()
                } else {
                    showResult("캡처에 실패했습니다. 화면을 살짝 건드린 뒤 다시 시도해 주세요.")
                }
            }
            return
        }
        var bitmap = runCatching { imageToBitmap(image) }.getOrNull()
        if (bitmap == null) {
            // 버퍼를 되감아 한 번 더 시도합니다(일시적인 변환 실패 대비).
            bitmap = runCatching { imageToBitmap(image) }.getOrNull()
        }
        val frameWidth = image.width
        val frameHeight = image.height
        // v1.26: 버퍼는 어떤 경우에도 닫습니다(안 닫으면 maxImages 가 차서 다음 캡처가 실패).
        runCatching { image.close() }
        mainHandler.post { restoreChromeAfterCapture() }
        if (bitmap == null) {
            finishCapture(token)
            mainHandler.post {
                if (gate.isCurrent(token)) {
                    showResult("캡처에 실패했습니다. 화면을 살짝 건드린 뒤 다시 시도해 주세요.")
                }
            }
            return
        }
        // 버퍼가 화면과 다른 크기로 남아 있으면(회전 직후) 화면 크기로 맞춥니다.
        val scaled = if (captureWidth > 0 && captureHeight > 0 &&
            FrameSizePolicy.mismatch(frameWidth, frameHeight, captureWidth, captureHeight)
        ) {
            val resized = runCatching {
                Bitmap.createScaledBitmap(bitmap, captureWidth, captureHeight, true)
            }.getOrNull()
            if (resized != null && resized !== bitmap) {
                runCatching { bitmap.recycle() }
                resized
            } else {
                bitmap
            }
        } else {
            bitmap
        }
        processCapture(scaled, region, config, blockRequest, force, token)
    }

    private fun hideChromeForCapture() {
        floatButton?.visibility = View.INVISIBLE
        removeOverlayImmediate(resultView)
        resultView = null
        clearBlocks()
        // v1.32: 이전 화면의 번역 캐시는 새 화면에 재사용하지 않습니다.
        resetCaptureCache()
        hideStatus()
        removeMenu()
        hideHistoryPanel()
        hideMemoPanel()
        // 강제 리프레시용 창이 남아 있으면 같이 정리합니다(캡처 프레임에 섞이지 않게).
        releaseScreenRefresh()
    }

    /** v1.32: 캡처가 화면을 바꿀 때 이전 화면의 지문·결과 캐시를 모두 비웁니다. */
    private fun resetCaptureCache() {
        lastFingerprint = 0L
        hasFingerprint = false
        cachedRegion = null
        cachedBlockMode = false
        cachedBlocks = null
        cachedText = null
    }

    private fun restoreChromeAfterCapture() {
        floatButton?.visibility = View.VISIBLE
    }

    // --------------------------------------------------- display changes (v1.26)

    /**
     * v1.26: 화면 회전·분할 화면·키보드로 화면 크기가 바뀌는 것을 감시합니다.
     * 크기가 바뀌면 떠 있던 번역 상자가 화면 밖으로 밀리거나 원문과 어긋나므로,
     * 상자를 지우고 다시 번역하도록 안내하고, 진행 중이던 요청은 취소합니다.
     * 플로팅 버튼은 새 화면 안으로 다시 자리를 잡습니다.
     */
    private fun registerDisplayListener() {
        if (displayListener != null) return
        val manager = getSystemService(DisplayManager::class.java) ?: return
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}

            override fun onDisplayRemoved(displayId: Int) {}

            override fun onDisplayChanged(displayId: Int) {
                if (displayId != Display.DEFAULT_DISPLAY) return
                mainHandler.post { onScreenGeometryChanged() }
            }
        }
        runCatching {
            manager.registerDisplayListener(listener, mainHandler)
            displayListener = listener
        }
    }

    private fun unregisterDisplayListener() {
        val listener = displayListener ?: return
        displayListener = null
        runCatching {
            getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(listener)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onScreenGeometryChanged()
    }

    private fun onScreenGeometryChanged() {
        if (exiting) return
        val size = physicalDisplaySize()
        val changed = size.x != lastGeometryWidth || size.y != lastGeometryHeight
        lastGeometryWidth = size.x
        lastGeometryHeight = size.y
        clampBubbleIntoBounds()
        if (!changed) return
        // 크기가 바뀌었으니 진행 중인 요청은 버립니다(엉뚱한 좌표로 그려지지 않게).
        gate.cancel()
        cancelActiveFrameWaiter()
        // v1.33: 회전 뒤 옛 크기·좌표의 메뉴·영역 선택 창이 남지 않게 닫습니다.
        removeMenu()
        if (regionView != null) {
            removeOverlayImmediate(regionView)
            regionView = null
        }
        if (capturing) {
            capturing = false
            mainHandler.removeCallbacks(captureTimeoutRunnable)
            restoreChromeAfterCapture()
            updateBubbleState()
        }
        if (blockWindows.isNotEmpty() || accessibilityOverlayView != null) {
            clearBlocks()
            resetCaptureCache()
            hideHistoryPanel()
            showStatus("화면 크기가 바뀌어 번역 상자를 지웠습니다 · 다시 번역해 주세요", autoHideMs = 2_400)
        }
    }

    /** 화면 밖으로 밀린 플로팅 버튼을 새 화면 안으로 되돌립니다. */
    private fun clampBubbleIntoBounds() {
        val bubble = floatButton ?: return
        val params = bubbleParams ?: return
        cancelBubbleAnimator()
        val sizePx = dpInt(FloatingUiSpec.BUBBLE_SIZE_DP.toFloat())
        val marginPx = dpInt(FloatingUiSpec.BUBBLE_MARGIN_DP.toFloat())
        val screen = physicalDisplaySize()
        // v1.36: 접힘 상태와 가장자리를 유지한 채 새 화면 안으로 다시 배치합니다.
        val moved = if (bubbleCollapsed) {
            BubbleDockPolicy.collapsePosition(
                bubbleEdge, params.y,
                dpInt(BubbleDockPolicy.COLLAPSED_WIDTH_DP.toFloat()),
                dpInt(BubbleDockPolicy.COLLAPSED_HEIGHT_DP.toFloat()),
                screen.x, screen.y, marginPx
            )
        } else {
            BubbleDockPolicy.dockPosition(
                bubbleEdge, params.y, sizePx, sizePx, screen.x, screen.y, marginPx
            )
        }
        if (moved.x == params.x && moved.y == params.y) return
        params.x = moved.x
        params.y = moved.y
        runCatching { windowManager.updateViewLayout(bubble, params) }
    }

    private fun processCapture(
        full: Bitmap,
        requestedRegion: Rect?,
        config: TranslationConfig,
        blockRequest: Boolean,
        force: Boolean,
        token: Long
    ) {
        if (!gate.isCurrent(token)) {
            runCatching { full.recycle() }
            return
        }
        stopMotionWatch()
        if (blockRequest) {
            // 오버레이를 그리기 전 실제 화면(캡처 프레임)을 기준 표본으로 저장해 둡니다.
            blockAnchorGrid = ScreenMotionPolicy.sampleBitmap(full)
        } else {
            blockAnchorGrid = null
        }
        val partialPref = getSharedPreferences(TranslationConfigStore.PREFS, MODE_PRIVATE)
            .getBoolean("partial", false)
        val region = requestedRegion ?: if (partialPref) centerRegion(full.width, full.height) else null
        // v1.41: 요청 영역이 있으면 전체 화면 설정·부분 번역 설정과 무관하게 이 영역만 씁니다.
        // OCR 블록도 이 상자 안에 엄격히 들어온 것만 남기기 위한 범위입니다.
        val regionScope = if (region != null) {
            val l = region.left.coerceIn(0, full.width - 1)
            val t = region.top.coerceIn(0, full.height - 1)
            val w = region.width().coerceIn(1, full.width - l)
            val h = region.height().coerceIn(1, full.height - t)
            VideoAutoPolicy.Box(l, t, l + w, t + h)
        } else null

        val target = if (region == null) {
            full
        } else {
            val left = region.left.coerceIn(0, full.width - 1)
            val top = region.top.coerceIn(0, full.height - 1)
            val width = region.width().coerceIn(1, full.width - left)
            val height = region.height().coerceIn(1, full.height - top)
            val cropped = Bitmap.createBitmap(full, left, top, width, height)
            if (cropped !== full) runCatching { full.recycle() }
            cropped
        }
        // v1.41: 클램프한 실제 자르기 영역의 왼쪽/위를 써야 화면 밖 좌표가 섞여도 오프셋이 어긋나지 않습니다.
        val offsetX = regionScope?.left ?: 0
        val offsetY = regionScope?.top ?: 0

        val fingerprint = fingerprintOf(target)
        val sameScreen = hasFingerprint && FrameFingerprint.isSameScreen(fingerprint, lastFingerprint)
        if (FrameCapturePolicy.canReuseCachedResult(
                force = force,
                hasFingerprint = hasFingerprint,
                sameBlockMode = blockRequest == cachedBlockMode,
                sameRegion = sameRegion(region, cachedRegion),
                sameScreen = sameScreen
            )
        ) {
            runCatching { target.recycle() }
            finishCapture(token)
            mainHandler.post { if (gate.isCurrent(token)) showCachedResult() }
            return
        }
        lastFingerprint = fingerprint
        hasFingerprint = true
        cachedRegion = region?.let { Rect(it) }
        cachedBlockMode = blockRequest
        cachedBlocks = null
        cachedText = null

        if (blockRequest) {
            mainHandler.post { if (gate.isCurrent(token)) showStatus("인식 중...") }
            Translator.recognizeLines(target, config.sourceLang, config.targetLang) { lines, ocrMs ->
                // v1.27: 화면 맞춤 모드면 비트맵을 버리기 전에 블록별 배경·글자색을 샘플링합니다.
                val styledLines = if (
                    OverlayStyleModes.isAdaptive(config.overlayStyle) && lines.isNotEmpty()
                ) {
                    AdaptiveOverlayAnalyzer.attachStyles(target, lines)
                } else {
                    lines
                }
                runCatching { target.recycle() }
                if (!gate.isCurrent(token)) return@recognizeLines
                if (styledLines.isEmpty()) {
                    finishCapture(token)
                    mainHandler.post {
                        if (gate.isCurrent(token)) showResult(TranslateOutcome.blocksMessage(0, 0))
                    }
                    return@recognizeLines
                }
                val shifted = if (offsetX == 0 && offsetY == 0) {
                    styledLines
                } else {
                    styledLines.map { line ->
                        RawLine(
                            line.text,
                            Rect(
                                line.rect.left + offsetX,
                                line.rect.top + offsetY,
                                line.rect.right + offsetX,
                                line.rect.bottom + offsetY
                            ),
                            line.style,
                            line.sourceRects.map { source ->
                                Rect(
                                    source.left + offsetX,
                                    source.top + offsetY,
                                    source.right + offsetX,
                                    source.bottom + offsetY
                                )
                            }
                        )
                    }
                }
                val scoped = if (regionScope != null) {
                    shifted.filter { line ->
                        AutoRegionPolicy.isStrictlyInside(
                            line.rect.left, line.rect.top, line.rect.right, line.rect.bottom, regionScope
                        )
                    }
                } else {
                    shifted
                }
                Translator.translateBlocks(
                    scoped,
                    config,
                    onUpdate = { blocks, _ ->
                        if (blocks.isNotEmpty() && gate.isCurrent(token)) {
                            // v1.33: 블록 갱신은 메인 스레드에서만 다룹니다(pendingBlockRender/queued 경쟁 제거).
                            mainHandler.post {
                                if (gate.isCurrent(token)) scheduleBlocks(blocks)
                            }
                        }
                    },
                    onDone = { blocks, failures, translateMs ->
                        // v1.26: 이미 새 요청·화면 변경으로 취소된 캡처라면 화면을 건드리지 않습니다.
                        if (!gate.isCurrent(token)) return@translateBlocks
                        cachedBlocks = blocks
                        finishCapture(token)
                        mainHandler.post {
                            if (!gate.isCurrent(token)) return@post
                            // v1.33: 대기 중인 debounce 렌더를 정리하고, 기록·최근 번역 갱신도
                            // 번역 워커가 아니라 메인 스레드에서 합니다(TranslationHistory/Recall 경쟁 방지).
                            mainHandler.removeCallbacks(blockRenderRunnable)
                            blockRenderQueued = false
                            pendingBlockRender = null
                            if (blocks.isNotEmpty()) {
                                // v1.24: 지워지거나 닫혀도 바로 다시 볼 수 있게 마지막 성공 번역을 기억합니다.
                                recall.recordBlocks(blocks, blocks.size, SystemClock.uptimeMillis())
                                // v1.26: 최근 번역 기록에도 쌓아 두고, 캐시를 디스크에 남깁니다.
                                history.addBlocks(blocks, SystemClock.uptimeMillis())
                                persistCache()
                            }
                            if (blocks.isEmpty()) {
                                val message = TranslateOutcome.blocksMessage(0, failures)
                                showResult(message)
                                if (recall.isAvailable) {
                                    showStatus("방금 번역은 버블 길게 누르기로 다시 볼 수 있습니다", autoHideMs = 2_400)
                                }
                            } else {
                                showBlocks(blocks)
                                val note = TranslateOutcome.partialNote(failures, scoped.size)
                                val line = statusText(ocrMs, translateMs, blocks.size, failures)
                                showStatus(
                                    if (note.isEmpty()) line else "$line · $note",
                                    autoHideMs = 2_500
                                )
                                armMotionWatch()
                                // v1.36: 자동 읽기 설정이면 번역이 끝난 뒤 읽어줍니다(동영상 자동 모드는 제외).
                                if (AppearanceStore.load(videoPrefs()).autoSpeak && !videoAuto) {
                                    speakTranslation(blocks.joinToString("\n") { it.translated }, config.targetLang)
                                }
                            }
                        }
                    }
                )
            }
        } else {
            mainHandler.post { if (gate.isCurrent(token)) showStatus("인식 중...") }
            Translator.recognizeText(target, config.sourceLang, config.targetLang) { text, ocrMs ->
                runCatching { target.recycle() }
                if (!gate.isCurrent(token)) return@recognizeText
                if (text.isBlank()) {
                    finishCapture(token)
                    mainHandler.post {
                        if (gate.isCurrent(token)) showResult(TranslateOutcome.textMessage("", ""))
                    }
                    return@recognizeText
                }
                Translator.translateText(text, config) { translated, translateMs ->
                    if (!gate.isCurrent(token)) return@translateText
                    cachedText = translated
                    finishCapture(token)
                    mainHandler.post {
                        if (!gate.isCurrent(token)) return@post
                        // v1.33: 기록·최근 번역·캐시 갱신을 메인 스레드에서 합니다.
                        if (translated.isNotBlank()) {
                            recall.recordText(translated, SystemClock.uptimeMillis())
                            history.addText(translated, text, SystemClock.uptimeMillis())
                            persistCache()
                        }
                        showResult(
                            translated,
                            statusText(ocrMs, translateMs, 0, 0),
                            original = text
                        )
                        // v1.36: 자동 읽기 설정이면 번역이 끝난 뒤 읽어줍니다.
                        if (AppearanceStore.load(videoPrefs()).autoSpeak && !videoAuto) {
                            speakTranslation(translated, config.targetLang)
                        }
                    }
                }
            }
        }
    }

    private fun statusText(ocrMs: Long, translateMs: Long, blocks: Int, failures: Int): String {
        val builder = StringBuilder()
        builder.append("인식 ").append(seconds(ocrMs))
        builder.append(" · 번역 ").append(seconds(translateMs))
        if (blocks > 0) builder.append(" · ").append(blocks).append("줄")
        if (failures > 0) builder.append(" · 실패 ").append(failures)
        return builder.toString()
    }

    private fun seconds(ms: Long): String = String.format("%.1f초", ms / 1000.0)

    private fun centerRegion(width: Int, height: Int): Rect =
        Rect(width / 5, height / 4, width / 5 + width * 3 / 5, height / 4 + height / 2)

    private fun sameRegion(a: Rect?, b: Rect?): Boolean {
        if (a == null && b == null) return true
        if (a == null || b == null) return false
        return a.left == b.left && a.top == b.top && a.right == b.right && a.bottom == b.bottom
    }

    private fun fingerprintOf(bitmap: Bitmap): Long {
        val width = FrameFingerprint.GRID_WIDTH
        val height = FrameFingerprint.GRID_HEIGHT
        val small = Bitmap.createScaledBitmap(bitmap, width, height, false)
        val pixels = IntArray(width * height)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        if (small !== bitmap) small.recycle()
        return FrameFingerprint.hash(pixels, width, height)
    }

    private fun showCachedResult() {
        val blocks = cachedBlocks
        val text = cachedText
        if (cachedBlockMode && blocks != null && blocks.isNotEmpty()) {
            showBlocks(blocks)
            showStatus("같은 화면 · 캐시에서 표시", autoHideMs = 2_000)
            armMotionWatch()
        } else if (!cachedBlockMode && text != null) {
            showResult(text, "같은 화면 · 캐시에서 표시")
        } else {
            showResult("같은 화면이지만 저장된 결과가 없습니다. 플로팅 버튼에서 다시 시도해 주세요.")
        }
    }

    // ------------------------------------------------------- block overlay

    /**
     * v1.24: 방금 성공한 번역을 OCR·번역 API 없이 그대로 다시 보여 줍니다.
     *
     * 화면이 바뀌었거나 움직여서 번역이 지워진 뒤에도 바로 복원되도록,
     * 마지막 성공 결과만 따로 기억해 두고 그대로 그립니다.
     */
    private fun showLastTranslation() {
        // v1.33: 번역 도중이면 프레임 대기와 ImageReader 를 다투지 않도록 안내만 합니다.
        if (capturing) {
            showStatus("번역 중입니다 · 끝난 뒤 다시 눌러 주세요", autoHideMs = 1_600)
            return
        }
        val entry = recall.peek()
        if (entry == null) {
            showStatus("방금 번역이 없습니다 · 먼저 한 번 번역해 주세요", autoHideMs = 2_000)
            return
        }
        when (entry.kind) {
            TranslationRecall.Kind.BLOCKS -> {
                @Suppress("UNCHECKED_CAST")
                val blocks = entry.payload as? List<TranslatedBlock>
                if (blocks.isNullOrEmpty()) {
                    showStatus("방금 번역이 없습니다 · 먼저 한 번 번역해 주세요", autoHideMs = 2_000)
                    return
                }
                removeOverlay(resultView)
                resultView = null
                blockMode = false
                // v1.33: 움직임 감시 스레드가 같은 ImageReader 를 동시에 잡지 않게 먼저 멈춥니다.
                stopMotionWatch()
                // 지금 화면을 새 기준으로 삼아야 다시 보자마자 움직임으로 숨기지 않습니다.
                blockAnchorGrid = sampleLiveFrame() ?: blockAnchorGrid
                showBlocks(blocks)
                showStatus("방금 번역을 다시 표시했습니다 · ${blocks.size}줄", autoHideMs = 1_800)
                armMotionWatch()
            }
            TranslationRecall.Kind.TEXT -> {
                val text = entry.payload as? String
                if (text.isNullOrBlank()) {
                    showStatus("방금 번역이 없습니다 · 먼저 한 번 번역해 주세요", autoHideMs = 2_000)
                    return
                }
                showResult(text, "방금 번역 · 캐시에서 표시")
            }
            TranslationRecall.Kind.NONE ->
                showStatus("방금 번역이 없습니다 · 먼저 한 번 번역해 주세요", autoHideMs = 2_000)
        }
    }

    /** 버블 두 번 탭: 메뉴를 거치지 않고 바로 전체 화면 번역. */
    private fun triggerFullTranslate() {
        removeMenu()
        blockMode = false
        if (ProjectionHolder.projection == null) {
            requestProjectionFromUser()
            return
        }
        // v1.32: 사용자가 직접 누른 번역은 항상 지금 화면을 새로 캡처·인식합니다(이전 캐시 재사용 금지).
        capture(null, force = true)
    }

    /** OCR 없이 지금 화면 프레임에서 밝기 격자만 다시 떠 둡니다(다시 보기 뒤 움직임 감시 기준). */
    private fun sampleLiveFrame(): LuminanceGrid? {
        val reader = imageReader ?: return null
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return null
        val grid = runCatching { ScreenMotionPolicy.sampleImage(image) }.getOrNull()
        image.close()
        return grid
    }

    private fun clearBlocks() {
        stopMotionWatch()
        // v1.32: debounce 되어 대기 중인 블록 렌더 콜백까지 취소합니다(이전 화면 블록이 늦게 뜨는 것 방지).
        mainHandler.removeCallbacks(blockRenderRunnable)
        blockRenderQueued = false
        pendingBlockRender = null
        clearBlockWindows()
        hideAccessibilityOverlay()
        lastRenderMode = null
        blockOverlaySignature = 0
        lastBlocks = emptyList()
        // v1.33: 지운 상자의 기준 화면·가림 마스크도 함께 버립니다.
        blockAnchorGrid = null
        motionVisible = null
    }

    /** 카드 탭/길게 누르기: 번역문 또는 원문을 클립보드로 복사하고 짧게 알립니다. */
    private fun copyBlock(block: TranslatedBlock, original: Boolean, total: Int) {
        val text = if (original) block.original else block.translated
        if (text.isBlank()) return
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(
            ClipData.newPlainText(if (original) "원문" else "번역", text)
        )
        toast(BlockTapSpec.copyMessage(true, total, original))
    }

    /**
     * 번역이 블록마다 도착할 때마다 화면을 다시 그리면 메인 스레드가 막힐 수 있어,
     * [BLOCK_RENDER_INTERVAL_MS] 간격으로 가장 최근 결과만 그립니다
     * (overlay-translator의 프레임 병합과 같은 방식).
     */
    private fun scheduleBlocks(blocks: List<TranslatedBlock>) {
        // v1.33: 호출 쪽이 mainHandler.post 로 넘겨 메인 스레드에서만 실행합니다.
        pendingBlockRender = blocks
        if (blockRenderQueued) return
        blockRenderQueued = true
        mainHandler.postDelayed(blockRenderRunnable, BLOCK_RENDER_INTERVAL_MS)
    }

    /**
     * v1.29: 번역이 도착하는 대로 블록별 작은 창을 갱신합니다.
     * 상자 위치·크기·번역문이 그대로면 창을 다시 만들지 않습니다(깜빡임·비용 방지).
     */
    private fun showBlocks(blocks: List<TranslatedBlock>) {
        if (!::windowManager.isInitialized) return
        val screen = physicalDisplaySize()
        val width = screen.x
        val styleMode = OverlayStyleModes.normalize(ProjectionHolder.config.overlayStyle)
        // v1.36: 테마·불투명도·글자 크기·원문 함께 보기 설정을 바로 반영합니다.
        val appearanceNow = AppearanceStore.load(videoPrefs())
        appearance = appearanceNow
        val items = planBlockItems(blocks, width, screen.y, styleMode, appearanceNow)
        val signature = blockSignature(items, styleMode, appearanceNow.signature())
        // v1.30: 접근성 서비스 + 카드 복사 꺼짐 → 전체 화면 접근성 창(100% 불투명 + 스크롤 통과).
        // 그 밖의 경우는 v1.29 블록별 작은 창으로 자동 폴백합니다.
        val mode = OverlayRenderPolicy.choose(
            accessibilityRunning = TranslationAccessibilityService.isRunning(),
            cardCopyEnabled = cardTapEnabled
        )
        val modeChanged = lastRenderMode != mode
        if (mode == OverlayRenderMode.ACCESSIBILITY_OVERLAY) {
            clearBlockWindows()
            if (accessibilityOverlayView == null || modeChanged) {
                val attached = rebuildAccessibilityOverlay(items, screen.x, screen.y)
                if (!attached) {
                    // 접근성 서비스가 순간적으로 끊겼으면 블록별 창으로 자동 폴백합니다.
                    rebuildBlockWindows(items)
                    lastRenderMode = OverlayRenderMode.PER_BLOCK_WINDOW
                    blockOverlaySignature = signature
                    lastBlocks = blocks
                    hideStatus()
                    updateBubbleState()
                    return
                }
            } else if (signature != blockOverlaySignature) {
                // v1.33: 전체 화면 접근성 창은 새로 붙였다 떼지 않고 내용만 바꿔 깜빡임을 줄입니다.
                accessibilityOverlayView?.setItems(items)
            }
            lastRenderMode = OverlayRenderMode.ACCESSIBILITY_OVERLAY
        } else {
            hideAccessibilityOverlay()
            if (modeChanged || signature != blockOverlaySignature || blockWindows.isEmpty()) {
                updateOrRebuildBlockWindows(items)
            }
            lastRenderMode = OverlayRenderMode.PER_BLOCK_WINDOW
        }
        if (!videoFrameHidden) setBlockOverlaysVisible(true)
        blockOverlaySignature = signature
        lastBlocks = blocks
        if (!videoAuto) hideStatus()
        updateBubbleState()
    }

    /** v1.30: 전체 화면 한 창(BlockOverlayView)을 접근성 서비스의 TYPE_ACCESSIBILITY_OVERLAY 창으로 붙입니다. */
    private fun rebuildAccessibilityOverlay(
        items: List<BlockItem>,
        width: Int,
        height: Int
    ): Boolean {
        val service = TranslationAccessibilityService.active() ?: return false
        val view = BlockOverlayView(this)
        view.setItems(items)
        if (!service.showOverlay(view, width, height)) return false
        accessibilityOverlayView = view
        // v1.40: 접근성 전체 화면 창도 캡처에서 빠지도록 겁니다(숨기지 않고 캡처 → 깜박임 없음).
        applyVideoCaptureExclusion(view)
        return true
    }

    private fun hideAccessibilityOverlay() {
        TranslationAccessibilityService.active()?.hideOverlay()
        accessibilityOverlayView = null
    }

    /** 접근성 서비스가 연결/해제되면 지금 떠 있는 번역 상자를 새 모드로 다시 그립니다. */
    private fun onAccessibilityStateChanged() {
        if (exiting || !::windowManager.isInitialized) return
        val blocks = lastBlocks
        if (blocks.isNotEmpty()) {
            showBlocks(blocks)
        } else {
            if (!TranslationAccessibilityService.isRunning()) {
                accessibilityOverlayView = null
                lastRenderMode = null
            }
            updateBubbleState()
        }
    }

    // ------------------------------------------------------- history (v1.26 → v1.36)

    /** 기록 창 뷰만 떼냅니다(검색 상태는 보존). */
    private fun removeHistoryPanelView() {
        removeOverlayImmediate(historyPanel)
        historyPanel = null
    }

    private fun hideHistoryPanel() {
        removeHistoryPanelView()
        historySearchOpen = false
        historyQuery = ""
    }

    /** v1.36: 검색 중 포커스를 받은 오버레이 창에서 뒤로가기 키를 닫기로 씁니다. */
    private inner class HistoryPanelScroll(context: Context) : ScrollView(context) {
        var onBackPressed: (() -> Boolean)? = null

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                if (onBackPressed?.invoke() == true) return true
            }
            return super.dispatchKeyEvent(event)
        }
    }

    /**
     * v1.26: 최근 번역 기록 창. 한 줄을 누르면 번역문, 길게 누르면 원문을 복사합니다.
     * v1.33: 필터 칩(전체/원문 위치/전체 화면), '전체 복사', 다크 글래스 그라데이션 패널과 그림자.
     * v1.36: 검색 입력칸(검색 중에만 창이 포커스를 받아 키보드를 띄움), 행별 '저장'(단어장) 버튼.
     */
    private fun showHistoryPanel() {
        removeHistoryPanelView()
        if (history.isEmpty) {
            historySearchOpen = false
            historyQuery = ""
            showStatus("최근 번역 기록이 없습니다 · 먼저 한 번 번역해 주세요", autoHideMs = 2_000)
            return
        }
        val now = SystemClock.uptimeMillis()
        val shadowPad = dpInt(FloatingUiSpec.PANEL_SHADOW_PAD_DP.toFloat())
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = panelBackground(dp(22f), strokePx = dp(1f))
            elevation = dp(16f)
            setPadding(dpInt(16f), dpInt(16f), dpInt(16f), dpInt(12f))
        }
        // 머리글: 그라데이션 아이콘 타일 + 제목 + 사용법 힌트
        val titleView = TextView(this).apply {
            text = "최근 번역 ${history.size}건"
            setTextColor(FloatingUiSpec.COL_TEXT)
            textSize = 14.5f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpInt(2f), 0, dpInt(2f), dpInt(8f))
            addView(FrameLayout(context).apply {
                background = gradientDrawable(FloatingUiSpec.COL_INDIGO_DEEP, FloatingUiSpec.COL_SKY, dp(11f))
                addView(MenuIconView(context).apply {
                    kind = MenuIconKind.HISTORY
                    color = 0xFFFFFFFF.toInt()
                }, FrameLayout.LayoutParams(dpInt(17f), dpInt(17f), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dpInt(32f), dpInt(32f)).apply { marginEnd = dpInt(10f) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(titleView)
                addView(TextView(context).apply {
                    text = "탭 = 번역문 복사 · 길게 = 원문 복사 · 저장 = 단어장"
                    setTextColor(FloatingUiSpec.COL_TEXT_DIM)
                    textSize = 10.5f
                    setPadding(0, dpInt(2f), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, WindowManager.LayoutParams.WRAP_CONTENT, 1f))
        })
        // 필터 칩 + 검색 토글(v1.36)
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dpInt(8f))
            TranslationHistory.Filter.values().forEachIndexed { index, filter ->
                val selected = filter == historyFilter
                addView(TextView(context).apply {
                    text = filter.label
                    textSize = 11.5f
                    gravity = Gravity.CENTER
                    setTypeface(typeface, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                    setTextColor(if (selected) 0xFFFFFFFF.toInt() else FloatingUiSpec.COL_TEXT)
                    setPadding(dpInt(4f), dpInt(7f), dpInt(4f), dpInt(7f))
                    background = if (selected) {
                        gradientRippleBackground(
                            FloatingUiSpec.COL_BLUE_DEEP, FloatingUiSpec.COL_INDIGO_DEEP,
                            dp(13f), 0x40FFFFFF
                        )
                    } else {
                        rippleBackground(0x14FFFFFF, dp(13f), 0x2EFFFFFF, 0x33FFFFFF, dp(1f))
                    }
                    isClickable = true
                    setOnClickListener {
                        historyFilter = filter
                        showHistoryPanel()
                    }
                }, LinearLayout.LayoutParams(0, dpInt(34f), 1f).apply {
                    if (index > 0) marginStart = dpInt(5f)
                })
            }
            addView(TextView(context).apply {
                text = if (historySearchOpen) "검색 닫기" else "검색"
                textSize = 11.5f
                gravity = Gravity.CENTER
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(if (historySearchOpen) 0xFFFFFFFF.toInt() else FloatingUiSpec.COL_SKY)
                setPadding(dpInt(4f), dpInt(7f), dpInt(4f), dpInt(7f))
                background = if (historySearchOpen) {
                    gradientRippleBackground(FloatingUiSpec.COL_BLUE_DEEP, FloatingUiSpec.COL_INDIGO_DEEP, dp(13f), 0x40FFFFFF)
                } else {
                    rippleBackground(0x1438BDF8, dp(13f), 0x3338BDF8, 0x5538BDF8, dp(1f))
                }
                isClickable = true
                setOnClickListener {
                    if (historySearchOpen) {
                        historySearchOpen = false
                        historyQuery = ""
                        showHistoryPanel()
                    } else {
                        historySearchOpen = true
                        historyQuery = ""
                        showHistoryPanel()
                    }
                }
            }, LinearLayout.LayoutParams(0, dpInt(34f), 1f).apply { marginStart = dpInt(5f) })
        })
        // v1.36: 검색 입력칸 — 검색을 열었을 때만 보입니다.
        var searchField: EditText? = null
        if (historySearchOpen) {
            searchField = EditText(this).apply {
                setText(historyQuery)
                setSelection(text.length)
                hint = "원문·번역 검색어"
                textSize = 13f
                setTextColor(FloatingUiSpec.COL_TEXT)
                setHintTextColor(FloatingUiSpec.COL_TEXT_DIM)
                setSingleLine(true)
                inputType = android.text.InputType.TYPE_CLASS_TEXT
                background = roundedBackground(0x1FFFFFFF, dp(12f), 0x5560A5FA, dp(1.2f))
                setPadding(dpInt(12f), dpInt(9f), dpInt(12f), dpInt(9f))
                layoutParams = LinearLayout.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dpInt(8f) }
            }
            card.addView(searchField)
        }
        val listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT
            )
        }
        card.addView(listContainer)
        fun renderRows() {
            listContainer.removeAllViews()
            val all = history.search(historyQuery, historyFilter)
            val entries = all.take(MAX_HISTORY_ROWS)
            titleView.text = if (historyQuery.isNotBlank()) {
                "검색 ‘${historyQuery.trim()}’ · ${all.size}건"
            } else {
                "최근 번역 ${history.size}건"
            }
            if (entries.isEmpty()) {
                listContainer.addView(TextView(this).apply {
                    text = if (historyQuery.isNotBlank()) {
                        "‘${historyQuery.trim()}’ 검색 결과가 없습니다"
                    } else {
                        "‘${historyFilter.label}’ 필터에 맞는 기록이 없습니다"
                    }
                    setTextColor(FloatingUiSpec.COL_TEXT_DIM)
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    setPadding(0, dpInt(18f), 0, dpInt(18f))
                })
            } else {
                for (entry in entries) {
                    listContainer.addView(historyRowView(entry, now))
                }
            }
        }
        searchField?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                historyQuery = s?.toString().orEmpty()
                renderRows()
            }
        })
        renderRows()
        card.addView(menuDivider())
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dpInt(4f), 0, 0)
            addView(resultAction("전체 복사", primary = true) {
                val visible = history.search(historyQuery, historyFilter)
                val body = if (historyQuery.isBlank()) {
                    history.allTranslatedText(historyFilter)
                } else {
                    history.searchTranslatedText(historyQuery, historyFilter)
                }
                if (body.isBlank()) {
                    toast("복사할 기록이 없습니다")
                } else {
                    val clipboard = getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText("최근 번역", body))
                    toast("최근 번역 ${visible.size}건을 복사했습니다")
                }
            }, LinearLayout.LayoutParams(0, dpInt(40f), 1f))
            addView(resultAction("기록 지우기", primary = false) {
                history.clear()
                historyFilter = TranslationHistory.Filter.ALL
                hideHistoryPanel()
                showStatus("최근 번역 기록을 지웠습니다", autoHideMs = 1_600)
            }, LinearLayout.LayoutParams(0, dpInt(40f), 1f).apply { marginStart = dpInt(6f) })
            addView(resultAction("닫기", primary = false) { hideHistoryPanel() },
                LinearLayout.LayoutParams(0, dpInt(40f), 1f).apply { marginStart = dpInt(6f) })
        })
        lateinit var scroll: HistoryPanelScroll
        scroll = HistoryPanelScroll(this).apply {
            isFillViewport = false
            clipToPadding = false
            setPadding(shadowPad, shadowPad, shadowPad, shadowPad)
            addView(
                card,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            onBackPressed = {
                if (historySearchOpen) {
                    historySearchOpen = false
                    historyQuery = ""
                    showHistoryPanel()
                    true
                } else {
                    hideHistoryPanel()
                    true
                }
            }
        }
        val screen = physicalDisplaySize()
        val params = overlayParams(
            (screen.x * 0.92f).toInt().coerceAtLeast(dpInt(240f)),
            PanelLayoutPolicy.historyHeight(screen.y, dpInt(PanelLayoutPolicy.HISTORY_MAX_DP)),
            focusable = historySearchOpen
        ).apply { gravity = Gravity.CENTER }
        try {
            windowManager.addView(scroll, params)
            historyPanel = scroll
            CaptureExclusion.applyWhenReady(scroll)
            if (historySearchOpen) {
                val field = searchField
                scroll.post {
                    if (historyPanel !== scroll || field == null) return@post
                    field.requestFocus()
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
                }
            }
        } catch (_: RuntimeException) {
            historyPanel = null
        }
    }

    private fun historyRowView(entry: TranslationHistory.Entry, nowMs: Long): View {
        fun copy(original: Boolean) {
            val text = if (original) entry.original else entry.translated
            if (text.isBlank()) return
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(
                ClipData.newPlainText(if (original) "원문" else "번역", text)
            )
            toast(BlockTapSpec.copyMessage(entry.isBlocks, entry.lineCount, original))
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpInt(11f), dpInt(9f), dpInt(11f), dpInt(9f))
            background = rippleBackground(
                0x14FFFFFF, dp(14f), 0x2EFFFFFF, 0x22FFFFFF, dp(1f)
            )
            isClickable = true
            isLongClickable = true
            setOnClickListener { copy(original = false) }
            setOnLongClickListener {
                copy(original = true)
                true
            }
            layoutParams = LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dpInt(6f) }
            // v1.36: 둘째 줄 오른쪽 ‘저장’ — 단어장에 원문/번역을 담습니다.
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(context).apply {
                    val kindLabel = if (entry.isBlocks) "원문 위치" else "전체 화면"
                    text = "${TranslationHistory.rowLabel(entry, nowMs)} · $kindLabel"
                    setTextColor(if (entry.isBlocks) FloatingUiSpec.COL_SKY else FloatingUiSpec.COL_TEXT_DIM)
                    textSize = 10.5f
                }, LinearLayout.LayoutParams(0, WindowManager.LayoutParams.WRAP_CONTENT, 1f))
                addView(TextView(context).apply {
                    text = "저장"
                    textSize = 10.5f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(FloatingUiSpec.COL_SKY)
                    setPadding(dpInt(10f), dpInt(3f), dpInt(10f), dpInt(3f))
                    background = rippleBackground(0x1438BDF8, dp(10f), 0x3338BDF8, 0x5538BDF8, dp(1f))
                    isClickable = true
                    setOnClickListener {
                        memoBook.add(
                            entry.original,
                            entry.translated,
                            source = if (entry.isBlocks) "원문 위치" else "전체 화면",
                            atMs = System.currentTimeMillis()
                        )
                        persistMemo()
                        toast("단어장에 저장했습니다")
                    }
                })
            })
            addView(TextView(context).apply {
                text = entry.preview()
                setTextColor(FloatingUiSpec.COL_TEXT)
                textSize = 13f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dpInt(3f), 0, 0)
            })
        }
    }

    // ---------------------------------------------------- v1.36 memo panel

    private fun hideMemoPanel() {
        removeOverlayImmediate(memoPanel)
        memoPanel = null
    }

    /** v1.36: 단어장·메모 패널 — 저장한 원문/번역을 탭 복사·읽기·삭제합니다. */
    private fun showMemoPanel() {
        hideMemoPanel()
        if (memoBook.isEmpty) {
            showStatus("단어장이 비어 있습니다 · 결과 창·기록의 ‘저장’으로 담아 보세요", autoHideMs = 2_400)
            return
        }
        val nowMs = System.currentTimeMillis()
        val shadowPad = dpInt(FloatingUiSpec.PANEL_SHADOW_PAD_DP.toFloat())
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = panelBackground(dp(22f), strokePx = dp(1f))
            elevation = dp(16f)
            setPadding(dpInt(16f), dpInt(16f), dpInt(16f), dpInt(12f))
        }
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpInt(2f), 0, dpInt(2f), dpInt(8f))
            addView(FrameLayout(context).apply {
                background = gradientDrawable(FloatingUiSpec.COL_VIOLET, FloatingUiSpec.COL_MAGENTA, dp(11f))
                addView(MenuIconView(context).apply {
                    kind = MenuIconKind.BOOK
                    color = 0xFFFFFFFF.toInt()
                }, FrameLayout.LayoutParams(dpInt(17f), dpInt(17f), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dpInt(32f), dpInt(32f)).apply { marginEnd = dpInt(10f) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = "단어장·메모 ${memoBook.size}개"
                    setTextColor(FloatingUiSpec.COL_TEXT)
                    textSize = 14.5f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                })
                addView(TextView(context).apply {
                    text = "탭 = 원문+번역 복사 · 읽기 = TTS · 삭제 = 단어장에서 빼기"
                    setTextColor(FloatingUiSpec.COL_TEXT_DIM)
                    textSize = 10.5f
                    setPadding(0, dpInt(2f), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, WindowManager.LayoutParams.WRAP_CONTENT, 1f))
        })
        memoBook.entries().take(MAX_MEMO_ROWS).forEachIndexed { index, entry ->
            card.addView(memoRowView(entry, index, nowMs))
        }
        card.addView(menuDivider())
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dpInt(4f), 0, 0)
            addView(resultAction("전체 복사", primary = true) {
                val body = memoBook.allText()
                if (body.isBlank()) {
                    toast("복사할 단어가 없습니다")
                } else {
                    val clipboard = getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText("단어장", body))
                    toast("단어장 ${memoBook.size}개를 복사했습니다")
                }
            }, LinearLayout.LayoutParams(0, dpInt(40f), 1f))
            addView(resultAction("비우기", primary = false) {
                memoBook.clear()
                persistMemo()
                hideMemoPanel()
                showStatus("단어장을 비웠습니다", autoHideMs = 1_600)
            }, LinearLayout.LayoutParams(0, dpInt(40f), 1f).apply { marginStart = dpInt(6f) })
            addView(resultAction("닫기", primary = false) { hideMemoPanel() },
                LinearLayout.LayoutParams(0, dpInt(40f), 1f).apply { marginStart = dpInt(6f) })
        })
        val scroll = ScrollView(this).apply {
            isFillViewport = false
            clipToPadding = false
            setPadding(shadowPad, shadowPad, shadowPad, shadowPad)
            addView(
                card,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        val screen = physicalDisplaySize()
        val params = overlayParams(
            (screen.x * 0.92f).toInt().coerceAtLeast(dpInt(240f)),
            PanelLayoutPolicy.historyHeight(screen.y, dpInt(PanelLayoutPolicy.HISTORY_MAX_DP))
        ).apply { gravity = Gravity.CENTER }
        try {
            windowManager.addView(scroll, params)
            memoPanel = scroll
            CaptureExclusion.applyWhenReady(scroll)
        } catch (_: RuntimeException) {
            memoPanel = null
        }
    }

    private fun memoRowView(entry: MemoEntry, index: Int, nowMs: Long): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpInt(11f), dpInt(9f), dpInt(11f), dpInt(9f))
            background = rippleBackground(0x14FFFFFF, dp(14f), 0x2EFFFFFF, 0x22FFFFFF, dp(1f))
            isClickable = true
            setOnClickListener {
                val clipboard = getSystemService(ClipboardManager::class.java)
                clipboard?.setPrimaryClip(ClipData.newPlainText("단어장", entry.combined()))
                toast("원문과 번역을 복사했습니다")
            }
            layoutParams = LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dpInt(6f) }
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    val meta = ArrayList<String>(2)
                    if (entry.savedAtMs > 0L) meta.add(TranslationHistory.timeAgo(nowMs, entry.savedAtMs))
                    if (entry.source.isNotBlank()) meta.add(entry.source)
                    text = if (meta.isEmpty()) "저장한 단어" else meta.joinToString(" · ")
                    setTextColor(FloatingUiSpec.COL_TEXT_DIM)
                    textSize = 10.5f
                })
                if (entry.original.isNotBlank()) {
                    addView(TextView(context).apply {
                        text = entry.original.replace('\n', ' ').let {
                            if (it.length > 70) it.substring(0, 70).trimEnd() + "…" else it
                        }
                        setTextColor(FloatingUiSpec.COL_TEXT_DIM)
                        textSize = 11.5f
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, dpInt(2f), 0, 0)
                    })
                }
                addView(TextView(context).apply {
                    text = entry.preview(maxChars = 70)
                    setTextColor(FloatingUiSpec.COL_TEXT)
                    textSize = 13.5f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dpInt(2f), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, WindowManager.LayoutParams.WRAP_CONTENT, 1f))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = "읽기"
                    textSize = 11f
                    gravity = Gravity.CENTER
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(FloatingUiSpec.COL_SKY)
                    setPadding(dpInt(8f), dpInt(5f), dpInt(8f), dpInt(5f))
                    background = rippleBackground(0x1438BDF8, dp(10f), 0x3338BDF8, 0x5538BDF8, dp(1f))
                    isClickable = true
                    setOnClickListener {
                        speakTranslation(entry.translated.ifBlank { entry.original })
                        showStatus(SpeechTextPolicy.READ_MESSAGE, autoHideMs = 1_200)
                    }
                })
                addView(TextView(context).apply {
                    text = "삭제"
                    textSize = 11f
                    gravity = Gravity.CENTER
                    setTextColor(FloatingUiSpec.COL_CORAL)
                    setPadding(dpInt(8f), dpInt(5f), dpInt(8f), dpInt(5f))
                    background = rippleBackground(0x14FF6B6B, dp(10f), 0x33FF6B6B, 0x55FF6B6B, dp(1f))
                    isClickable = true
                    layoutParams = LinearLayout.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dpInt(4f) }
                    setOnClickListener {
                        memoBook.removeAt(index)
                        persistMemo()
                        toast("단어장에서 삭제했습니다")
                        showMemoPanel()
                    }
                })
            }, LinearLayout.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dpInt(8f) })
        }
    }

    /** 번역 캐시를 디스크에 남깁니다(다음 실행에서 바로 재사용). */
    private fun persistCache() {
        runCatching {
            getSharedPreferences(TranslationConfigStore.PREFS, MODE_PRIVATE).edit()
                .putString(KEY_CACHE, TranslationClient.cacheSnapshot())
                .apply()
        }
    }

    // ------------------------------------------------------- motion hide

    /**
     * 번역 상자가 다 뜬 뒤 화면 변화 감시를 켭니다.
     * 이미 살아 있는 MediaProjection ImageReader 프레임을 [MotionHidePolicy.POLL_MS] 간격으로
     * 표본만 읽어 기준 화면(blockAnchorGrid)과 비교하고, 우리 상자가 덮은 칸은 빼고 봅니다.
     * v1.24: 유예 시간·연속 횟수·고정 상태는 [MotionHideTracker]가 판단합니다.
     */
    private fun armMotionWatch() {
        stopMotionWatch()
        // v1.34: 동영상 자동 번역 중에는 화면이 계속 움직이므로 움직임 숨김 감시를 켜지 않습니다.
        if (videoAuto) return
        if (capturing || exiting) return
        val anchor = blockAnchorGrid ?: return
        if (blockWindows.isEmpty() && accessibilityOverlayView == null) return
        val rects = ArrayList<MotionRect>()
        rects.addAll(blockScreenRects())
        viewScreenRect(statusView)?.let { rects.add(it) }
        viewScreenRect(floatButton)?.let { rects.add(it) }
        motionVisible = ScreenMotionPolicy.maskForRects(
            ScreenMotionPolicy.GRID, anchor.width, anchor.height, rects, MotionHidePolicy.MASK_PAD_PX
        )
        motionTracker.restart(SystemClock.uptimeMillis())
        motionWatchActive = true
        captureHandler.removeCallbacks(motionPollRunnable)
        captureHandler.postDelayed(motionPollRunnable, MotionHidePolicy.POLL_MS)
    }

    private fun stopMotionWatch() {
        motionWatchActive = false
        captureHandler.removeCallbacks(motionPollRunnable)
    }

    private fun viewScreenRect(view: View?): MotionRect? {
        if (view == null || view.visibility != View.VISIBLE) return null
        if (view.width <= 0 || view.height <= 0) return null
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return MotionRect(location[0], location[1], location[0] + view.width, location[1] + view.height)
    }

    private fun pollMotionFrame() {
        if (!motionWatchActive || capturing || exiting || videoAuto) return
        // 고정 중에는 프레임을 읽지도 않습니다(CPU·배터리 절약).
        if (pinned) return
        val reader = imageReader ?: return
        val anchor = blockAnchorGrid ?: return
        val visible = motionVisible ?: return
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        val live = runCatching { ScreenMotionPolicy.sampleImage(image) }.getOrNull()
        image.close()
        if (live == null) return
        val changed = ScreenMotionPolicy.changedFraction(anchor, live, visible)
        val decision = motionTracker.evaluate(SystemClock.uptimeMillis(), changed, pinned)
        if (decision.shouldHide) {
            motionWatchActive = false
            mainHandler.post {
                if (exiting) return@post
                clearBlocks()
                showStatus(
                    "화면이 움직여 번역을 숨겼습니다 · 메뉴나 버블 길게 누르기로 다시 보기",
                    autoHideMs = 2_200
                )
            }
        }
    }

    /**
     * v1.29: 원문 위치 번역을 블록마다 작은 창 하나로 그리는 계층.
     *
     * v1.28까지는 전체 화면 크기 창 하나에 `FLAG_NOT_TOUCHABLE` 로 모든 상자를 그렸는데,
     * Android 12+ 의 `DisplayPolicy.adjustWindowParamsLw` 가 `TYPE_APPLICATION_OVERLAY` +
     * `FLAG_NOT_TOUCHABLE` 창의 `alpha` 를 `maximumObscuringOpacityForTouch`(기본 0.8)로
     * 강제로 깎아 버립니다(터치를 통과시키는 대가, b/218777508). 그래서 배경을 0xFF 로
     * 그려도 화면에는 정확히 80% 불투명으로 나와 원문이 20% 비쳐 보였습니다.
     *
     * v1.29는 이 플래그를 아예 쓰지 않고, **번역 블록 하나마다 그 블록 상자 크기만 한 창**을
     * 띄웁니다.
     * - `FLAG_NOT_TOUCHABLE` 이 없으므로 시스템이 알파를 깎지 않아 100% 불투명으로 그려집니다.
     * - 창 프레임(번역 상자) 밖의 터치는 `FLAG_NOT_TOUCH_MODAL` 덕에 아래 앱으로 그대로 통과합니다.
     * - 상자 안 터치는 탭=번역문 복사, 길게=원문 복사('카드 복사' 설정을 켰을 때).
     *
     * 좌표 계산은 v1.28의 전체 화면 오버레이 로직을 그대로 옮긴 것입니다: 지우기 여백(6dp)으로
     * 원문 줄 상자를 넓히고, 병합 문단의 개별 줄 상자(sourceRects)까지 합쳐 덮습니다.
     * 모양값은 [BlockOverlayStyle]·[AdaptiveOverlaySpec] 에 모아 두어 단위 테스트로 검증합니다.
     */
    private class BlockWindow(
        val view: BlockCardView,
        val params: WindowManager.LayoutParams,
        val screenRect: MotionRect
    )

    /** 블록 하나의 그림 계획(상자 좌표는 화면 좌표). */
    private class BlockItem(
        val box: RectF,
        val layout: StaticLayout,
        val strokeLayout: StaticLayout?,
        val padX: Float,
        val padY: Float,
        val backgroundColor: Int,
        val cornerRadiusPx: Float,
        val adaptive: Boolean,
        val block: TranslatedBlock,
        val windowLeft: Int,
        val windowTop: Int,
        val windowWidth: Int,
        val windowHeight: Int,
        // v1.36: 원문 함께 보기 · 테마 색
        val originalLayout: StaticLayout? = null,
        val originalColor: Int = 0,
        val cardTopColor: Int = BlockOverlayStyle.GRADIENT_TOP,
        val cardBottomColor: Int = BlockOverlayStyle.GRADIENT_BOTTOM,
        val borderColor: Int = BlockOverlayStyle.BORDER
    )

    private val blockEraseMarginPx by lazy { dp(AdaptiveOverlaySpec.ERASE_MARGIN_DP).toInt() }
    private val blockMinFontPx by lazy {
        max(BlockTextLayout.MIN_FONT_PX, dp(BlockOverlayStyle.MIN_FONT_DP))
    }
    private val blockLineSpacingExtra by lazy { dp(BlockOverlayStyle.LINE_SPACING_EXTRA_DP) }
    private val blockCornerPx by lazy { dp(BlockOverlayStyle.CORNER_DP) }
    private val blockEdgePx by lazy { dp(BlockOverlayStyle.BORDER_DP) }
    private val blockShadowOffsetPx by lazy { dp(BlockOverlayStyle.SHADOW_OFFSET_DP) }
    private val blockShadowSpreadPx by lazy { dp(BlockOverlayStyle.SHADOW_SPREAD_DP) }
    private val blockMinPadX by lazy { dp(BlockOverlayStyle.MIN_PAD_X_DP) }
    private val blockMinPadY by lazy { dp(BlockOverlayStyle.MIN_PAD_Y_DP) }
    private val blockMinBoxWidth by lazy { dp(BlockOverlayStyle.MIN_BOX_WIDTH_DP) }
    private val blockShadowPadPx by lazy {
        kotlin.math.ceil(
            blockShadowSpreadPx * BlockOverlayStyle.SHADOW_LAYERS + blockShadowOffsetPx * 1.6f
        ).toInt() + 1
    }

    /** v1.29: 블록 목록을 창 하나하나의 그림 계획으로 바꿉니다. */
    private fun planBlockItems(
        blocks: List<TranslatedBlock>,
        screenWidth: Int,
        screenHeight: Int = 0,
        styleMode: String,
        appearance: OverlayAppearance = OverlayAppearance()
    ): List<BlockItem> {
        val widthPx = if (screenWidth > 0) screenWidth else resources.displayMetrics.widthPixels
        val heightPx = if (screenHeight > 0) screenHeight else resources.displayMetrics.heightPixels
        val adaptiveMode = OverlayStyleModes.isAdaptive(styleMode)
        val out = ArrayList<BlockItem>()
        for (block in blocks) {
            val rect = block.rect
            if (rect.width() <= 0 || rect.height() <= 0) continue
            // v1.38: 빈 번역문이나 OCR 깨짐 노이즈 원문은 번역 상자로 그리지 않습니다(동영상 자막 덮음 방지).
            if (block.translated.isBlank()) continue
            if (AutoOcrPolicy.isLikelyOcrNoise(block.original)) continue
            val item = if (adaptiveMode) {
                addAdaptiveItem(block, blocks, widthPx, heightPx, appearance)
            } else {
                addCardItem(block, blocks, widthPx, heightPx, appearance)
            }
            if (item != null) out.add(item)
        }
        return out
    }

    /** v1.26까지의 다크 네이비 카드(둥근 모서리 12dp·스카이블루 테두리·그림자). */
    private fun addCardItem(
        block: TranslatedBlock,
        blocks: List<TranslatedBlock>,
        widthPx: Int,
        heightPx: Int,
        appearance: OverlayAppearance
    ): BlockItem? {
        val rect = block.rect
        val available = (widthPx - rect.left - 4).coerceAtLeast(64)
        val baseWidth = min(max(rect.width().toFloat(), blockMinBoxWidth), available.toFloat())
        // v1.31: 병합 문단은 전체 높이가 아니라 원문 1줄 높이 기준으로 글자 크기를 잡습니다.
        val sourceLineHeightPx = BlockTextLayout.sourceLineHeightPx(
            rectHeightPx = rect.height(),
            sourceHeightsPx = block.sourceRects.map { it.height() }
        )
        // v1.36: 테마·불투명도·글자 크기 배율·원문 함께 보기
        val fontScale = OverlayAppearancePolicy.fontScaleFactor(appearance.fontScale)
        // v1.41: 글자 80% 배율·작은 상자에서도 절대 최소 가독 하한(8.5dp)을 지킵니다.
        val minFontPx = ReadableFontPolicy.scaledMinFontPx(
            blockMinFontPx, resources.displayMetrics.density, fontScale
        )
        val themeColors = OverlayAppearancePolicy.cardColors(appearance.theme, appearance.bgOpacity)
        val maxFontPx = max(sourceLineHeightPx * 0.82f * fontScale, minFontPx)
        val showOriginal = appearance.bilingual &&
            block.original.isNotBlank() && block.original != block.translated
        // v1.31: 바로 아래 블록과 겹치지 않는 만큼만 세로로 커질 수 있게 합니다.
        val belowTopPx = nearestBelowTop(block, blocks)
        val fallbackBudgetPx = rect.height() * AdaptiveOverlaySpec.MAX_BOX_GROWTH
        val availableHeightPx = BlockTextLayout.availableHeightPx(
            boxTopPx = rect.top.toFloat(),
            belowBoxTopPx = belowTopPx?.toFloat(),
            safetyGapPx = dp(AdaptiveOverlaySpec.VERTICAL_SAFETY_GAP_DP),
            fallbackPx = fallbackBudgetPx
        )
        val budgetPx = BlockTextLayout.verticalBudgetPx(
            baseHeightPx = rect.height().toFloat(),
            sourceLineHeightPx = sourceLineHeightPx,
            availableHeightPx = availableHeightPx
        )
        val maxBoxGrowth = (budgetPx / rect.height().coerceAtLeast(1)).coerceAtLeast(1f)
        var plan = BlockTextLayout.plan(
            textLength = block.translated.length,
            boxWidthPx = baseWidth.toInt(),
            boxHeightPx = rect.height(),
            maxFontPx = maxFontPx,
            minFontPx = minFontPx,
            maxBoxGrowth = maxBoxGrowth
        )
        // 최소 읽기 여백을 보장하고, 그만큼 좁아진 글자 폭을 다시 계산합니다.
        val padX = max(plan.padXPx, blockMinPadX)
        val padY = max(plan.padYPx, blockMinPadY)
        val boxWidth = min(
            max(baseWidth, plan.boxWidthPx + (padX - plan.padXPx) * 2f),
            available.toFloat()
        )
        plan = BlockTextLayout.plan(
            textLength = block.translated.length,
            boxWidthPx = boxWidth.toInt(),
            boxHeightPx = rect.height(),
            maxFontPx = maxFontPx,
            minFontPx = minFontPx,
            maxBoxGrowth = maxBoxGrowth
        )
        val textWidth = (boxWidth - padX * 2f).toInt().coerceAtLeast(16)
        // StaticLayout은 넘긴 Paint를 계속 들고 그리므로, 줄마다 새 Paint를 씁니다.
        val paint = makeTextPaint(themeColors.text, plan.fontPx, bold = true)
        // v1.28: 추정 maxLines 대신 문장 전체를 레이아웃에 담고 상자 높이를 레이아웃에 맞춥니다.
        val layout = buildLayout(block.translated, paint, textWidth)
        // v1.36: 원문 함께 보기 — 번역문 위에 원문을 작은 보조 글씨로 얹습니다.
        val originalLayout = if (showOriginal) {
            val origPaint = makeTextPaint(
                themeColors.dimText,
                ReadableFontPolicy.secondaryFontPx(plan.fontPx, minFontPx, resources.displayMetrics.density),
                bold = false
            )
            buildLayout(block.original, origPaint, textWidth, AdaptiveOverlaySpec.LINE_SPACING_MULT)
        } else {
            null
        }
        val gapPx = dp(OverlayAppearancePolicy.BILINGUAL_GAP_DP).toInt()
        val contentHeight = layout.height + (originalLayout?.let { it.height + gapPx } ?: 0)
        val boxHeight = BlockTextLayout.boxHeightFor(
            contentHeight, padY, rect.height().toFloat()
        )
        // 가로 전체 화면 하단 자막이 2줄 이상일 때 화면 아래로 잘리지 않게 위로 올립니다.
        val topMarginPx = dp(AdaptiveOverlaySpec.SCREEN_EDGE_MARGIN_DP) + blockShadowPadPx
        val bottomMarginPx = max(dp(12f), dp(AdaptiveOverlaySpec.SCREEN_EDGE_MARGIN_DP)) + blockShadowPadPx
        var boxTop = rect.top.toFloat()
        val maxBottom = if (heightPx > 0) heightPx - bottomMarginPx else Float.MAX_VALUE
        if (boxTop + boxHeight > maxBottom) {
            boxTop = max(topMarginPx, maxBottom - boxHeight)
        }
        val boxBottom = min(maxBottom, boxTop + boxHeight).coerceAtLeast(boxTop + 1f)
        val box = RectF(
            rect.left.toFloat(), boxTop,
            rect.left + boxWidth, boxBottom
        )
        return makeBlockItem(
            block, box, layout, null, padX, padY,
            themeColors.bottom, blockCornerPx, adaptive = false,
            originalLayout = originalLayout,
            originalColor = themeColors.dimText,
            cardTopColor = themeColors.top,
            cardBottomColor = themeColors.bottom,
            borderColor = themeColors.border
        )
    }

    /**
     * v1.28: 원본 화면 맞춤 상자(v1.29부터는 자기 창에 그리도록 계획만 만듭니다).
     * - 단순·복잡 배경 모두 100% 불투명 배경색으로 원문을 완전히 지웁니다(원문 비침 제거).
     * - 지우기 여백을 6dp로 넓히고, 병합 문단의 개별 원문 줄 상자(sourceRects)까지 합쳐
     *   원문 글자 획이 상자 밖으로 삐져나오지 않게 합니다.
     * - 글자 크기는 원문 글자 높이의 0.95배에서 시작해, 실제 레이아웃 높이를 재며
     *   예산(원문 높이 × 3.5) 안에 들어오는 가장 큰 크기로 고릅니다. 최소 크기에서도
     *   넘치면 상자 높이를 필요한 만큼 늘여 문장이 절대 중간에 잘리지 않습니다.
     * - 오른쪽 이웃·화면 여백을 침범하지 않는 선에서 상자 폭을 최대 1.3배까지 넓힙니다.
     */
    private fun addAdaptiveItem(
        block: TranslatedBlock,
        blocks: List<TranslatedBlock>,
        widthPx: Int,
        heightPx: Int,
        appearance: OverlayAppearance
    ): BlockItem? {
        val style = block.style ?: AdaptiveOverlayPolicy.fallback()
        val rect = block.rect
        // v1.36: 글자 크기 배율·원문 함께 보기
        val fontScale = OverlayAppearancePolicy.fontScaleFactor(appearance.fontScale)
        // v1.41: 글자 배율과 관계없이 절대 최소 가독 하한(8.5dp)을 보장합니다.
        val minFontPx = ReadableFontPolicy.scaledMinFontPx(
            blockMinFontPx, resources.displayMetrics.density, fontScale
        )
        val showOriginal = appearance.bilingual &&
            block.original.isNotBlank() && block.original != block.translated
        // v1.29: 병합된 문단은 개별 원문 줄 상자까지 모두 덮도록 합집합을 구합니다.
        var sourceLeft = rect.left
        var sourceTop = rect.top
        var sourceRight = rect.right
        var sourceBottom = rect.bottom
        for (source in block.sourceRects) {
            sourceLeft = min(sourceLeft, source.left)
            sourceTop = min(sourceTop, source.top)
            sourceRight = max(sourceRight, source.right)
            sourceBottom = max(sourceBottom, source.bottom)
        }
        val left = max(0, sourceLeft - blockEraseMarginPx)
        val top = max(0, sourceTop - blockEraseMarginPx)
        val right = min(widthPx, sourceRight + blockEraseMarginPx)
        val bottom = max(top + 1, sourceBottom + blockEraseMarginPx)
        if (right <= left || bottom <= top) return null
        val baseWidth = right - left
        val baseHeight = bottom - top
        val padX = dp(style.padXDp)
        val padY = dp(style.padYDp)
        // v1.31: 병합 문단(2~3줄)의 전체 높이가 아니라 원문 1줄 높이로 글자 크기를 잡습니다.
        // v1.30까지는 rect.height()(전체 높이)에 0.95를 곱해 2줄 병합에서 글자가 2배로 커졌습니다.
        val sourceLineHeightPx = BlockTextLayout.sourceLineHeightPx(
            rectHeightPx = rect.height(),
            sourceHeightsPx = block.sourceRects.map { it.height() }
        )
        val maxFontPx = BlockTextLayout.maxFontPxForLine(
            sourceLineHeightPx = sourceLineHeightPx,
            minFontPx = minFontPx
        ) * fontScale
        val edgeMarginPx = dp(AdaptiveOverlaySpec.SCREEN_EDGE_MARGIN_DP).toInt()
        val neighborGapPx = dp(AdaptiveOverlaySpec.NEIGHBOR_GAP_DP).toInt()
        val availableWidth = BlockTextLayout.availableWidthPx(
            baseWidthPx = baseWidth,
            leftPx = left,
            screenWidthPx = widthPx,
            rightEdgeMarginPx = edgeMarginPx,
            nextBlockLeftPx = rightNeighborLeft(block, blocks),
            neighborGapPx = neighborGapPx
        )
        // 번역문이 한 줄로 원문 폭보다 길 때만, 이웃·화면 여백 안에서 폭을 조금 넓힙니다.
        val probePaint = makeTextPaint(style.textColor, maxFontPx, bold = true)
        val naturalWidth =
            ceil(probePaint.measureText(block.translated)).toInt() + ceil(padX * 2f).toInt()
        // 가로 동영상 자막(세로로 안 겹치는 1~2줄)은 좌우 여유를 대칭으로 써서 줄바꿈을 줄입니다.
        val noSideBySide = blocks.all { other ->
            other === block || other.rect.bottom <= rect.top || other.rect.top >= rect.bottom
        }
        val videoLandscapeWide = videoAuto && widthPx > heightPx && blocks.size <= 2 && noSideBySide
        val effectiveAvailableWidth = if (videoLandscapeWide) {
            max(availableWidth, (widthPx - edgeMarginPx * 2).coerceAtLeast(baseWidth))
        } else {
            availableWidth
        }
        val boxWidth = min(
            effectiveAvailableWidth.toFloat(),
            max(baseWidth.toFloat(), naturalWidth.toFloat())
        ).coerceAtLeast(16f)
        var boxLeft = left.toFloat()
        if (videoLandscapeWide && boxWidth > baseWidth.toFloat()) {
            val centeredLeft = (left + right - boxWidth) / 2f
            boxLeft = centeredLeft.coerceIn(
                edgeMarginPx.toFloat(),
                (widthPx - edgeMarginPx - boxWidth).coerceAtLeast(edgeMarginPx.toFloat())
            )
            // 확장 후에도 원문 자막 왼쪽/오른쪽 끝을 완전히 덮도록 보정합니다.
            if (boxLeft > left.toFloat()) boxLeft = left.toFloat()
            if (boxLeft + boxWidth < right.toFloat()) {
                boxLeft = (right.toFloat() - boxWidth).coerceAtLeast(edgeMarginPx.toFloat())
            }
        }
        val textWidth = (boxWidth - padX * 2f).toInt().coerceAtLeast(16)
        // v1.31: 번역문이 길어 상자가 세로로 커질 때 바로 아래 블록(날짜·다음 제목)과
        // 겹치지 않도록 가용 높이를 계산해, 그 안에서 글자 크기를 줄입니다.
        val belowTopPx = nearestBelowTop(block, blocks)
        val fallbackBudgetPx = baseHeight * AdaptiveOverlaySpec.MAX_BOX_GROWTH
        val availableHeightPx = BlockTextLayout.availableHeightPx(
            boxTopPx = top.toFloat(),
            belowBoxTopPx = belowTopPx?.let { (it - blockEraseMarginPx).toFloat() },
            safetyGapPx = dp(AdaptiveOverlaySpec.VERTICAL_SAFETY_GAP_DP),
            fallbackPx = fallbackBudgetPx
        )
        val budgetHeight = BlockTextLayout.verticalBudgetPx(
            baseHeightPx = baseHeight.toFloat(),
            sourceLineHeightPx = sourceLineHeightPx,
            availableHeightPx = availableHeightPx
        )
        val fontPx = BlockTextLayout.fitFontPx(
            maxFontPx = maxFontPx,
            minFontPx = minFontPx,
            // v1.36: 원문 함께 보기면 번역문이 차지할 예산을 줄여 원문이 들어갈 자리를 남깁니다.
            budgetHeightPx = if (showOriginal) budgetHeight * 0.72f else budgetHeight
        ) { candidateFont ->
            val probe = makeTextPaint(style.textColor, candidateFont, bold = true)
            buildLayout(
                block.translated, probe, textWidth, AdaptiveOverlaySpec.LINE_SPACING_MULT
            ).height + padY * 2f
        }
        val fillPaint = makeTextPaint(style.textColor, fontPx, bold = true)
        val layout = buildLayout(
            block.translated, fillPaint, textWidth, AdaptiveOverlaySpec.LINE_SPACING_MULT
        )
        val strokeLayout = if (style.busy && style.strokeWidthDp > 0f) {
            val strokePaint = makeTextPaint(style.strokeColor, fontPx, bold = true).apply {
                this.style = Paint.Style.STROKE
                strokeWidth = dp(style.strokeWidthDp)
                strokeJoin = Paint.Join.ROUND
            }
            buildLayout(
                block.translated, strokePaint, textWidth, AdaptiveOverlaySpec.LINE_SPACING_MULT
            )
        } else {
            null
        }
        val originalColor = (style.textColor and 0x00FFFFFF) or 0xCC000000.toInt()
        val originalLayout = if (showOriginal) {
            val origPaint = makeTextPaint(
                originalColor,
                ReadableFontPolicy.secondaryFontPx(fontPx, minFontPx, resources.displayMetrics.density),
                bold = false
            )
            buildLayout(block.original, origPaint, textWidth, AdaptiveOverlaySpec.LINE_SPACING_MULT)
        } else {
            null
        }
        val gapPx = dp(OverlayAppearancePolicy.BILINGUAL_GAP_DP).toInt()
        val contentHeight = layout.height + (originalLayout?.let { it.height + gapPx } ?: 0)
        // 예산을 넘더라도 문장 전체가 들어가는 높이로 늘입니다(잘림 없음).
        val boxHeight = BlockTextLayout.boxHeightFor(
            contentHeight, padY, baseHeight.toFloat()
        )
        // 가로 전체 화면 하단 자막이 2줄 이상일 때 화면 아래로 내려가 잘리지 않도록 위로 끌어올립니다.
        val topMarginPx = dp(AdaptiveOverlaySpec.SCREEN_EDGE_MARGIN_DP) + 1f
        val bottomMarginPx = max(dp(12f), dp(AdaptiveOverlaySpec.SCREEN_EDGE_MARGIN_DP)) + 1f
        var boxTop = top.toFloat()
        val maxBottom = if (heightPx > 0) heightPx - bottomMarginPx else Float.MAX_VALUE
        if (boxTop + boxHeight > maxBottom) {
            boxTop = max(topMarginPx, maxBottom - boxHeight)
        }
        val boxBottom = min(maxBottom, boxTop + boxHeight).coerceAtLeast(boxTop + 1f)
        val box = RectF(
            boxLeft, boxTop,
            boxLeft + boxWidth, boxBottom
        )
        return makeBlockItem(
            block, box, layout, strokeLayout, padX, padY,
            // v1.28: 어떤 스타일이든 원문이 비치지 않도록 알파를 100%로 보장합니다.
            style.backgroundColor or 0xFF000000.toInt(),
            dp(style.cornerDp), adaptive = true,
            originalLayout = originalLayout,
            originalColor = originalColor,
            cardTopColor = style.backgroundColor or 0xFF000000.toInt(),
            cardBottomColor = style.backgroundColor or 0xFF000000.toInt(),
            borderColor = 0
        )
    }

    /**
     * v1.31: 바로 아래에 있는(가로로 겹치는) 다른 번역 블록 중 가장 가까운 위쪽 좌표(없으면 null).
     * 번역 상자가 세로로 커질 때 이 블록을 넘지 않도록 가용 높이를 계산하는 데 씁니다.
     */
    private fun nearestBelowTop(
        block: TranslatedBlock,
        blocks: List<TranslatedBlock>
    ): Int? {
        val rect = block.rect
        var nearest: Int? = null
        for (other in blocks) {
            if (other === block) continue
            val o = other.rect
            if (o.right <= rect.left || o.left >= rect.right) continue
            if (o.top < rect.bottom) continue
            val current = nearest
            if (current == null || o.top < current) nearest = o.top
        }
        return nearest
    }

    /** 세로로 겹치는 오른쪽 이웃 블록 중 가장 가까운 왼쪽 좌표(없으면 null). */
    private fun rightNeighborLeft(
        block: TranslatedBlock,
        blocks: List<TranslatedBlock>
    ): Int? {
        val rect = block.rect
        var nearest: Int? = null
        for (other in blocks) {
            if (other === block) continue
            val o = other.rect
            if (o.left < rect.right - 1) continue
            if (o.bottom <= rect.top - blockEraseMarginPx || o.top >= rect.bottom + blockEraseMarginPx) {
                continue
            }
            val current = nearest
            if (current == null || o.left < current) nearest = o.left
        }
        return nearest
    }

    private fun makeTextPaint(color: Int, textSizePx: Float, bold: Boolean): TextPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            isSubpixelText = true
            if (bold) isFakeBoldText = true
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textSize = textSizePx
        }

    /**
     * v1.28: maxLines 제한과 말줄임(…)을 없앴습니다. 문장 전체가 레이아웃에 들어가고,
     * 상자 높이는 호출 쪽이 [BlockTextLayout.boxHeightFor]로 레이아웃 전체 높이에 맞춥니다.
     */
    private fun buildLayout(
        text: String,
        paint: TextPaint,
        textWidth: Int,
        lineSpacingMult: Float = BlockOverlayStyle.LINE_SPACING_MULT
    ): StaticLayout = StaticLayout.Builder
        .obtain(text, 0, text.length, paint, textWidth)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setLineSpacing(blockLineSpacingExtra, lineSpacingMult)
        .setIncludePad(false)
        .setMaxLines(Int.MAX_VALUE)
        .build()

    /** 상자(화면 좌표)를 담을 창의 프레임을 계산해 [BlockItem] 을 만듭니다. */
    private fun makeBlockItem(
        block: TranslatedBlock,
        box: RectF,
        layout: StaticLayout,
        strokeLayout: StaticLayout?,
        padX: Float,
        padY: Float,
        backgroundColor: Int,
        cornerRadiusPx: Float,
        adaptive: Boolean,
        originalLayout: StaticLayout? = null,
        originalColor: Int = 0,
        cardTopColor: Int = BlockOverlayStyle.GRADIENT_TOP,
        cardBottomColor: Int = BlockOverlayStyle.GRADIENT_BOTTOM,
        borderColor: Int = BlockOverlayStyle.BORDER
    ): BlockItem {
        // 카드 모드의 그림자도 창 안에 그려지도록 바깥 여백을 잡습니다.
        val edgePad = if (adaptive) 1 else blockShadowPadPx
        val windowLeft = kotlin.math.floor(box.left.toDouble()).toInt() - edgePad
        val windowTop = kotlin.math.floor(box.top.toDouble()).toInt() - edgePad
        val windowRight = kotlin.math.ceil(box.right.toDouble()).toInt() + edgePad
        val windowBottom = kotlin.math.ceil(box.bottom.toDouble()).toInt() + edgePad
        return BlockItem(
            box = box,
            layout = layout,
            strokeLayout = strokeLayout,
            padX = padX,
            padY = padY,
            backgroundColor = backgroundColor,
            cornerRadiusPx = cornerRadiusPx,
            adaptive = adaptive,
            block = block,
            windowLeft = windowLeft,
            windowTop = windowTop,
            windowWidth = max(1, windowRight - windowLeft),
            windowHeight = max(1, windowBottom - windowTop),
            originalLayout = originalLayout,
            originalColor = originalColor,
            cardTopColor = cardTopColor,
            cardBottomColor = cardBottomColor,
            borderColor = borderColor
        )
    }

    /**
     * v1.29: 블록 상자 하나를 그리는 작은 창의 뷰.
     * 상자 좌표는 화면 좌표이고, 그릴 때 창의 화면상 원점을 빼서 원문 OCR 좌표와 1:1로 맞춥니다.
     */
    private class BlockCardView(
        context: Context,
        private val onTap: (block: TranslatedBlock, original: Boolean) -> Unit
    ) : View(context) {
        var item: BlockItem? = null
        var tapEnabled: Boolean = false
        private val origin = IntArray(2)
        private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = BlockOverlayStyle.BACKGROUND
        }
        // v1.33: 다크 카드 그라데이션 전용 Paint (adaptive 색 채우기와 섞이지 않게 분리)
        private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = BlockOverlayStyle.SHADOW
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = BlockOverlayStyle.BORDER
        }
        private val cardCornerPx = context.dp(BlockOverlayStyle.CORNER_DP)
        private val edgePx = context.dp(BlockOverlayStyle.BORDER_DP)
        private val shadowOffsetPx = context.dp(BlockOverlayStyle.SHADOW_OFFSET_DP)
        private val shadowSpreadPx = context.dp(BlockOverlayStyle.SHADOW_SPREAD_DP)
        private val originalGapPx = context.dp(OverlayAppearancePolicy.BILINGUAL_GAP_DP)
        private val shadowRect = RectF()
        // v1.41: ACTION_DOWN 에서는 아무것도 지우지 않고 ACTION_UP 까지 누름 상태를 유지합니다.
        private val tapGuard = BlockTapGuard()
        private var pressedBlock: TranslatedBlock? = null
        var onTouchFinished: (() -> Unit)? = null

        /** v1.41: 손가락을 누르고 있어 탭이 아직 끝나지 않았는지(이 창을 지우면 탭이 씹힘). */
        fun hasPendingTap(): Boolean = tapGuard.isPending()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val current = item ?: return
            // 어떤 기기에서 창이 상태바 인셋만큼 밀려 있더라도 실제 화면 좌표(원문 OCR 좌표)와
            // 1:1로 맞도록 창의 화면상 원점을 빼고 그립니다.
            getLocationOnScreen(origin)
            canvas.save()
            canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
            if (current.adaptive) {
                // v1.27: 테두리·그림자 없이 원본 배경색으로 깔끔하게 덮습니다.
                boxPaint.shader = null
                boxPaint.color = current.backgroundColor
                canvas.drawRoundRect(
                    current.box, current.cornerRadiusPx, current.cornerRadiusPx, boxPaint
                )
            } else {
                drawSoftShadow(canvas, current.box)
                // v1.33: 다크 카드에 세로 그라데이션을 입혀 유리처럼 보이게 합니다.
                // v1.36: 테마 색·배경 불투명도 적용.
                cardPaint.shader = LinearGradient(
                    current.box.left, current.box.top, current.box.left, current.box.bottom,
                    current.cardTopColor, current.cardBottomColor,
                    Shader.TileMode.CLAMP
                )
                canvas.drawRoundRect(current.box, cardCornerPx, cardCornerPx, cardPaint)
                cardPaint.shader = null
                borderPaint.strokeWidth = edgePx
                borderPaint.color = current.borderColor
                canvas.drawRoundRect(current.box, cardCornerPx, cardCornerPx, borderPaint)
            }
            canvas.save()
            canvas.translate(current.box.left + current.padX, current.box.top + current.padY)
            val original = current.originalLayout
            if (original != null) {
                original.draw(canvas)
                canvas.translate(0f, original.height + originalGapPx)
            }
            current.strokeLayout?.draw(canvas)
            current.layout.draw(canvas)
            canvas.restore()
            canvas.restore()
        }

        /**
         * v1.26의 '카드 탭 복사'를 v1.29 블록 창이 직접 받습니다.
         * 한 번 탭 = 번역문 복사, 길게 누르기 = 원문 복사. 꺼져 있으면 터치를 소비하지 않습니다.
         */
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!tapEnabled && !tapGuard.isPending()) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!tapEnabled) return false
                    // v1.41: 누름만 기록합니다. 여기서 창·히트 영역을 지우면 ACTION_UP 탭이 씹힙니다.
                    tapGuard.onDown(SystemClock.uptimeMillis(), event.rawX, event.rawY)
                    // 탭 도중 블록이 갱신되어도 처음 누른 블록을 그대로 동작하게 고정합니다.
                    pressedBlock = item?.block
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    tapGuard.onMove(event.rawX, event.rawY)
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val action = tapGuard.onUp(SystemClock.uptimeMillis(), event.rawX, event.rawY)
                    val block = pressedBlock
                    pressedBlock = null
                    if (action != BlockTapGuard.Action.NONE && block != null) {
                        onTap(block, action == BlockTapGuard.Action.LONG_PRESS)
                    }
                    onTouchFinished?.invoke()
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    tapGuard.onCancel()
                    pressedBlock = null
                    onTouchFinished?.invoke()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        /**
         * 하드웨어 캔버스에서는 도형에 블러 그림자(setShadowLayer)가 적용되지 않아,
         * 바깥으로 점점 퍼지는 반투명 라운드 사각형을 겹쳐 부드러운 그림자를 흉내 냅니다.
         */
        private fun drawSoftShadow(canvas: Canvas, box: RectF) {
            val baseAlpha = Color.alpha(BlockOverlayStyle.SHADOW)
            if (baseAlpha <= 0) return
            val rgb = BlockOverlayStyle.SHADOW and 0x00FFFFFF
            for (layer in BlockOverlayStyle.SHADOW_LAYERS downTo 1) {
                val grow = shadowSpreadPx * layer
                shadowRect.set(box)
                shadowRect.inset(-grow, -grow)
                shadowRect.offset(0f, shadowOffsetPx * (1f + layer * 0.2f))
                shadowPaint.color = rgb or ((baseAlpha / (layer + 1)) shl 24)
                val radius = cardCornerPx + grow
                canvas.drawRoundRect(shadowRect, radius, radius, shadowPaint)
            }
        }
    }

    /**
     * v1.40: 캡처 제외(SKIP_SCREENSHOT)가 실제로 동작하는지 알아보는 탐침 창 뷰.
     * 왼쪽 절반은 자홍([CaptureExclusionPolicy.PROBE_COLOR_A]), 오른쪽 절반은 청록([PROBE_COLOR_B])으로 칠합니다.
     * 캡처한 프레임에서 이 두 색이 사라졌으면 우리 창이 캡처에서 빠진 것입니다.
     */
    private class ExclusionProbeView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val half = width / 2
            if (half <= 0 || height <= 0) return
            paint.color = 0xFFFF00FE.toInt()
            canvas.drawRect(0f, 0f, half.toFloat(), height.toFloat(), paint)
            paint.color = 0xFF00FEFF.toInt()
            canvas.drawRect(half.toFloat(), 0f, width.toFloat(), height.toFloat(), paint)
        }
    }

    /**
     * v1.30: 접근성 전체 화면 창(`TYPE_ACCESSIBILITY_OVERLAY`)에 모든 번역 상자를 한 번에 그리는 뷰.
     *
     * v1.28의 전체 화면 한 창 그리기와 같은 좌표 방식(창의 화면상 원점을 빼서 원문 OCR 좌표와 1:1)을
     * 쓰되, 이 창은 접근성 서비스의 신뢰 창이라 `FLAG_NOT_TOUCHABLE` 이어도 시스템 alpha 상한(0.8)을
     * 받지 않아 **100% 불투명**으로 그려지고, 터치·스크롤은 화면 전체에서 아래 앱으로 통과합니다.
     */
    private class BlockOverlayView(context: Context) : View(context) {
        private val items = ArrayList<BlockItem>()
        private val origin = IntArray(2)
        private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = BlockOverlayStyle.BACKGROUND
        }
        // v1.33: 다크 카드 그라데이션 전용 Paint
        private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = BlockOverlayStyle.SHADOW
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = BlockOverlayStyle.BORDER
        }
        private val cardCornerPx = context.dp(BlockOverlayStyle.CORNER_DP)
        private val edgePx = context.dp(BlockOverlayStyle.BORDER_DP)
        private val shadowOffsetPx = context.dp(BlockOverlayStyle.SHADOW_OFFSET_DP)
        private val shadowSpreadPx = context.dp(BlockOverlayStyle.SHADOW_SPREAD_DP)
        private val originalGapPx = context.dp(OverlayAppearancePolicy.BILINGUAL_GAP_DP)
        private val shadowRect = RectF()

        fun setItems(newItems: List<BlockItem>) {
            items.clear()
            items.addAll(newItems)
            invalidate()
        }

        /** 그려진 번역 상자들의 화면 좌표 사각형(움직임 숨김 마스크 계산용). */
        fun screenRects(): List<MotionRect> = items.map { item ->
            MotionRect(
                kotlin.math.floor(item.box.left.toDouble()).toInt(),
                kotlin.math.floor(item.box.top.toDouble()).toInt(),
                kotlin.math.ceil(item.box.right.toDouble()).toInt(),
                kotlin.math.ceil(item.box.bottom.toDouble()).toInt()
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            // 창이 상태바 인셋만큼 밀려 있더라도 실제 화면 좌표(원문 OCR 좌표)와 1:1로 맞춥니다.
            getLocationOnScreen(origin)
            canvas.save()
            canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
            for (item in items) {
                if (item.adaptive) {
                    boxPaint.shader = null
                    boxPaint.color = item.backgroundColor
                    canvas.drawRoundRect(
                        item.box, item.cornerRadiusPx, item.cornerRadiusPx, boxPaint
                    )
                } else {
                    drawSoftShadow(canvas, item.box)
                    // v1.33: 다크 카드 그라데이션 · v1.36: 테마 색·불투명도 적용
                    cardPaint.shader = LinearGradient(
                        item.box.left, item.box.top, item.box.left, item.box.bottom,
                        item.cardTopColor, item.cardBottomColor,
                        Shader.TileMode.CLAMP
                    )
                    canvas.drawRoundRect(item.box, cardCornerPx, cardCornerPx, cardPaint)
                    cardPaint.shader = null
                    borderPaint.strokeWidth = edgePx
                    borderPaint.color = item.borderColor
                    canvas.drawRoundRect(item.box, cardCornerPx, cardCornerPx, borderPaint)
                }
                canvas.save()
                canvas.translate(item.box.left + item.padX, item.box.top + item.padY)
                val original = item.originalLayout
                if (original != null) {
                    original.draw(canvas)
                    canvas.translate(0f, original.height + originalGapPx)
                }
                item.strokeLayout?.draw(canvas)
                item.layout.draw(canvas)
                canvas.restore()
            }
            canvas.restore()
        }

        private fun drawSoftShadow(canvas: Canvas, box: RectF) {
            val baseAlpha = Color.alpha(BlockOverlayStyle.SHADOW)
            if (baseAlpha <= 0) return
            val rgb = BlockOverlayStyle.SHADOW and 0x00FFFFFF
            for (layer in BlockOverlayStyle.SHADOW_LAYERS downTo 1) {
                val grow = shadowSpreadPx * layer
                shadowRect.set(box)
                shadowRect.inset(-grow, -grow)
                shadowRect.offset(0f, shadowOffsetPx * (1f + layer * 0.2f))
                shadowPaint.color = rgb or ((baseAlpha / (layer + 1)) shl 24)
                val radius = cardCornerPx + grow
                canvas.drawRoundRect(shadowRect, radius, radius, shadowPaint)
            }
        }
    }

    /** v1.29: 블록 하나를 담을 작은 SAW 창의 LayoutParams. */
    private fun blockWindowParams(
        left: Int,
        top: Int,
        width: Int,
        height: Int
    ): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        // v1.29: FLAG_NOT_TOUCHABLE 을 붙이지 않습니다. 이 플래그와 alpha > 0.8 이면
        // Android 12+ DisplayPolicy 가 창 alpha 를 0.8(maximumObscuringOpacityForTouch)로
        // 깎아 원문이 20% 비쳐 보입니다(b/218777508). 대신 창 프레임을 블록 상자 크기로
        // 작게 잡고 FLAG_NOT_TOUCH_MODAL 을 줍니다 — 상자 밖 터치는 아래 앱으로 그대로 통과하고,
        // 상자 안 터치는 이 창이 받습니다(탭=복사).
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        return WindowManager.LayoutParams(
            width, height, type, flags, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = left
            y = top
            alpha = 1.0f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                fitInsetsSides = 0
            }
        }
    }

    /** 지금 떠 있는 번역 창들의 화면 사각형(화면 변화 감시에서 가릴 칸 계산용). */
    private fun blockScreenRects(): List<MotionRect> {
        val overlay = accessibilityOverlayView
        if (lastRenderMode == OverlayRenderMode.ACCESSIBILITY_OVERLAY && overlay != null) {
            return overlay.screenRects()
        }
        return blockWindows.map { it.screenRect }
    }

    private fun blockSignature(items: List<BlockItem>, styleMode: String, appearanceSignature: String = ""): Long {
        var hash = (styleMode + "|" + appearanceSignature).hashCode().toLong()
        for (item in items) {
            // 미세한 1~3px OCR 흔들림으로 창을 매번 파괴/재생성하지 않도록 4px 단위로 양자화합니다.
            hash = hash * 31 + (item.windowLeft + 2) / 4
            hash = hash * 31 + (item.windowTop + 2) / 4
            hash = hash * 31 + (item.windowWidth + 2) / 4
            hash = hash * 31 + (item.windowHeight + 2) / 4
            hash = hash * 31 + item.block.translated.hashCode()
            hash = hash * 31 + item.block.original.hashCode()
            hash = hash * 31 + item.backgroundColor
            hash = hash * 31 + item.cardTopColor
            hash = hash * 31 + item.cardBottomColor
            hash = hash * 31 + (item.originalLayout?.height ?: 0)
        }
        return hash
    }

    /**
     * v1.29 → v1.40: 블록 수·위치·크기·내용이 바뀌어도 창을 한꺼번에 지우지 않습니다.
     * 앞쪽 창은 제자리에서 갱신하고, 모자란 만큼만 새 창을 추가하고, 남는 창만 떼어
     * 자막이 교체되는 순간의 1프레임 빈틈(깜박임)을 없앱니다.
     */
    private fun updateOrRebuildBlockWindows(items: List<BlockItem>) {
        if (items.isEmpty()) {
            clearBlockWindows()
            return
        }
        val plan = CaptureExclusionPolicy.planWindowReuse(blockWindows.size, items.size)
        for (index in 0 until plan.updateCount) {
            val item = items[index]
            val existing = blockWindows[index]
            val params = existing.params
            val moved = params.x != item.windowLeft || params.y != item.windowTop ||
                params.width != item.windowWidth || params.height != item.windowHeight
            existing.view.item = item
            existing.view.tapEnabled = cardTapEnabled
            existing.view.invalidate()
            if (moved) {
                params.x = item.windowLeft
                params.y = item.windowTop
                params.width = item.windowWidth
                params.height = item.windowHeight
                val updated = runCatching { windowManager.updateViewLayout(existing.view, params) }.isSuccess
                if (!updated) {
                    rebuildBlockWindows(items)
                    return
                }
                blockWindows[index] = BlockWindow(
                    existing.view,
                    params,
                    MotionRect(
                        item.windowLeft, item.windowTop,
                        item.windowLeft + item.windowWidth,
                        item.windowTop + item.windowHeight
                    )
                )
            }
        }
        if (plan.addCount > 0) {
            for (index in plan.updateCount until items.size) {
                addBlockWindow(items[index])
            }
        }
        // v1.42: 남는 창은 제자리 갱신이 끝난 뒤에 맨 뒤부터 뗍니다(남는 창이 새 내용으로 바뀌기 전에
        //   먼저 사라졌다 나타나는 혼합 프레임을 막습니다).
        if (plan.removeCount > 0) {
            for (i in blockWindows.size - 1 downTo plan.updateCount) {
                removeBlockWindowAt(i)
            }
        }
    }

    /**
     * v1.40: 동영상 프레임에 찍히면 안 되는 창(번역 상자·접근성 창·버블)에 캡처 제외를 겁니다.
     * 끝내 적용하지 못하면(미지원 ROM 등) 숨김 폴백으로 안전하게 돌아갑니다.
     */
    private fun applyVideoCaptureExclusion(view: View) {
        CaptureExclusion.applyWhenReady(view) {
            if (videoAuto && videoExclusionAvailable == true) {
                videoExclusionAvailable = false
            }
        }
    }

    /** v1.40: 번역 상자 창 하나를 붙이고 캡처 제외를 겁니다. */
    private fun addBlockWindow(item: BlockItem): Boolean {
        val view = BlockCardView(this) { block, original ->
            copyBlock(block, original = original, total = lastBlocks.size)
        }
        view.item = item
        view.tapEnabled = cardTapEnabled
        val params = blockWindowParams(
            item.windowLeft, item.windowTop, item.windowWidth, item.windowHeight
        )
        val added = runCatching { windowManager.addView(view, params) }.isSuccess
        if (added) {
            if (videoFrameHidden) view.visibility = View.INVISIBLE
            blockWindows.add(
                BlockWindow(
                    view, params,
                    MotionRect(
                        item.windowLeft, item.windowTop,
                        item.windowLeft + item.windowWidth,
                        item.windowTop + item.windowHeight
                    )
                )
            )
            // v1.40: 이 창도 화면 캡처에서 빠지도록 SurfaceControl 캡처 제외를 겁니다.
            applyVideoCaptureExclusion(view)
        }
        return added
    }

    private fun rebuildBlockWindows(items: List<BlockItem>) {
        clearBlockWindows()
        for (item in items) {
            addBlockWindow(item)
        }
    }

    /** v1.41: 블록 창 하나를 뗍니다. 손가락이 누르고 있는 중이면 ACTION_UP 이 끝난 뒤로 미룹니다. */
    private fun removeBlockWindowAt(index: Int) {
        val window = blockWindows.removeAt(index)
        val view = window.view
        if (view.hasPendingTap()) {
            if (!pendingTapRemoval.contains(view)) {
                pendingTapRemoval.add(view)
                view.onTouchFinished = {
                    mainHandler.post {
                        if (pendingTapRemoval.remove(view)) removeOverlayImmediate(view)
                    }
                }
            }
            return
        }
        removeOverlayImmediate(view)
    }

    private fun clearBlockWindows() {
        for (window in blockWindows) removeOverlayImmediate(window.view)
        blockWindows.clear()
        // v1.41: 탭 종료를 기다리던 창도 함께 정리합니다.
        for (view in pendingTapRemoval) removeOverlayImmediate(view)
        pendingTapRemoval.clear()
    }

    /** v1.30: '카드 복사' 설정을 바꾸면 블록 창 탭 처리와 렌더 방식(접근성/블록 창)을 함께 갱신합니다. */
    private fun refreshBlockTapEnabled() {
        for (window in blockWindows) window.view.tapEnabled = cardTapEnabled
        val blocks = lastBlocks
        if (blocks.isNotEmpty()) showBlocks(blocks)
    }

    // ------------------------------------------------------- result panel

    private fun showResult(text: String, footer: String? = null, original: String? = null) {
        removeOverlayImmediate(resultView)
        resultView = null
        hideStatus()
        updateBubbleState()
        val appearanceNow = AppearanceStore.load(videoPrefs())
        appearance = appearanceNow
        val state = ResultViewState(original, text)
        val shadowPad = dpInt(FloatingUiSpec.PANEL_SHADOW_PAD_DP.toFloat())
        val panelColors = OverlayAppearancePolicy.cardColors(appearanceNow.theme, 96)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // v1.33: 다크 글래스 세로 그라데이션 + 그림자 + 얇은 하이라이트 테두리
            // v1.36: 선택한 테마 색을 반영합니다.
            background = panelBackground(
                dp(22f),
                if (appearanceNow.theme == OverlayThemes.LIGHT) 0xFFFFFFFF.toInt() else panelColors.top,
                if (appearanceNow.theme == OverlayThemes.LIGHT) 0xFFF1F5F9.toInt() else panelColors.bottom,
                panelColors.border,
                dp(1f)
            )
            elevation = dp(16f)
            setPadding(dpInt(20f), dpInt(18f), dpInt(20f), dpInt(14f))
        }
        val lightPanel = appearanceNow.theme == OverlayThemes.LIGHT
        val textColor = if (lightPanel) 0xFF0F172A.toInt() else FloatingUiSpec.COL_TEXT
        val dimColor = if (lightPanel) 0xFF475569.toInt() else FloatingUiSpec.COL_TEXT_DIM
        val accentColor = panelColors.accent
        val headerView = TextView(this).apply {
            this.text = state.header()
            setTextColor(dimColor)
            textSize = 12f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpInt(2f), 0, dpInt(2f), 0)
            addView(FrameLayout(context).apply {
                background = gradientDrawable(
                    FloatingUiSpec.COL_INDIGO_DEEP, FloatingUiSpec.COL_SKY, dp(11f)
                )
                addView(MenuIconView(context).apply {
                    kind = MenuIconKind.TEXT
                    color = 0xFFFFFFFF.toInt()
                }, FrameLayout.LayoutParams(dpInt(17f), dpInt(17f), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dpInt(32f), dpInt(32f)).apply { marginEnd = dpInt(10f) })
            addView(headerView, LinearLayout.LayoutParams(0, WindowManager.LayoutParams.WRAP_CONTENT, 1f))
        }
        // v1.36: 원문 함께 보기 — 원문과 번역문을 한 화면에 동시에 보여 줍니다.
        val showBoth = appearanceNow.bilingual &&
            !original.isNullOrBlank() && original.trim() != text.trim()
        val bodyView = TextView(this).apply {
            this.text = state.currentText()
            setTextColor(textColor)
            textSize = 16f
            setLineSpacing(dp(4f), 1f)
            setPadding(0, dpInt(12f), 0, dpInt(6f))
            setTextIsSelectable(true)
        }
        // v1.33: 원문↔번역 전환을 머리글 오른쪽 알약 버튼으로 옮겨 아래 버튼 줄이 좁은 화면에서도 넘치지 않게 합니다.
        if (!showBoth && state.canToggle) {
            val swap: TextView = TextView(this).apply {
                this.text = state.toggleLabel()
                textSize = 11.5f
                gravity = Gravity.CENTER
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(accentColor)
                setPadding(dpInt(10f), dpInt(5f), dpInt(10f), dpInt(5f))
                background = rippleBackground(
                    0x14FFFFFF, dp(13f), 0x33FFFFFF, 0x3360A5FA, dp(1f)
                )
                isClickable = true
            }
            swap.setOnClickListener {
                if (!state.toggle()) return@setOnClickListener
                bodyView.text = state.currentText()
                headerView.text = state.header()
                swap.text = state.toggleLabel()
            }
            headerRow.addView(swap)
        }
        panel.addView(headerRow)
        if (showBoth) {
            panel.addView(TextView(this).apply {
                this.text = "원문 · ${LanguageCatalog.displayName(AutoLanguageGuard.resolve(ProjectionHolder.config.sourceLang, original.orEmpty()))}"
                setTextColor(dimColor)
                textSize = 11f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, dpInt(10f), 0, 0)
            })
            panel.addView(TextView(this).apply {
                this.text = original
                setTextColor(dimColor)
                textSize = 13.5f
                setLineSpacing(dp(3f), 1f)
                setPadding(0, dpInt(4f), 0, dpInt(8f))
                setTextIsSelectable(true)
            })
            panel.addView(View(this).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(0x00FFFFFF, 0x33FFFFFF, 0x00FFFFFF)
                )
                layoutParams = LinearLayout.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, dpInt(1f)
                ).apply { setMargins(0, 0, 0, dpInt(8f)) }
            })
            panel.addView(TextView(this).apply {
                this.text = "번역 · ${LanguageCatalog.displayName(ProjectionHolder.config.targetLang)}"
                setTextColor(accentColor)
                textSize = 11f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
        }
        panel.addView(bodyView)
        if (footer != null) {
            panel.addView(TextView(this).apply {
                this.text = footer
                setTextColor(dimColor)
                textSize = 11.5f
                setPadding(0, 0, 0, dpInt(8f))
            })
        }
        // v1.36: 읽어주기(TTS) · 단어장 저장 버튼을 두 줄로 나눠 좁은 화면에서도 넘치지 않게 합니다.
        panel.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dpInt(10f), 0, 0)
            addView(resultAction("다시 번역", primary = false) {
                capture(lastRegion, force = true, rememberRegion = false)
            }, LinearLayout.LayoutParams(0, dpInt(40f), 1f))
            addView(resultAction("복사", primary = false) {
                val body = state.currentText()
                val clipboard = getSystemService(ClipboardManager::class.java)
                clipboard?.setPrimaryClip(ClipData.newPlainText(state.copyLabel(), body))
                showStatus("${state.copyLabel()}을 복사했습니다", autoHideMs = 1_500)
            }, LinearLayout.LayoutParams(0, dpInt(40f), 1f).apply { marginStart = dpInt(6f) })
            addView(resultAction("읽기", primary = false) {
                speakTranslation(text, ProjectionHolder.config.targetLang)
                showStatus(SpeechTextPolicy.READ_MESSAGE, autoHideMs = 1_400)
            }, LinearLayout.LayoutParams(0, dpInt(40f), 1f).apply { marginStart = dpInt(6f) })
        })
        panel.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dpInt(6f), 0, 0)
            addView(resultAction("단어장 저장", primary = false) {
                memoBook.add(
                    original.orEmpty(),
                    text,
                    source = "전체 화면",
                    atMs = System.currentTimeMillis()
                )
                persistMemo()
                showStatus("단어장에 저장했습니다 · 메뉴의 단어장·메모에서 볼 수 있습니다", autoHideMs = 1_900)
            }, LinearLayout.LayoutParams(0, dpInt(40f), 1f))
            addView(resultAction("닫기", primary = true) {
                removeOverlayImmediate(resultView)
                resultView = null
            }, LinearLayout.LayoutParams(0, dpInt(40f), 1f).apply { marginStart = dpInt(6f) })
        })
        // v1.33: 내용이 길면 화면 높이 안에서 스크롤되도록 ScrollView + 그림자 여백으로 감쌉니다.
        val scroll = ScrollView(this).apply {
            isFillViewport = false
            clipToPadding = false
            setPadding(shadowPad, shadowPad, shadowPad, shadowPad)
            addView(
                panel,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        val widthPx = (physicalDisplaySize().x * 0.9f).toInt().coerceAtLeast(dpInt(240f))
        val params = overlayParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
        }
        try {
            windowManager.addView(scroll, params)
            resultView = scroll
            CaptureExclusion.applyWhenReady(scroll)
            scroll.post {
                if (resultView !== scroll) return@post
                val screen = physicalDisplaySize()
                val maxHeight = PanelLayoutPolicy.maxHeight(
                    screen.y, PanelLayoutPolicy.RESULT_MAX_RATIO, dpInt(200f)
                )
                if (PanelLayoutPolicy.needsScroll(scroll.height, maxHeight)) {
                    params.height = maxHeight
                    runCatching { windowManager.updateViewLayout(scroll, params) }
                }
            }
        } catch (_: RuntimeException) {
            resultView = null
        }
    }

    /** 결과 카드의 알약 버튼. 레이아웃 params 는 호출 쪽이 정합니다. */
    private fun resultAction(label: String, primary: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 12.5f
            gravity = Gravity.CENTER
            maxLines = 1
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(if (primary) 0xFFFFFFFF.toInt() else FloatingUiSpec.COL_TEXT)
            setPadding(dpInt(8f), 0, dpInt(8f), 0)
            // v1.33: 주요 버튼은 짙은 인디고→블루 그라데이션, 보조 버튼은 반투명 유리 알약
            background = if (primary) {
                gradientRippleBackground(
                    FloatingUiSpec.COL_BLUE_DEEP, FloatingUiSpec.COL_INDIGO_DEEP,
                    dp(16f), 0x40FFFFFF
                )
            } else {
                rippleBackground(
                    0x14FFFFFF, dp(16f), 0x33FFFFFF, FloatingUiSpec.COL_CARD_STROKE, dp(1f)
                )
            }
            if (primary) elevation = dp(SettingsLayoutSpec.BUTTON_ELEVATION_DP)
            isClickable = true
            setOnClickListener { onClick() }
        }

    /** 플로팅 버튼·번역 상자·화면 공유를 모두 정리하고 서비스를 완전히 종료합니다. */
    private fun exitService() {
        exiting = true
        mainHandler.removeCallbacks(videoTickRunnable)
        mainHandler.removeCallbacks(videoOcrTimeoutRunnable)
        if (videoAuto) stopVideoMode(announce = false)
        videoGate.cancel()
        cancelVideoWaiter()
        gate.cancel()
        cancelActiveFrameWaiter()
        mainHandler.removeCallbacks(captureTimeoutRunnable)
        unregisterDisplayListener()
        stopMotionWatch()
        motionTracker.reset()
        bubbleTaps.cancel()
        mainHandler.removeCallbacks(bubbleTapRunnable)
        pinned = false
        hideHistoryPanel()
        hideMemoPanel()
        clearBlockWindows()
        hideAccessibilityOverlay()
        lastRenderMode = null
        blockOverlaySignature = 0
        TranslationAccessibilityService.setStateListener(null)
        persistCache()
        persistMemo()
        persistBubbleState()
        cancelBubbleAnimator()
        runCatching { speaker?.shutdown() }
        speaker = null
        mainHandler.removeCallbacksAndMessages(null)
        pendingBlockRender = null
        blockRenderQueued = false
        lastBlocks = emptyList()
        hideStatus()
        removeMenu()
        releaseExclusionProbeView()
        listOf(floatButton, regionView, resultView, statusView).forEach { view ->
            removeOverlayImmediate(view)
        }
        floatButton = null
        menuView = null
        regionView = null
        resultView = null
        statusView = null
        capturing = false
        blockAnchorGrid = null
        motionVisible = null
        releaseScreenRefresh()
        releaseDisplay()
        runCatching { ProjectionHolder.projection?.stop() }
        ProjectionHolder.projection = null
        isRunning = false
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        exiting = true
        isRunning = false
        capturing = false
        mainHandler.removeCallbacks(videoTickRunnable)
        mainHandler.removeCallbacks(videoOcrTimeoutRunnable)
        if (videoAuto) stopVideoMode(announce = false)
        videoGate.cancel()
        cancelVideoWaiter()
        gate.cancel()
        cancelActiveFrameWaiter()
        mainHandler.removeCallbacks(captureTimeoutRunnable)
        unregisterDisplayListener()
        stopMotionWatch()
        motionTracker.reset()
        bubbleTaps.cancel()
        mainHandler.removeCallbacks(bubbleTapRunnable)
        hideHistoryPanel()
        hideMemoPanel()
        clearBlockWindows()
        hideAccessibilityOverlay()
        lastRenderMode = null
        blockOverlaySignature = 0
        TranslationAccessibilityService.setStateListener(null)
        persistCache()
        persistMemo()
        persistBubbleState()
        cancelBubbleAnimator()
        runCatching { speaker?.shutdown() }
        speaker = null
        mainHandler.removeCallbacksAndMessages(null)
        pendingBlockRender = null
        blockRenderQueued = false
        lastBlocks = emptyList()
        releaseScreenRefresh()
        releaseDisplay()
        listOf(floatButton, menuView, regionView, resultView, statusView).forEach { view ->
            removeOverlayImmediate(view)
        }
        floatButton = null
        menuView = null
        regionView = null
        resultView = null
        statusView = null
        runCatching { ProjectionHolder.projection?.stop() }
        ProjectionHolder.projection = null
        captureHandler.removeCallbacksAndMessages(null)
        captureThread.quitSafely()
        super.onDestroy()
    }

    companion object {
        /** 화면 번역 서비스가 살아 있는지(MainActivity 가 세션 유지 판단에 씁니다). */
        @Volatile
        var isRunning: Boolean = false

        /** 화면 공유 권한 없이 서비스만 다시 깨워 플로팅 버튼·설정을 반영할 때 쓰는 액션. */
        const val ACTION_REFRESH = "com.dsa.test02.ACTION_REFRESH"

        /** 오버레이를 숨긴 뒤 합성기가 새 프레임을 만들 시간 — [FrameCapturePolicy] 와 같은 값. */
        private const val BLOCK_RENDER_INTERVAL_MS = 100L
        private const val ACTION_STOP = "com.dsa.test02.ACTION_STOP"

        /** 알림 채널 id. 기존 사용자의 채널 설정을 유지하려고 값을 그대로 둡니다. */
        private const val NOTIFICATION_CHANNEL_ID = "capture"

        /** v1.26: 번역 캐시 저장 키(SharedPreferences `tr_prefs`). */
        const val KEY_CACHE = "translate_cache"

        /** v1.26: 카드 탭 복사 켜짐/꺼짐 키. */
        const val KEY_CARD_TAP = "card_tap_copy"

        /**
         * 카드 탭 복사 기본값.
         *
         * 카드마다 투명 터치 창을 얹으면 그 자리에서 시작한 **스크롤·탭이 그 창에 먹힙니다**
         * (v1.25까지는 번역 상자가 터치를 통과시켜 아래 앱을 그대로 조작할 수 있었습니다).
         * 그래서 기본은 꺼 두고, 메뉴의 `카드 복사` 칩으로 켰을 때만 동작하게 합니다.
         */
        const val DEFAULT_CARD_TAP = false

        /** 최근 번역 기록 창에 한 번에 보여 줄 줄 수. */
        private const val MAX_HISTORY_ROWS = 8

        /** v1.36: 단어장·메모 저장 키(JSON)와 한 번에 보여 줄 줄 수. */
        const val KEY_MEMO_BOOK = "memo_book_v136"
        private const val MAX_MEMO_ROWS = 6

        /** v1.36: 플로팅 버블 위치·가장자리·접힘 상태 저장 키. */
        private const val KEY_BUBBLE_X = "bubble_x_v136"
        private const val KEY_BUBBLE_Y = "bubble_y_v136"
        private const val KEY_BUBBLE_COLLAPSED = "bubble_collapsed_v136"
        private const val KEY_BUBBLE_EDGE = "bubble_edge_v136"
    }
}
