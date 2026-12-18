package com.dsa.test02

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
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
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
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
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
    private var menuView: LinearLayout? = null
    private var regionView: RegionView? = null
    private var resultView: ScrollView? = null
    // v1.29: 번역 블록마다 작은 창 하나(전체 화면 창 + NOT_TOUCHABLE 은 시스템이 알파를 0.8로 깎음)
    private val blockWindows = ArrayList<BlockWindow>()
    private var blockOverlaySignature = 0L
    // v1.30: 접근성 서비스가 연결되고 '카드 복사'가 꺼져 있으면 전체 화면 한 창(TYPE_ACCESSIBILITY_OVERLAY)
    private var accessibilityOverlayView: BlockOverlayView? = null
    private var lastRenderMode: OverlayRenderMode? = null
    private val accessibilityStateListener: () -> Unit = {
        mainHandler.post { onAccessibilityStateChanged() }
    }
    private var statusView: TextView? = null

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

    // 원문 위치 번역 상자가 화면에 떠 있는 동안 화면 변화(스크롤·화면 전환)를 감지하기 위한 상태
    private var blockAnchorGrid: LuminanceGrid? = null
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

    // 같은 화면을 다시 번역할 때 OCR·번역을 건너뛰기 위한 지문/결과 캐시
    private var lastFingerprint = 0L
    private var hasFingerprint = false
    private var cachedRegion: Rect? = null
    private var cachedBlockMode = false
    private var cachedBlocks: List<TranslatedBlock>? = null
    private var cachedText: String? = null
    private var pendingBlockRender: List<TranslatedBlock>? = null
    private var blockRenderQueued = false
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
                hasFingerprint = false
                cachedBlocks = null
                cachedText = null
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
        if (intent?.action == ACTION_REFRESH) {
            floatButton?.visibility = View.VISIBLE
        }
        if (floatButton == null) showFloatButton()
        updateBubbleState()
        Translator.preload()
        isRunning = true
        return START_NOT_STICKY
    }

    private fun onProjectionStopped(stopped: MediaProjection) {
        // 이전 세션의 늦은 콜백이 새 세션을 지우지 않도록 합니다.
        if (CaptureSessionPolicy.isStaleCallback(ProjectionHolder.projection, stopped)) return
        if (exiting) return
        ProjectionHolder.projection = null
        releaseDisplay()
        mainHandler.post {
            if (exiting) return@post
            floatButton?.visibility = View.VISIBLE
            updateBubbleState()
            showStatus("화면 공유가 끝났습니다. 번역 버튼을 누르면 다시 허용할 수 있습니다.", autoHideMs = 4_000)
        }
    }

    // ------------------------------------------------------------ overlays

    private fun overlayParams(
        width: Int,
        height: Int,
        extraFlags: Int = 0,
        fullScreen: Boolean = false
    ): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or extraFlags or
            (if (fullScreen) WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS else 0)
        return WindowManager.LayoutParams(
            width, height, type,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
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
        (menuStateView)?.text = FloatingUiSpec.statusLabel(state)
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
        val marginPx = dpInt(FloatingUiSpec.BUBBLE_MARGIN_DP.toFloat())
        val screen = physicalDisplaySize()
        val params = overlayParams(sizePx, sizePx).apply {
            gravity = Gravity.TOP or Gravity.START
            x = marginPx
            y = (screen.y * 0.32f).toInt().coerceAtMost(screen.y - sizePx - marginPx)
        }
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var longPressed = false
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
                    dragging = false
                    longPressed = false
                    view.isPressed = true
                    mainHandler.postDelayed(longPressRunnable, BubbleGestureSpec.LONG_PRESS_MS)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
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
                    if (dragging) {
                        // 손을 떼면 화면 가장자리로 살짝 붙입니다(가장자리 스냅).
                        val settled = FloatingUiSpec.settle(
                            params.x, params.y, sizePx, sizePx, screen.x, screen.y,
                            marginPx, dpInt(FloatingUiSpec.BUBBLE_EDGE_SNAP_DP.toFloat())
                        )
                        params.x = settled.x
                        params.y = settled.y
                        runCatching { windowManager.updateViewLayout(bubble, params) }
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
        } catch (e: RuntimeException) {
            floatButton = null
            bubbleParams = null
            toast("플로팅 버튼 실패: ${e.message}")
        }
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
        val corner = dp(FloatingUiSpec.MENU_CORNER_DP)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBackground(
                FloatingUiSpec.COL_CARD, corner,
                FloatingUiSpec.COL_CARD_STROKE, dp(FloatingUiSpec.OVERLAY_STROKE_DP)
            )
            elevation = dp(14)
            setPadding(dpInt(8f), dpInt(10f), dpInt(8f), dpInt(8f))
        }
        card.addView(menuHeader())
        // v1.24: 상단에 다시 보기·고정을 둡니다. v1.26: 최근 기록과 토글 칩 추가.
        card.addView(recallRow())
        card.addView(historyRow())
        card.addView(toggleChipsRow())
        card.addView(menuDivider())
        card.addView(menuRow(MenuIconKind.FULL, "전체 화면 번역") {
            removeMenu(); capture(null, force = true)
        })
        card.addView(menuRow(MenuIconKind.AREA, "부분 화면 번역") {
            removeMenu(); selectRegion()
        })
        card.addView(menuRow(MenuIconKind.TEXT, "원문 위치에 표시") {
            removeMenu(); blockMode = true; capture(null, force = true)
        })
        card.addView(menuRow(MenuIconKind.CLEAR, "번역 상자 지우기") {
            removeMenu(); clearBlocks()
        })
        card.addView(menuRow(MenuIconKind.SETTINGS, "언어·엔진 설정") {
            removeMenu()
            runCatching {
                startActivity(
                    Intent(this@CaptureService, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            }
        })
        card.addView(menuDivider())
        card.addView(menuRow(MenuIconKind.POWER, "완전 종료", FloatingUiSpec.COL_CORAL) {
            removeMenu(); exitService()
        })
        card.addView(menuRow(MenuIconKind.CLOSE, "닫기") { removeMenu() })

        val params = overlayParams(menuWidthPx, WindowManager.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.START
            val bubble = bubbleParams
            x = bubble?.x ?: 24
            y = bubble?.y ?: 420
        }
        try {
            windowManager.addView(card, params)
            menuView = card
            floatButton?.menuOpen = true
            updateBubbleState()
            // 실제 높이를 잰 뒤 버블 옆으로 자리를 잡습니다(가장자리에서는 반대쪽).
            card.post {
                if (menuView !== card) return@post
                val bubble = bubbleParams
                val sizePx = dpInt(FloatingUiSpec.BUBBLE_SIZE_DP.toFloat())
                val screen = physicalDisplaySize()
                val position = FloatingUiSpec.menuPosition(
                    bubble = FloatingUiSpec.Position(bubble?.x ?: 0, bubble?.y ?: 0),
                    bubbleSize = sizePx,
                    menuWidth = if (card.width > 0) card.width else menuWidthPx,
                    menuHeight = if (card.height > 0) card.height else sizePx * 8,
                    screenWidth = screen.x,
                    screenHeight = screen.y,
                    gapPx = dpInt(FloatingUiSpec.MENU_GAP_DP.toFloat()),
                    marginPx = dpInt(FloatingUiSpec.MENU_MARGIN_DP.toFloat())
                )
                params.x = position.x
                params.y = position.y
                runCatching { windowManager.updateViewLayout(card, params) }
            }
        } catch (_: RuntimeException) {
            menuView = null
            menuStateView = null
        }
    }

    /** 메뉴 맨 위: 앱 이름·현재 상태 칩과, 지금 엔진·언어 요약(v1.26). */
    private fun menuHeader(): View {
        val chip = TextView(this).apply {
            text = FloatingUiSpec.statusLabel(bubbleState())
            setTextColor(FloatingUiSpec.COL_TEXT_DIM)
            textSize = MenuStyle.CHIP_SP
            setPadding(dpInt(8f), dpInt(3f), dpInt(8f), dpInt(3f))
            background = roundedBackground(0x1FFFFFFF, dp(9f))
        }
        menuStateView = chip
        val config = ProjectionHolder.config
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpInt(8f), dpInt(2f), dpInt(6f), dpInt(6f))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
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
                setPadding(0, dpInt(3f), 0, 0)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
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
        val icon = MenuIconView(this).apply {
            this.kind = kind
            color = if (value) FloatingUiSpec.COL_SKY else FloatingUiSpec.COL_TEXT
        }
        val text = TextView(this).apply {
            this.text = label
            textSize = MenuStyle.CHIP_SP
            maxLines = 1
            setTextColor(if (value) FloatingUiSpec.COL_SKY else FloatingUiSpec.COL_TEXT)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpInt(9f), 0, dpInt(9f), 0)
            background = rippleBackground(
                if (value) MenuStyle.CHIP_ON_BG else MenuStyle.CHIP_OFF_BG,
                dp(14f),
                0x2EFFFFFF
            )
            isClickable = true
            addView(icon, LinearLayout.LayoutParams(dpInt(16f), dpInt(16f)).apply {
                marginEnd = dpInt(6f)
            })
            addView(text, LinearLayout.LayoutParams(0, WindowManager.LayoutParams.WRAP_CONTENT, 1f))
            layoutParams = LinearLayout.LayoutParams(
                0, dpInt(FloatingUiSpec.MENU_ROW_HEIGHT_DP - 10f), 1f
            )
            setOnClickListener {
                value = !value
                background = rippleBackground(
                    if (value) MenuStyle.CHIP_ON_BG else MenuStyle.CHIP_OFF_BG,
                    dp(14f),
                    0x2EFFFFFF
                )
                icon.color = if (value) FloatingUiSpec.COL_SKY else FloatingUiSpec.COL_TEXT
                text.setTextColor(if (value) FloatingUiSpec.COL_SKY else FloatingUiSpec.COL_TEXT)
                onToggle(value)
            }
        }
    }

    private fun menuDivider(): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, dpInt(1f)
        ).apply { setMargins(dpInt(10f), dpInt(6f), dpInt(10f), dpInt(6f)) }
        setBackgroundColor(0x1AFFFFFF)
    }

    private fun menuRow(
        kind: MenuIconKind,
        label: String,
        accent: Int? = null,
        tint: Int? = null,
        dimmed: Boolean = false,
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
            addView(icon, LinearLayout.LayoutParams(dpInt(20f), dpInt(20f)).apply {
                marginEnd = dpInt(10f)
            })
            addView(TextView(context).apply {
                text = label
                setTextColor(shown)
                textSize = 13.5f
                maxLines = 1
            })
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

    private fun toast(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    }

    /** 인식·번역 상태를 화면 아래에 잠깐 띄웁니다(터치 통과). */
    private fun showStatus(text: String, autoHideMs: Long = 0L) {
        removeOverlay(statusView)
        statusView = null
        val view = TextView(this).apply {
            this.text = text
            setTextColor(FloatingUiSpec.COL_TEXT)
            textSize = 12.5f
            setPadding(dpInt(18f), dpInt(9f), dpInt(18f), dpInt(9f))
            gravity = Gravity.CENTER
            background = roundedBackground(
                0xE6121826.toInt(), dp(FloatingUiSpec.STATUS_CORNER_DP),
                FloatingUiSpec.COL_OVERLAY_STROKE, dp(1f)
            )
            elevation = dp(10)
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
            windowManager.addView(view, params)
            statusView = view
            if (autoHideMs > 0L) {
                mainHandler.postDelayed({
                    if (statusView === view) {
                        removeOverlay(view)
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

    // ------------------------------------------------------ region picking

    private inner class RegionView(context: Context) : View(context) {
        private var startX = 0f
        private var startY = 0f
        private var endX = 0f
        private var endY = 0f
        private var dragging = false
        private val selection = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0x14FFFFFF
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
        private val hintBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD9121826.toInt() }
        private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = FloatingUiSpec.COL_TEXT
            textSize = dp(14f)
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
            } else {
                val text = "번역할 영역을 드래그하세요"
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
                    removeOverlay(this)
                    regionView = null
                    if (event.action == MotionEvent.ACTION_UP && rect.width() > 40 && rect.height() > 40) {
                        capture(rect, force = true)
                    }
                }
            }
            return true
        }
    }

    private fun selectRegion() {
        val view = RegionView(this)
        regionView = view
        val size = physicalDisplaySize()
        val params = overlayParams(size.x, size.y, fullScreen = true)
        try {
            windowManager.addView(view, params)
        } catch (_: RuntimeException) {
            regionView = null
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
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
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
        private val onFrame: (Image?) -> Unit
    ) {
        private val policy = FrameCapturePolicy()
        private val finished = AtomicBoolean(false)

        private val onImageAvailable =
            ImageReader.OnImageAvailableListener { grab() }

        private val onTimeout = Runnable {
            if (finished.get()) return@Runnable
            when (policy.onTimeout()) {
                FrameCapturePolicy.Action.REFRESH_AND_RETRY -> waitAgain(refresh = true)
                FrameCapturePolicy.Action.RETRY_LATER -> waitAgain(refresh = false)
                else -> finish(null)
            }
        }

        fun start() {
            captureHandler.post {
                if (finished.get()) return@post
                runCatching { reader.setOnImageAvailableListener(onImageAvailable, captureHandler) }
                // v1.32: 가린 뒤 SETTLE 시간 동안 큐에 남아 있던 프레임(오버레이가 찍힌 것 포함)을
                // 모두 버립니다. 그런 다음 강제 리프레시로 지금 화면의 새 프레임 한 장을 만듭니다.
                // (v1.25의 "가린 뒤 큐를 비우면 정지 화면의 한 장을 잃는다" 문제는 바로 이어서
                //  requestScreenRefresh 를 요청하므로 해결됩니다.)
                drainReader()
                if (finished.get()) return@post
                waitAgain(refresh = true)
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
                waitAgain(refresh = false)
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
            if (refresh) requestScreenRefresh()
            policy.onWaitStarted()
            captureHandler.postDelayed(onTimeout, policy.timeoutMs(freshReader))
        }

        private fun finish(image: Image?) {
            if (!finished.compareAndSet(false, true)) {
                image?.close()
                return
            }
            captureHandler.removeCallbacks(onTimeout)
            runCatching { reader.setOnImageAvailableListener(null, null) }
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

    private fun imageToBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val width = image.width
        val height = image.height
        val rowPadding = rowStride - pixelStride * width
        val paddedWidth = width + rowPadding / pixelStride
        val raw = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        // 버퍼 위치가 앞서 실패한 변환 때문에 밀려 있을 수 있어 되감고 복사합니다.
        runCatching { plane.buffer.rewind() }
        raw.copyPixelsFromBuffer(plane.buffer)
        if (rowPadding == 0) return raw
        val cropped = Bitmap.createBitmap(raw, 0, 0, width, height)
        if (cropped !== raw) raw.recycle()
        return cropped
    }

    // ------------------------------------------------------------- capture

    private fun capture(region: Rect?, force: Boolean = true, rememberRegion: Boolean = true) {
        val blockRequest = blockMode
        blockMode = false
        if (capturing) {
            // v1.26: 조용히 무시하지 않고 지금 무엇이 진행 중인지 알려 줍니다.
            showStatus("번역 중입니다 · 끝난 뒤 다시 눌러 주세요", autoHideMs = 1_600)
            return
        }
        if (ProjectionHolder.projection == null) {
            requestProjectionFromUser()
            return
        }
        // v1.26: 새 요청 토큰. 이전 요청의 늦은 콜백은 이 토큰이 아니면 무시됩니다.
        val token = gate.begin()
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
                    FrameWaiter(reader, freshReader = !hadReader, hiddenAtNanos = hiddenAtNanos) { image ->
                        handleFrame(image, region, config, blockRequest, force, token)
                    }.start()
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
        restoreChromeAfterCapture()
        updateBubbleState()
        showStatus("번역이 응답하지 않아 취소했습니다 · 다시 시도해 주세요", autoHideMs = 2_600)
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
        val sizePx = dpInt(FloatingUiSpec.BUBBLE_SIZE_DP.toFloat())
        val screen = physicalDisplaySize()
        val moved = FloatingUiSpec.clamp(
            params.x, params.y, sizePx, sizePx, screen.x, screen.y,
            dpInt(FloatingUiSpec.BUBBLE_MARGIN_DP.toFloat())
        )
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
        val offsetX = region?.left ?: 0
        val offsetY = region?.top ?: 0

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
            Translator.recognizeLines(target, config.sourceLang) { lines, ocrMs ->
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
                Translator.translateBlocks(
                    shifted,
                    config,
                    onUpdate = { blocks, _ ->
                        if (blocks.isNotEmpty() && gate.isCurrent(token)) scheduleBlocks(blocks)
                    },
                    onDone = { blocks, failures, translateMs ->
                        // v1.26: 이미 새 요청·화면 변경으로 취소된 캡처라면 화면을 건드리지 않습니다.
                        if (!gate.isCurrent(token)) return@translateBlocks
                        cachedBlocks = blocks
                        pendingBlockRender = null
                        finishCapture(token)
                        if (blocks.isNotEmpty()) {
                            // v1.24: 지워지거나 닫혀도 바로 다시 볼 수 있게 마지막 성공 번역을 기억합니다.
                            recall.recordBlocks(blocks, blocks.size, SystemClock.uptimeMillis())
                            // v1.26: 최근 번역 기록에도 쌓아 두고, 캐시를 디스크에 남깁니다.
                            history.addBlocks(blocks, SystemClock.uptimeMillis())
                            persistCache()
                        }
                        mainHandler.post {
                            if (!gate.isCurrent(token)) return@post
                            if (blocks.isEmpty()) {
                                val message = TranslateOutcome.blocksMessage(0, failures)
                                showResult(message)
                                if (recall.isAvailable) {
                                    showStatus("방금 번역은 버블 길게 누르기로 다시 볼 수 있습니다", autoHideMs = 2_400)
                                }
                            } else {
                                showBlocks(blocks)
                                val note = TranslateOutcome.partialNote(failures, shifted.size)
                                val line = statusText(ocrMs, translateMs, blocks.size, failures)
                                showStatus(
                                    if (note.isEmpty()) line else "$line · $note",
                                    autoHideMs = 2_500
                                )
                                armMotionWatch()
                            }
                        }
                    }
                )
            }
        } else {
            mainHandler.post { if (gate.isCurrent(token)) showStatus("인식 중...") }
            Translator.recognizeText(target, config.sourceLang) { text, ocrMs ->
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
                    if (translated.isNotBlank()) {
                        recall.recordText(translated, SystemClock.uptimeMillis())
                        history.addText(translated, text, SystemClock.uptimeMillis())
                        persistCache()
                    }
                    mainHandler.post {
                        if (!gate.isCurrent(token)) return@post
                        showResult(
                            translated,
                            statusText(ocrMs, translateMs, 0, 0),
                            original = text
                        )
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
        val items = planBlockItems(blocks, width, styleMode)
        val signature = blockSignature(items, styleMode)
        // v1.30: 접근성 서비스 + 카드 복사 꺼짐 → 전체 화면 접근성 창(100% 불투명 + 스크롤 통과).
        // 그 밖의 경우는 v1.29 블록별 작은 창으로 자동 폴백합니다.
        val mode = OverlayRenderPolicy.choose(
            accessibilityRunning = TranslationAccessibilityService.isRunning(),
            cardCopyEnabled = cardTapEnabled
        )
        val modeChanged = lastRenderMode != mode
        if (mode == OverlayRenderMode.ACCESSIBILITY_OVERLAY) {
            clearBlockWindows()
            if (modeChanged || signature != blockOverlaySignature || accessibilityOverlayView == null) {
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
            }
            lastRenderMode = OverlayRenderMode.ACCESSIBILITY_OVERLAY
        } else {
            hideAccessibilityOverlay()
            if (modeChanged || signature != blockOverlaySignature || blockWindows.isEmpty()) {
                rebuildBlockWindows(items)
            }
            lastRenderMode = OverlayRenderMode.PER_BLOCK_WINDOW
        }
        blockOverlaySignature = signature
        lastBlocks = blocks
        hideStatus()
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

    // ------------------------------------------------------- history (v1.26)

    private fun hideHistoryPanel() {
        removeOverlayImmediate(historyPanel)
        historyPanel = null
    }

    /**
     * v1.26: 최근 번역 기록 창. 한 줄을 누르면 번역문, 길게 누르면 원문을 복사합니다.
     */
    private fun showHistoryPanel() {
        hideHistoryPanel()
        if (history.isEmpty) {
            showStatus("최근 번역 기록이 없습니다 · 먼저 한 번 번역해 주세요", autoHideMs = 2_000)
            return
        }
        val now = SystemClock.uptimeMillis()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBackground(
                FloatingUiSpec.COL_CARD, dp(22f),
                FloatingUiSpec.COL_CARD_STROKE, dp(1f)
            )
            elevation = dp(16)
            setPadding(dpInt(16f), dpInt(16f), dpInt(16f), dpInt(10f))
        }
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpInt(4f), 0, dpInt(4f), dpInt(6f))
            addView(MenuIconView(context).apply {
                kind = MenuIconKind.HISTORY
                color = FloatingUiSpec.COL_SKY
            }, LinearLayout.LayoutParams(dpInt(18f), dpInt(18f)).apply { marginEnd = dpInt(8f) })
            addView(TextView(context).apply {
                text = "최근 번역 ${history.size}건"
                setTextColor(FloatingUiSpec.COL_TEXT)
                textSize = 13.5f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, WindowManager.LayoutParams.WRAP_CONTENT, 1f))
        })
        for (entry in history.entries().take(MAX_HISTORY_ROWS)) {
            card.addView(historyRowView(entry, now))
        }
        card.addView(menuDivider())
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dpInt(4f), 0, 0)
            addView(resultAction("기록 지우기", primary = false) {
                history.clear()
                hideHistoryPanel()
                showStatus("최근 번역 기록을 지웠습니다", autoHideMs = 1_600)
            })
            addView(resultAction("닫기", primary = true) { hideHistoryPanel() })
        })
        val scroll = ScrollView(this).apply { addView(card) }
        val screen = physicalDisplaySize()
        val params = overlayParams(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            min((screen.y * 0.72f).toInt(), dpInt(520f))
        ).apply { gravity = Gravity.CENTER }
        try {
            windowManager.addView(scroll, params)
            historyPanel = scroll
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
            setPadding(dpInt(10f), dpInt(8f), dpInt(10f), dpInt(8f))
            background = rippleBackground(MenuStyle.ROW_BG, dp(14f), 0x2EFFFFFF)
            isClickable = true
            isLongClickable = true
            setOnClickListener { copy(original = false) }
            setOnLongClickListener {
                copy(original = true)
                true
            }
            addView(TextView(context).apply {
                text = TranslationHistory.rowLabel(entry, nowMs)
                setTextColor(FloatingUiSpec.COL_TEXT_DIM)
                textSize = 10.5f
            })
            addView(TextView(context).apply {
                text = entry.preview()
                setTextColor(FloatingUiSpec.COL_TEXT)
                textSize = 13f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dpInt(2f), 0, 0)
            })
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
        if (!motionWatchActive || capturing || exiting) return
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
        val windowHeight: Int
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
        styleMode: String
    ): List<BlockItem> {
        val widthPx = if (screenWidth > 0) screenWidth else resources.displayMetrics.widthPixels
        val adaptiveMode = OverlayStyleModes.isAdaptive(styleMode)
        val out = ArrayList<BlockItem>()
        for (block in blocks) {
            val rect = block.rect
            if (rect.width() <= 0 || rect.height() <= 0) continue
            val item = if (adaptiveMode) {
                addAdaptiveItem(block, blocks, widthPx)
            } else {
                addCardItem(block, blocks, widthPx)
            }
            if (item != null) out.add(item)
        }
        return out
    }

    /** v1.26까지의 다크 네이비 카드(둥근 모서리 12dp·스카이블루 테두리·그림자). */
    private fun addCardItem(
        block: TranslatedBlock,
        blocks: List<TranslatedBlock>,
        widthPx: Int
    ): BlockItem? {
        val rect = block.rect
        val available = (widthPx - rect.left - 4).coerceAtLeast(64)
        val baseWidth = min(max(rect.width().toFloat(), blockMinBoxWidth), available.toFloat())
        // v1.31: 병합 문단은 전체 높이가 아니라 원문 1줄 높이 기준으로 글자 크기를 잡습니다.
        val sourceLineHeightPx = BlockTextLayout.sourceLineHeightPx(
            rectHeightPx = rect.height(),
            sourceHeightsPx = block.sourceRects.map { it.height() }
        )
        val maxFontPx = max(sourceLineHeightPx * 0.82f, blockMinFontPx)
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
            minFontPx = blockMinFontPx,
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
            minFontPx = blockMinFontPx,
            maxBoxGrowth = maxBoxGrowth
        )
        val textWidth = (boxWidth - padX * 2f).toInt().coerceAtLeast(16)
        // StaticLayout은 넘긴 Paint를 계속 들고 그리므로, 줄마다 새 Paint를 씁니다.
        val paint = makeTextPaint(BlockOverlayStyle.TEXT, plan.fontPx, bold = true)
        // v1.28: 추정 maxLines 대신 문장 전체를 레이아웃에 담고 상자 높이를 레이아웃에 맞춥니다.
        val layout = buildLayout(block.translated, paint, textWidth)
        val boxHeight = BlockTextLayout.boxHeightFor(
            layout.height, padY, rect.height().toFloat()
        )
        val box = RectF(
            rect.left.toFloat(), rect.top.toFloat(),
            rect.left + boxWidth, rect.top + boxHeight
        )
        return makeBlockItem(
            block, box, layout, null, padX, padY,
            BlockOverlayStyle.BACKGROUND, blockCornerPx, adaptive = false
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
        widthPx: Int
    ): BlockItem? {
        val style = block.style ?: AdaptiveOverlayPolicy.fallback()
        val rect = block.rect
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
            minFontPx = blockMinFontPx
        )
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
        val boxWidth = min(
            availableWidth.toFloat(),
            max(baseWidth.toFloat(), naturalWidth.toFloat())
        ).coerceAtLeast(16f)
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
            minFontPx = blockMinFontPx,
            budgetHeightPx = budgetHeight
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
        // 예산을 넘더라도 문장 전체가 들어가는 높이로 늘입니다(잘림 없음).
        val boxHeight = BlockTextLayout.boxHeightFor(
            layout.height, padY, baseHeight.toFloat()
        )
        val box = RectF(
            left.toFloat(), top.toFloat(),
            left + boxWidth, top + boxHeight
        )
        return makeBlockItem(
            block, box, layout, strokeLayout, padX, padY,
            // v1.28: 어떤 스타일이든 원문이 비치지 않도록 알파를 100%로 보장합니다.
            style.backgroundColor or 0xFF000000.toInt(),
            dp(style.cornerDp), adaptive = true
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
        adaptive: Boolean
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
            windowHeight = max(1, windowBottom - windowTop)
        )
    }

    /**
     * v1.29: 블록 상자 하나를 그리는 작은 창의 뷰.
     * 상자 좌표는 화면 좌표이고, 그릴 때 창의 화면상 원점을 빼서 원문 OCR 좌표와 1:1로 맞춥니다.
     */
    private class BlockCardView(
        context: Context,
        private val onTap: (original: Boolean) -> Unit
    ) : View(context) {
        var item: BlockItem? = null
        var tapEnabled: Boolean = false
        private val origin = IntArray(2)
        private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = BlockOverlayStyle.BACKGROUND
        }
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
        private val shadowRect = RectF()
        private var downAt = 0L
        private var downX = 0f
        private var downY = 0f
        private var dragging = false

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
                boxPaint.color = current.backgroundColor
                canvas.drawRoundRect(
                    current.box, current.cornerRadiusPx, current.cornerRadiusPx, boxPaint
                )
            } else {
                drawSoftShadow(canvas, current.box)
                boxPaint.color = BlockOverlayStyle.BACKGROUND
                canvas.drawRoundRect(current.box, cardCornerPx, cardCornerPx, boxPaint)
                borderPaint.strokeWidth = edgePx
                canvas.drawRoundRect(current.box, cardCornerPx, cardCornerPx, borderPaint)
            }
            canvas.save()
            canvas.translate(current.box.left + current.padX, current.box.top + current.padY)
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
            if (!tapEnabled) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downAt = SystemClock.uptimeMillis()
                    downX = event.rawX
                    downY = event.rawY
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && BlockTapSpec.moved(downX, downY, event.rawX, event.rawY)) {
                        dragging = true
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging && !BlockTapSpec.moved(downX, downY, event.rawX, event.rawY)) {
                        onTap(BlockTapSpec.isLongPress(downAt, SystemClock.uptimeMillis()))
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> return true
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
                    boxPaint.color = item.backgroundColor
                    canvas.drawRoundRect(
                        item.box, item.cornerRadiusPx, item.cornerRadiusPx, boxPaint
                    )
                } else {
                    drawSoftShadow(canvas, item.box)
                    boxPaint.color = BlockOverlayStyle.BACKGROUND
                    canvas.drawRoundRect(item.box, cardCornerPx, cardCornerPx, boxPaint)
                    borderPaint.strokeWidth = edgePx
                    canvas.drawRoundRect(item.box, cardCornerPx, cardCornerPx, borderPaint)
                }
                canvas.save()
                canvas.translate(item.box.left + item.padX, item.box.top + item.padY)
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

    private fun blockSignature(items: List<BlockItem>, styleMode: String): Long {
        var hash = styleMode.hashCode().toLong()
        for (item in items) {
            hash = hash * 31 + item.windowLeft
            hash = hash * 31 + item.windowTop
            hash = hash * 31 + item.windowWidth
            hash = hash * 31 + item.windowHeight
            hash = hash * 31 + item.block.translated.hashCode()
            hash = hash * 31 + item.backgroundColor
            hash = hash * 31 + item.block.style.hashCode()
        }
        return hash
    }

    private fun rebuildBlockWindows(items: List<BlockItem>) {
        clearBlockWindows()
        for (item in items) {
            val view = BlockCardView(this) { original ->
                copyBlock(item.block, original = original, total = lastBlocks.size)
            }
            view.item = item
            view.tapEnabled = cardTapEnabled
            val params = blockWindowParams(
                item.windowLeft, item.windowTop, item.windowWidth, item.windowHeight
            )
            val added = runCatching { windowManager.addView(view, params) }.isSuccess
            if (added) {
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
            }
        }
    }

    private fun clearBlockWindows() {
        for (window in blockWindows) removeOverlayImmediate(window.view)
        blockWindows.clear()
    }

    /** v1.30: '카드 복사' 설정을 바꾸면 블록 창 탭 처리와 렌더 방식(접근성/블록 창)을 함께 갱신합니다. */
    private fun refreshBlockTapEnabled() {
        for (window in blockWindows) window.view.tapEnabled = cardTapEnabled
        val blocks = lastBlocks
        if (blocks.isNotEmpty()) showBlocks(blocks)
    }

    // ------------------------------------------------------- result panel

    private fun showResult(text: String, footer: String? = null, original: String? = null) {
        removeOverlay(resultView)
        hideStatus()
        updateBubbleState()
        val state = ResultViewState(original, text)
        val corner = dp(22f)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBackground(
                FloatingUiSpec.COL_CARD, corner,
                FloatingUiSpec.COL_CARD_STROKE, dp(1f)
            )
            elevation = dp(16)
            setPadding(dpInt(20f), dpInt(18f), dpInt(20f), dpInt(14f))
        }
        val headerView = TextView(this).apply {
            this.text = state.header()
            setTextColor(FloatingUiSpec.COL_TEXT_DIM)
            textSize = 11.5f
        }
        panel.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(MenuIconView(context).apply {
                kind = MenuIconKind.TEXT
                color = FloatingUiSpec.COL_SKY
            }, LinearLayout.LayoutParams(dpInt(18f), dpInt(18f)).apply { marginEnd = dpInt(8f) })
            addView(headerView)
        })
        val bodyView = TextView(this).apply {
            this.text = state.currentText()
            setTextColor(FloatingUiSpec.COL_TEXT)
            textSize = 16f
            setLineSpacing(dp(4f), 1f)
            setPadding(0, dpInt(10f), 0, dpInt(6f))
            setTextIsSelectable(true)
        }
        panel.addView(bodyView)
        if (footer != null) {
            panel.addView(TextView(this).apply {
                this.text = footer
                setTextColor(FloatingUiSpec.COL_TEXT_DIM)
                textSize = 11.5f
                setPadding(0, 0, 0, dpInt(8f))
            })
        }
        panel.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dpInt(8f), 0, 0)
            if (state.canToggle) {
                val swap = resultAction(state.toggleLabel(), primary = false) {}
                swap.setOnClickListener {
                    if (!state.toggle()) return@setOnClickListener
                    bodyView.text = state.currentText()
                    headerView.text = state.header()
                    (swap as TextView).text = state.toggleLabel()
                }
                addView(swap)
            }
            addView(resultAction("다시 번역", primary = false) {
                capture(lastRegion, force = true, rememberRegion = false)
            })
            addView(resultAction("복사", primary = false) {
                val body = state.currentText()
                val clipboard = getSystemService(ClipboardManager::class.java)
                clipboard?.setPrimaryClip(ClipData.newPlainText(state.copyLabel(), body))
                showStatus("${state.copyLabel()}을 복사했습니다", autoHideMs = 1_500)
            })
            addView(resultAction("닫기", primary = true) {
                removeOverlay(resultView)
                resultView = null
            })
        })
        val scroll = ScrollView(this).apply {
            addView(panel)
            isFillViewport = false
        }
        val widthPx = (resources.displayMetrics.widthPixels * 0.9).toInt()
        val params = overlayParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
        }
        try {
            windowManager.addView(scroll, params)
            resultView = scroll
        } catch (_: RuntimeException) {
            resultView = null
        }
    }

    /** 결과 카드의 알약 버튼. */
    private fun resultAction(label: String, primary: Boolean, onClick: () -> Unit): View =
        TextView(this).apply {
            text = label
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(if (primary) 0xFF10131C.toInt() else FloatingUiSpec.COL_TEXT)
            setPadding(dpInt(16f), dpInt(9f), dpInt(16f), dpInt(9f))
            background = if (primary) {
                gradientDrawable(radiusPx = dp(16f))
            } else {
                rippleBackground(0x14FFFFFF, dp(16f), 0x33FFFFFF, FloatingUiSpec.COL_CARD_STROKE, dp(1f))
            }
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dpInt(6f) }
            setOnClickListener { onClick() }
        }

    /** 플로팅 버튼·번역 상자·화면 공유를 모두 정리하고 서비스를 완전히 종료합니다. */
    private fun exitService() {
        exiting = true
        gate.cancel()
        mainHandler.removeCallbacks(captureTimeoutRunnable)
        unregisterDisplayListener()
        stopMotionWatch()
        motionTracker.reset()
        bubbleTaps.cancel()
        mainHandler.removeCallbacks(bubbleTapRunnable)
        pinned = false
        hideHistoryPanel()
        clearBlockWindows()
        hideAccessibilityOverlay()
        lastRenderMode = null
        blockOverlaySignature = 0
        TranslationAccessibilityService.setStateListener(null)
        persistCache()
        mainHandler.removeCallbacksAndMessages(null)
        hideStatus()
        removeMenu()
        listOf(floatButton, regionView, resultView, statusView).forEach { view ->
            removeOverlay(view)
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
        gate.cancel()
        mainHandler.removeCallbacks(captureTimeoutRunnable)
        unregisterDisplayListener()
        stopMotionWatch()
        motionTracker.reset()
        bubbleTaps.cancel()
        mainHandler.removeCallbacks(bubbleTapRunnable)
        hideHistoryPanel()
        clearBlockWindows()
        hideAccessibilityOverlay()
        lastRenderMode = null
        blockOverlaySignature = 0
        TranslationAccessibilityService.setStateListener(null)
        persistCache()
        mainHandler.removeCallbacksAndMessages(null)
        releaseScreenRefresh()
        releaseDisplay()
        listOf(floatButton, menuView, regionView, resultView, statusView).forEach { view ->
            removeOverlay(view)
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
    }
}
