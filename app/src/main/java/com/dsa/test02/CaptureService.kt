package com.dsa.test02

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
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
    private val handler = Handler(Looper.getMainLooper())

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
        if (floatButton == null) showFloatButton()
        return START_STICKY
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
            gravity = Gravity.TOP or Gravity.END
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
                        params.x = startX - (event.rawX - downX).toInt()
                        params.y = startY + (event.rawY - downY).toInt()
                        windowManager.updateViewLayout(button, params)
                        true
                    } else false
                }
                else -> false
            }
        }
        floatButton = button
        windowManager.addView(button, params)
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
        menuView = menu
        windowManager.addView(menu, params)
    }

    private fun removeMenu() {
        menuView?.let { windowManager.removeView(it) }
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
                    windowManager.removeView(this)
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
        windowManager.addView(view, params)
    }

    private fun capture(region: Rect?) {
        val projection = ProjectionHolder.projection
        if (projection == null) {
            showResult("앱에서 화면 공유를 먼저 허용해 주세요.")
            return
        }
        floatButton?.visibility = View.INVISIBLE
        handler.postDelayed({
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            val width = metrics.widthPixels
            val height = metrics.heightPixels
            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            var display: VirtualDisplay? = null
            display = projection.createVirtualDisplay(
                "screen-translate", width, height, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface, null, handler
            )
            handler.postDelayed({
                val image = reader.acquireLatestImage()
                floatButton?.visibility = View.VISIBLE
                if (image == null) {
                    showResult("캡처에 실패했습니다.")
                } else {
                    val plane = image.planes[0]
                    val rowPadding = plane.rowStride - plane.pixelStride * width
                    val bitmap = Bitmap.createBitmap(
                        width + rowPadding / plane.pixelStride, height,
                        Bitmap.Config.ARGB_8888
                    )
                    bitmap.copyPixelsFromBuffer(plane.buffer)
                    image.close()
                    val full = Bitmap.createBitmap(bitmap, 0, 0, width, height)
                    val target = if (region == null) full else Bitmap.createBitmap(
                        full,
                        region.left.coerceIn(0, width - 1),
                        region.top.coerceIn(0, height - 1),
                        region.width().coerceAtMost(width - region.left),
                        region.height().coerceAtMost(height - region.top)
                    )
                    showResult("인식·번역 중...")
                    Translator.recognizeAndTranslate(
                        target, ProjectionHolder.endpoint
                    ) { text -> handler.post { showResult(text) } }
                }
                display?.release()
                reader.close()
            }, 700)
        }, 250)
    }

    private fun showResult(text: String) {
        resultView?.let { windowManager.removeView(it) }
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
                this.text = "닫기"
                setOnClickListener {
                    resultView?.let { windowManager.removeView(it) }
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
        resultView = scroll
        windowManager.addView(scroll, params)
    }

    override fun onDestroy() {
        listOf(floatButton, menuView, regionView, resultView).forEach { view ->
            view?.let { runCatching { windowManager.removeView(it) } }
        }
        super.onDestroy()
    }
}
