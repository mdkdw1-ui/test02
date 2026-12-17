package com.dsa.test02

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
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
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 화면 캡처 · 인식 · 번역 · 오버레이를 담당하는 포그라운드 서비스.
 *
 * 화면 처리 원칙(참고: ciddwd/overlay-translator):
 * - 캡처 직전에 우리 오버레이(플로팅 버튼·결과 창·번역 상자)를 모두 숨기고
 *   [CHROME_SETTLE_MS]만 기다린 뒤 프레임을 받습니다. 예전 450ms 고정 대기 대신
 *   "숨긴 뒤 새로 들어온 프레임"을 기다리므로 더 빠르고, 숨기기 전 프레임이
 *   OCR에 섞이지 않습니다.
 * - 번역 상자는 창을 블록마다 띄우지 않고 전체 화면 뷰 하나에 그립니다. 숨기고
 *   보이는 데 드는 비용이 한 번이고, [WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE]
 *   이라 아래 앱을 그대로 조작할 수 있습니다.
 * - 화면을 돌리면 ImageReader를 새로 만들어 VirtualDisplay 표면을 갈아 끼웁니다.
 *   예전처럼 크기만 resize하면 프레임이 잘리거나 늘어납니다.
 * - 비트맵은 쓰고 나면 즉시 recycle합니다(전체 화면 한 장이 10MB 안팎).
 */
class CaptureService : Service() {
    private lateinit var windowManager: WindowManager
    private var floatButton: Button? = null
    private var menuView: LinearLayout? = null
    private var regionView: RegionView? = null
    private var resultView: ScrollView? = null
    private var blockOverlay: BlockOverlayView? = null
    private var statusView: TextView? = null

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

    // 같은 화면을 다시 번역할 때 OCR·번역을 건너뛰기 위한 지문/결과 캐시
    private var lastFingerprint = 0L
    private var hasFingerprint = false
    private var cachedRegion: Rect? = null
    private var cachedBlockMode = false
    private var cachedBlocks: List<TranslatedBlock>? = null
    private var cachedText: String? = null
    private var pendingBlockRender: List<TranslatedBlock>? = null
    private var blockRenderQueued = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("capture", "화면 캡처", NotificationManager.IMPORTANCE_LOW)
        )
        val notification = Notification.Builder(this, "capture")
            .setContentTitle("화면번역")
            .setContentText("플로팅 버튼으로 번역")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, notification)
        }
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        // startForeground를 마친 뒤에야 화면 공유 객체를 만듭니다(Android 14+ 순서 규칙).
        // 새 세션이면 이전 캡처 자원을 비웁니다.
        val resultCode = intent?.getIntExtra("resultCode", 0) ?: 0
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra("resultData", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("resultData")
        }
        if (resultCode != 0 && resultData != null) {
            releaseDisplay()
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                as MediaProjectionManager
            ProjectionHolder.projection = projectionManager
                .getMediaProjection(resultCode, resultData).also { projection ->
                    projection.registerCallback(object : MediaProjection.Callback() {
                        override fun onStop() {
                            onProjectionStopped()
                        }
                    }, mainHandler)
                }
            hasFingerprint = false
            cachedBlocks = null
            cachedText = null
        }

        if (floatButton == null) showFloatButton()
        Translator.preload()
        return START_STICKY
    }

    private fun onProjectionStopped() {
        ProjectionHolder.projection = null
        releaseDisplay()
        mainHandler.post {
            floatButton?.visibility = View.VISIBLE
            showStatus("화면 공유가 끝났습니다. 앱에서 다시 허용해 주세요.", autoHideMs = 4_000)
        }
    }

    // ------------------------------------------------------------ overlays

    private fun overlayParams(width: Int, height: Int, extraFlags: Int = 0): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        return WindowManager.LayoutParams(
            width, height, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or extraFlags,
            PixelFormat.TRANSLUCENT
        )
    }

    private fun removeOverlay(view: View?) {
        if (view == null || !::windowManager.isInitialized) return
        runCatching { windowManager.removeView(view) }
    }

    private fun showFloatButton() {
        val button = Button(this).apply {
            text = "번역"
            setOnClickListener { toggleMenu() }
        }
        val params = overlayParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 300
        }
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        button.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = params.x; startY = params.y
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(event.rawX - downX) > 12 || abs(event.rawY - downY) > 12) {
                        params.x = startX + (event.rawX - downX).toInt()
                        params.y = startY + (event.rawY - downY).toInt()
                        runCatching { windowManager.updateViewLayout(button, params) }
                        true
                    } else false
                }
                else -> false
            }
        }
        try {
            windowManager.addView(button, params)
            floatButton = button
        } catch (e: RuntimeException) {
            floatButton = null
            toast("플로팅 버튼 실패: ${e.message}")
        }
    }

    private fun toggleMenu() {
        if (menuView != null) {
            removeMenu()
            return
        }
        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xEE222222.toInt())
            setPadding(16, 16, 16, 16)
            addView(Button(context).apply {
                text = "전체 화면 번역"
                setOnClickListener { removeMenu(); capture(null) }
            })
            addView(Button(context).apply {
                text = "부분 화면 번역 (영역 지정)"
                setOnClickListener { removeMenu(); selectRegion() }
            })
            addView(Button(context).apply {
                text = "원문 위치에 번역 표시"
                setOnClickListener {
                    removeMenu(); blockMode = true; capture(null)
                }
            })
            addView(Button(context).apply {
                text = "번역 상자 지우기"
                setOnClickListener { removeMenu(); clearBlocks() }
            })
            addView(Button(context).apply {
                text = "닫기"
                setOnClickListener { removeMenu() }
            })
        }
        val params = overlayParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 24
            y = 420
        }
        try {
            windowManager.addView(menu, params)
            menuView = menu
        } catch (_: RuntimeException) {
            menuView = null
        }
    }

    private fun removeMenu() {
        removeOverlay(menuView)
        menuView = null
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
            setTextColor(Color.WHITE)
            setBackgroundColor(0xEE000000.toInt())
            textSize = 13f
            setPadding(24, 12, 24, 12)
            gravity = Gravity.CENTER
        }
        val params = overlayParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = 260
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
        removeOverlay(statusView)
        statusView = null
    }

    // ------------------------------------------------------ region picking

    private inner class RegionView(context: Context) : View(context) {
        private var startX = 0f
        private var startY = 0f
        private var endX = 0f
        private var endY = 0f
        private var dragging = false
        private val border = Paint().apply {
            color = Color.YELLOW
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 42f
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(0x55000000)
            if (dragging) {
                canvas.drawRect(
                    min(startX, endX), min(startY, endY),
                    max(startX, endX), max(startY, endY), border
                )
            } else {
                canvas.drawText("번역할 영역을 드래그하세요", 60f, 120f, hint)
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
                        capture(rect)
                    }
                }
            }
            return true
        }
    }

    private fun selectRegion() {
        val view = RegionView(this)
        regionView = view
        val params = overlayParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT
        )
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

    private fun ensureDisplay(): ImageReader? {
        val metrics = screenMetrics()
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val density = if (metrics.densityDpi > 0) metrics.densityDpi else resources.configuration.densityDpi

        val existing = imageReader
        if (existing != null) {
            if (width != captureWidth || height != captureHeight) {
                // 화면을 돌렸습니다. 가상 디스플레이를 새 크기로 바꿉니다.
                // 프레임 버퍼는 처음 만든 크기로 남으므로, 실제 이미지 크기가 화면
                // 크기와 다르면 handleFrame에서 화면 크기로 다시 늘려 맞춥니다.
                runCatching { virtualDisplay?.resize(width, height, density) }
                captureWidth = width
                captureHeight = height
                captureDensity = density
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
            ProjectionHolder.projection = null
            null
        }
    }

    private fun releaseDisplay() {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        runCatching { imageReader?.close() }
        imageReader = null
        captureWidth = 0
        captureHeight = 0
    }

    /**
     * 숨긴 뒤 새로 들어온 프레임 한 장을 기다립니다.
     * 밀려 있던(숨기기 전) 프레임은 버리고, [timeoutMs]까지 오지 않으면 포기합니다.
     */
    private class FrameWaiter(
        private val reader: ImageReader,
        private val handler: Handler,
        private val timeoutMs: Long,
        private val onFrame: (Image?) -> Unit
    ) : Runnable {
        private val finished = AtomicBoolean(false)

        fun start() {
            handler.post {
                drain()
                reader.setOnImageAvailableListener({ finish(acquire()) }, handler)
                handler.postDelayed(this, timeoutMs)
                val immediate = acquire()
                if (immediate != null) finish(immediate)
            }
        }

        override fun run() {
            finish(acquire())
        }

        private fun drain() {
            while (true) {
                val old = acquire() ?: break
                old.close()
            }
        }

        private fun acquire(): Image? = runCatching { reader.acquireLatestImage() }.getOrNull()

        private fun finish(image: Image?) {
            if (!finished.compareAndSet(false, true)) {
                image?.close()
                return
            }
            handler.removeCallbacks(this)
            reader.setOnImageAvailableListener(null, null)
            onFrame(image)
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
        raw.copyPixelsFromBuffer(plane.buffer)
        if (rowPadding == 0) return raw
        val cropped = Bitmap.createBitmap(raw, 0, 0, width, height)
        if (cropped !== raw) raw.recycle()
        return cropped
    }

    // ------------------------------------------------------------- capture

    private fun capture(region: Rect?, force: Boolean = false) {
        val blockRequest = blockMode
        blockMode = false
        if (capturing) return
        if (ProjectionHolder.projection == null) {
            showResult("앱에서 화면 공유를 먼저 허용해 주세요.")
            return
        }
        capturing = true
        if (!force) lastRegion = region
        val endpoint = ProjectionHolder.endpoint.ifBlank {
            getSharedPreferences("tr_prefs", MODE_PRIVATE).getString("endpoint", "").orEmpty()
        }
        ProjectionHolder.endpoint = endpoint
        hideChromeForCapture()

        mainHandler.postDelayed({
            val reader = ensureDisplay()
            if (reader == null) {
                capturing = false
                restoreChromeAfterCapture()
                showResult("화면 공유가 끝났습니다. 앱에서 다시 허용해 주세요.")
                return@postDelayed
            }
            FrameWaiter(reader, captureHandler, FRAME_TIMEOUT_MS) { image ->
                handleFrame(image, region, endpoint, blockRequest, force)
            }.start()
        }, CHROME_SETTLE_MS)
    }

    private fun handleFrame(
        image: Image?,
        region: Rect?,
        endpoint: String,
        blockRequest: Boolean,
        force: Boolean
    ) {
        if (image == null) {
            capturing = false
            mainHandler.post {
                restoreChromeAfterCapture()
                showResult("캡처에 실패했습니다.")
            }
            return
        }
        val bitmap = runCatching { imageToBitmap(image) }.getOrNull()
        val frameWidth = image.width
        val frameHeight = image.height
        image.close()
        mainHandler.post { restoreChromeAfterCapture() }
        if (bitmap == null) {
            capturing = false
            mainHandler.post { showResult("캡처에 실패했습니다.") }
            return
        }
        // 버퍼가 화면과 다른 크기로 남아 있으면(회전 직후) 화면 크기로 맞춥니다.
        val scaled = if (captureWidth > 0 && captureHeight > 0 &&
            (frameWidth != captureWidth || frameHeight != captureHeight)
        ) {
            val resized = runCatching {
                Bitmap.createScaledBitmap(bitmap, captureWidth, captureHeight, true)
            }.getOrNull()
            if (resized != null && resized !== bitmap) {
                bitmap.recycle()
                resized
            } else {
                bitmap
            }
        } else {
            bitmap
        }
        processCapture(scaled, region, endpoint, blockRequest, force)
    }

    private fun hideChromeForCapture() {
        floatButton?.visibility = View.INVISIBLE
        removeOverlay(resultView)
        resultView = null
        clearBlocks()
        hideStatus()
        removeMenu()
    }

    private fun restoreChromeAfterCapture() {
        floatButton?.visibility = View.VISIBLE
    }

    private fun processCapture(
        full: Bitmap,
        requestedRegion: Rect?,
        endpoint: String,
        blockRequest: Boolean,
        force: Boolean
    ) {
        val partialPref = getSharedPreferences("tr_prefs", MODE_PRIVATE).getBoolean("partial", false)
        val region = requestedRegion ?: if (partialPref) centerRegion(full.width, full.height) else null

        val target = if (region == null) {
            full
        } else {
            val left = region.left.coerceIn(0, full.width - 1)
            val top = region.top.coerceIn(0, full.height - 1)
            val width = region.width().coerceIn(1, full.width - left)
            val height = region.height().coerceIn(1, full.height - top)
            val cropped = Bitmap.createBitmap(full, left, top, width, height)
            if (cropped !== full) full.recycle()
            cropped
        }
        val offsetX = region?.left ?: 0
        val offsetY = region?.top ?: 0

        val fingerprint = fingerprintOf(target)
        if (!force && hasFingerprint &&
            blockRequest == cachedBlockMode &&
            sameRegion(region, cachedRegion) &&
            FrameFingerprint.isSameScreen(fingerprint, lastFingerprint)
        ) {
            target.recycle()
            capturing = false
            mainHandler.post { showCachedResult() }
            return
        }
        lastFingerprint = fingerprint
        hasFingerprint = true
        cachedRegion = region?.let { Rect(it) }
        cachedBlockMode = blockRequest
        cachedBlocks = null
        cachedText = null

        if (blockRequest) {
            mainHandler.post { showStatus("인식 중...") }
            Translator.recognizeLines(target) { lines, ocrMs ->
                target.recycle()
                if (lines.isEmpty()) {
                    capturing = false
                    mainHandler.post { showResult("글자를 찾지 못했습니다.") }
                    return@recognizeLines
                }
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
                            )
                        )
                    }
                }
                Translator.translateBlocks(
                    shifted,
                    endpoint,
                    onUpdate = { blocks, _ ->
                        if (blocks.isNotEmpty()) scheduleBlocks(blocks)
                    },
                    onDone = { blocks, failures, translateMs ->
                        cachedBlocks = blocks
                        capturing = false
                        pendingBlockRender = null
                        mainHandler.post {
                            if (blocks.isEmpty()) {
                                showResult(if (failures > 0) "번역 서버 연결 실패" else "글자를 찾지 못했습니다.")
                            } else {
                                showBlocks(blocks)
                                showStatus(statusText(ocrMs, translateMs, blocks.size, failures), autoHideMs = 2_500)
                            }
                        }
                    }
                )
            }
        } else {
            mainHandler.post { showStatus("인식 중...") }
            Translator.recognizeText(target) { text, ocrMs ->
                target.recycle()
                if (text.isBlank()) {
                    capturing = false
                    mainHandler.post { showResult("글자를 찾지 못했습니다.") }
                    return@recognizeText
                }
                Translator.translateText(text, endpoint) { translated, translateMs ->
                    cachedText = translated
                    capturing = false
                    mainHandler.post {
                        showResult(translated, statusText(ocrMs, translateMs, 0, 0))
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
        } else if (!cachedBlockMode && text != null) {
            showResult(text, "같은 화면 · 캐시에서 표시")
        } else {
            showResult("같은 화면이지만 저장된 결과가 없습니다. 플로팅 버튼에서 다시 시도해 주세요.")
        }
    }

    // ------------------------------------------------------- block overlay

    private fun clearBlocks() {
        pendingBlockRender = null
        removeOverlay(blockOverlay)
        blockOverlay = null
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
        mainHandler.postDelayed({
            blockRenderQueued = false
            val latest = pendingBlockRender
            pendingBlockRender = null
            if (latest != null) showBlocks(latest)
        }, BLOCK_RENDER_INTERVAL_MS)
    }

    private fun showBlocks(blocks: List<TranslatedBlock>) {
        val view = blockOverlay ?: createBlockOverlay() ?: return
        view.setBlocks(blocks)
        hideStatus()
    }

    private fun createBlockOverlay(): BlockOverlayView? {
        val created = BlockOverlayView(this)
        val params = overlayParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        return try {
            windowManager.addView(created, params)
            blockOverlay = created
            created
        } catch (_: RuntimeException) {
            null
        }
    }

    /** 원문 위치에 번역문을 그리는 전체 화면 뷰(창 하나). */
    private class BlockOverlayView(context: Context) : View(context) {
        private class Item(
            val box: RectF,
            val layout: StaticLayout,
            val padX: Float,
            val padY: Float
        )

        private val items = ArrayList<Item>()
        private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xE8111111.toInt()
        }

        fun setBlocks(blocks: List<TranslatedBlock>) {
            items.clear()
            val screenWidth = resources.displayMetrics.widthPixels
            for (block in blocks) {
                val rect = block.rect
                if (rect.width() <= 0 || rect.height() <= 0) continue
                val available = (screenWidth - rect.left - 4).coerceAtLeast(64)
                val boxWidth = min(max(rect.width(), 96), available).toFloat()
                val plan = BlockTextLayout.plan(
                    textLength = block.translated.length,
                    boxWidthPx = boxWidth.toInt(),
                    boxHeightPx = rect.height(),
                    maxFontPx = rect.height() * 0.82f
                )
                val textWidth = (boxWidth - plan.padXPx * 2).toInt().coerceAtLeast(16)
                // StaticLayout은 넘긴 Paint를 계속 들고 그리므로, 줄마다 새 Paint를 씁니다.
                val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    isSubpixelText = true
                    textSize = plan.fontPx
                }
                val maxLines = max(1, (plan.boxHeightPx / plan.lineHeightPx).toInt())
                val layout = StaticLayout.Builder
                    .obtain(block.translated, 0, block.translated.length, paint, textWidth)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(0f, BlockTextLayout.LINE_SPACING)
                    .setIncludePad(false)
                    .setMaxLines(maxLines)
                    .setEllipsize(TextUtils.TruncateAt.END)
                    .build()
                val boxHeight = max(
                    rect.height().toFloat(),
                    min(plan.boxHeightPx.toFloat(), layout.height + plan.padYPx * 2)
                )
                items.add(
                    Item(
                        box = RectF(
                            rect.left.toFloat(),
                            rect.top.toFloat(),
                            rect.left + boxWidth,
                            rect.top + boxHeight
                        ),
                        layout = layout,
                        padX = plan.padXPx,
                        padY = plan.padYPx
                    )
                )
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            for (item in items) {
                canvas.drawRoundRect(item.box, 8f, 8f, boxPaint)
                canvas.save()
                canvas.translate(item.box.left + item.padX, item.box.top + item.padY)
                item.layout.draw(canvas)
                canvas.restore()
            }
        }
    }

    // ------------------------------------------------------- result panel

    private fun showResult(text: String, footer: String? = null) {
        removeOverlay(resultView)
        hideStatus()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF2222222.toInt())
            setPadding(28, 28, 28, 28)
            addView(TextView(context).apply {
                this.text = text
                setTextColor(Color.WHITE)
                textSize = 16f
                setTextIsSelectable(true)
            })
            if (footer != null) {
                addView(TextView(context).apply {
                    this.text = footer
                    setTextColor(0xFF9E9E9E.toInt())
                    textSize = 12f
                })
            }
            addView(Button(context).apply {
                this.text = "다시 번역"
                setOnClickListener { capture(lastRegion, force = true) }
            })
            addView(Button(context).apply {
                this.text = "복사"
                setOnClickListener {
                    val clipboard = getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText("번역", text))
                    showStatus("복사했습니다", autoHideMs = 1_500)
                }
            })
            addView(Button(context).apply {
                this.text = "닫기"
                setOnClickListener {
                    removeOverlay(resultView)
                    resultView = null
                }
            })
        }
        val scroll = ScrollView(this).apply { addView(panel) }
        val params = overlayParams(
            (resources.displayMetrics.widthPixels * 0.9).toInt(),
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

    override fun onDestroy() {
        capturing = false
        releaseDisplay()
        listOf(floatButton, menuView, regionView, resultView, blockOverlay, statusView).forEach { view ->
            removeOverlay(view)
        }
        floatButton = null
        menuView = null
        regionView = null
        resultView = null
        blockOverlay = null
        statusView = null
        runCatching { ProjectionHolder.projection?.stop() }
        ProjectionHolder.projection = null
        captureHandler.removeCallbacksAndMessages(null)
        captureThread.quitSafely()
        super.onDestroy()
    }

    private companion object {
        /** 오버레이를 숨긴 뒤 합성기가 새 프레임을 만들 시간(overlay-translator 기준 80ms). */
        const val CHROME_SETTLE_MS = 80L
        const val FRAME_TIMEOUT_MS = 1_500L
        const val BLOCK_RENDER_INTERVAL_MS = 100L
    }
}
