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
import android.graphics.drawable.GradientDrawable
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class CaptureService : Service() {
    private lateinit var windowManager: WindowManager
    private var floatButton: Button? = null
    private var menuView: LinearLayout? = null
    private var regionView: RegionView? = null
    private var resultView: ScrollView? = null
    // Android 14+에서는 MediaProjection 하나로 VirtualDisplay를 한 번만
    // 만들 수 있어, 캡처마다 새로 만들면 두 번째 번역에서 죽습니다.
    // 디스플레이와 리더를 서비스가 사는 동안 유지하고 재사용합니다.
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureWidth = 0
    private var captureHeight = 0
    private val handler = Handler(Looper.getMainLooper())
    private var lastRegion: Rect? = null
    private var blockMode = false
    private var blockViews = mutableListOf<View>()
    private var lastBlocks: List<TranslatedBlock> = emptyList()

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
        // startForeground를 마친 뒤에야 화면 공유 객체를 만듭니다
        // (Android 14+ 순서 규칙). 새 세션이면 이전 캡처 자원을 비웁니다.
        val resultCode = intent?.getIntExtra("resultCode", 0) ?: 0
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra("resultData", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("resultData")
        }
        if (resultCode != 0 && resultData != null) {
            runCatching { virtualDisplay?.release() }
            virtualDisplay = null
            runCatching { imageReader?.close() }
            imageReader = null
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                as MediaProjectionManager
            ProjectionHolder.projection = manager
                .getMediaProjection(resultCode, resultData).also { proj ->
                    proj.registerCallback(object : MediaProjection.Callback() {
                        override fun onStop() {
                            runCatching { virtualDisplay?.release() }
                            virtualDisplay = null
                            ProjectionHolder.projection = null
                        }
                    }, handler)
                }
        }
        if (floatButton == null) showFloatButton()
        return START_STICKY
    }

    private fun removeOverlay(view: View?) {
        if (view == null || !::windowManager.isInitialized) return
        runCatching { windowManager.removeView(view) }
    }

    private fun overlayParams(width: Int, height: Int): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        return WindowManager.LayoutParams(
            width, height, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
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
            android.widget.Toast.makeText(
                this, "플로팅 버튼 실패: ${e.message}",
                android.widget.Toast.LENGTH_LONG
            ).show()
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
                text = "마지막 번역 다시 보기"
                setOnClickListener {
                    removeMenu()
                    if (lastBlocks.isNotEmpty()) showBlocks(lastBlocks)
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

    private inner class RegionView(context: Context) : View(context) {
        var startX = 0f
        var startY = 0f
        var endX = 0f
        var endY = 0f
        var dragging = false
        private val paint = Paint().apply {
            color = Color.YELLOW
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(0x55000000)
            if (dragging) {
                canvas.drawRect(
                    min(startX, endX), min(startY, endY),
                    max(startX, endX), max(startY, endY), paint
                )
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x; startY = event.y
                    endX = event.x; endY = event.y
                    dragging = true
                }
                MotionEvent.ACTION_MOVE -> {
                    endX = event.x; endY = event.y
                    invalidate()
                }
                MotionEvent.ACTION_UP -> {
                    endX = event.x; endY = event.y
                    val rect = Rect(
                        min(startX, endX).toInt(), min(startY, endY).toInt(),
                        max(startX, endX).toInt(), max(startY, endY).toInt()
                    )
                    removeOverlay(this)
                    regionView = null
                    if (rect.width() > 40 && rect.height() > 40) {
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

    private fun ensureDisplay(): ImageReader? {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        // 화면을 돌리면 가로·세로가 바뀌므로 캡처 크기를 맞춥니다.
        imageReader?.let { reader ->
            if (metrics.widthPixels == captureWidth &&
                metrics.heightPixels == captureHeight
            ) {
                return reader
            }
            captureWidth = metrics.widthPixels
            captureHeight = metrics.heightPixels
            runCatching {
                virtualDisplay?.resize(
                    captureWidth, captureHeight, metrics.densityDpi
                )
            }
            return reader
        }
        val projection = ProjectionHolder.projection ?: return null
        captureWidth = metrics.widthPixels
        captureHeight = metrics.heightPixels
        val reader = ImageReader.newInstance(
            captureWidth, captureHeight, PixelFormat.RGBA_8888, 2
        )
        return try {
            virtualDisplay = projection.createVirtualDisplay(
                "screen-translate", captureWidth, captureHeight,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface, null, handler
            )
            imageReader = reader
            reader
        } catch (e: Exception) {
            reader.close()
            ProjectionHolder.projection = null
            null
        }
    }

    private fun capture(region: Rect?, retry: Boolean = false) {
        if (!retry) lastRegion = region
        if (ProjectionHolder.projection == null) {
            showResult("앱에서 화면 공유를 먼저 허용해 주세요.")
            return
        }
        floatButton?.visibility = View.INVISIBLE
        // 이전 번역 결과 패널이 캡처에 섞이지 않게 함께 숨깁니다.
        removeOverlay(resultView)
        resultView = null
        clearBlocks()
        handler.postDelayed({
            val reader = ensureDisplay()
            if (reader == null) {
                floatButton?.visibility = View.VISIBLE
                showResult("화면 공유가 끝났습니다. 앱에서 다시 허용해 주세요.")
                return@postDelayed
            }
            val width = captureWidth
            val height = captureHeight
            val image = reader.acquireLatestImage()
            if (image == null) {
                if (!retry) {
                    capture(region, retry = true)
                } else {
                    floatButton?.visibility = View.VISIBLE
                    showResult("캡처에 실패했습니다.")
                }
                return@postDelayed
            }
            floatButton?.visibility = View.VISIBLE
            val plane = image.planes[0]
            val rowPadding = plane.rowStride - plane.pixelStride * width
            val bitmap = Bitmap.createBitmap(
                width + rowPadding / plane.pixelStride, height,
                Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(plane.buffer)
            image.close()
            val full = Bitmap.createBitmap(bitmap, 0, 0, width, height)
            val target = if (region == null) full else {
                val left = region.left.coerceIn(0, width - 1)
                val top = region.top.coerceIn(0, height - 1)
                Bitmap.createBitmap(
                    full, left, top,
                    region.width().coerceIn(1, width - left),
                    region.height().coerceIn(1, height - top)
                )
            }
            if (blockMode) {
                blockMode = false
                showResult("인식·번역 중...")
                Translator.recognizeBlocks(
                    target, ProjectionHolder.endpoint
                ) { blocks ->
                    handler.post {
                        removeOverlay(resultView)
                        resultView = null
                        if (blocks.isEmpty()) {
                            showResult("글자를 찾지 못했습니다.")
                        } else {
                            showBlocks(blocks)
                        }
                    }
                }
            } else {
                showResult("인식·번역 중...")
                Translator.recognizeAndTranslate(
                    target, ProjectionHolder.endpoint
                ) { text -> handler.post { showResult(text) } }
            }
            // virtualDisplay와 imageReader는 다음 캡처에서 재사용하므로
            // 여기서 해제하지 않습니다.
        }, 450)
    }

    private fun clearBlocks() {
        blockViews.forEach { removeOverlay(it) }
        blockViews.clear()
    }

    private fun showBlocks(blocks: List<TranslatedBlock>) {
        clearBlocks()
        lastBlocks = blocks
        for (block in blocks) {
            val view = TextView(this).apply {
                text = block.translated
                setTextColor(Color.WHITE)
                textSize = 15f
                setLineSpacing(0f, 1.15f)
                setPadding(18, 12, 18, 12)
                background = GradientDrawable().apply {
                    cornerRadius = 18f
                    setColor(0xE61B2436.toInt())
                    setStroke(2, 0xFF4A6FA5.toInt())
                }
                elevation = 8f
                // 눌러도 바로 사라지지 않습니다. 아래 닫기 버튼으로만
                // 지우고, 메뉴에서 마지막 번역을 다시 불러올 수 있습니다.
            }
            val params = overlayParams(
                max(block.rect.width(), 160),
                WindowManager.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = block.rect.left
                y = block.rect.top
            }
            try {
                windowManager.addView(view, params)
                blockViews.add(view)
            } catch (_: RuntimeException) {
            }
        }
        val close = Button(this).apply {
            text = "번역 닫기"
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = 24f
                setColor(0xEE2E5AAC.toInt())
            }
            setPadding(36, 16, 36, 16)
            setOnClickListener { clearBlocks() }
        }
        val closeParams = overlayParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = 120
        }
        try {
            windowManager.addView(close, closeParams)
            blockViews.add(close)
        } catch (_: RuntimeException) {
        }
    }

    private fun showResult(text: String) {
        removeOverlay(resultView)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF2222222.toInt())
            setPadding(28, 28, 28, 28)
            addView(TextView(context).apply {
                this.text = text
                setTextColor(Color.WHITE)
                textSize = 16f
            })
            addView(Button(context).apply {
                this.text = "다시 번역"
                setOnClickListener { capture(lastRegion) }
            })
            addView(Button(context).apply {
                this.text = "복사"
                setOnClickListener {
                    val cm = getSystemService(ClipboardManager::class.java)
                    cm?.setPrimaryClip(ClipData.newPlainText("번역", text))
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
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        listOf(floatButton, menuView, regionView, resultView).forEach { view ->
            removeOverlay(view)
        }
        super.onDestroy()
    }
}
