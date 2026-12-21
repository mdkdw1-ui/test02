package com.dsa.test02

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent

/**
 * v1.30: 접근성 서비스(`TYPE_ACCESSIBILITY_OVERLAY`)로 전체 화면 번역 상자를 띄우는 서비스.
 *
 * v1.29의 블록별 작은 창은 100% 불투명을 얻는 대신, 번역 상자 사각형 안에서 시작한
 * 스크롤·터치가 아래 앱으로 넘어가지 않는 트레이드오프가 있었습니다. Android 12+ 는
 * `TYPE_APPLICATION_OVERLAY` + `FLAG_NOT_TOUCHABLE` 창의 alpha 를
 * `maximumObscuringOpacityForTouch`(0.8)로 깎아 버리기 때문입니다.
 *
 * 접근성 서비스의 창(`TYPE_ACCESSIBILITY_OVERLAY`)은 신뢰 창이라 이 alpha 상한을 받지 않습니다.
 * 그래서 **전체 화면 한 창 + `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE | FLAG_LAYOUT_NO_LIMITS` +
 * `alpha = 1.0f`** 로 띄우면 100% 불투명하게 그려지면서, 창이 터치를 받지 않아 화면 전체
 * 어디서나 터치·스크롤이 아래 앱으로 그대로 통과합니다.
 *
 * 화면 내용 읽기(윈도우 콘텐츠 접근)는 전혀 쓰지 않습니다. 설정은
 * `res/xml/accessibility_service_config.xml` 에서 `canRetrieveWindowContent="false"` 로
 * 최소 권한만 요청합니다.
 */
class TranslationAccessibilityService : AccessibilityService() {

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WindowManager::class.java)
        instance = this
        notifyStateChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 화면 내용은 읽지 않습니다. 오버레이 창을 띄우는 용도로만 연결합니다.
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        detach()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        detach()
        super.onDestroy()
    }

    private fun detach() {
        hideOverlay()
        if (instance === this) {
            instance = null
            notifyStateChanged()
        }
    }

    /**
     * 전체 화면 오버레이 뷰를 `TYPE_ACCESSIBILITY_OVERLAY` 창으로 붙입니다.
     * 이미 떠 있는 창이 있으면 먼저 떼고 새로 붙입니다.
     *
     * @return 실제로 창이 붙었으면 true.
     */
    fun showOverlay(view: View, width: Int, height: Int): Boolean {
        val wm = windowManager ?: return false
        hideOverlay()
        val params = overlayLayoutParams(width, height)
        return try {
            wm.addView(view, params)
            overlayView = view
            // v1.40: 접근성 오버레이 창도 화면 캡처(MediaProjection)에서 빠지도록 SurfaceControl 에 겁니다.
            CaptureExclusion.applyWhenReady(view)
            true
        } catch (_: RuntimeException) {
            overlayView = null
            false
        }
    }

    /**
     * 지금 떠 있는 접근성 오버레이 창을 뗍니다.
     *
     * v1.32: 캡처 직후 프레임에 이전 번역 상자가 찍히지 않도록, 먼저 뷰를 `INVISIBLE` 로
     * 바꿔 그리기를 멈춘 뒤 `WindowManager.removeViewImmediate()` 로 **즉시** 창을 뗍니다.
     * `removeView()` 는 다음 트래버설까지 창이 화면 합성에 남아 있어, 그 사이에 만들어진
     * 프레임을 캡처하면 이전 화면의 번역 상자가 그대로 OCR·표시될 수 있었습니다.
     */
    fun hideOverlay() {
        val view = overlayView ?: return
        overlayView = null
        runCatching { view.visibility = View.INVISIBLE }
        val wm = windowManager ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            val removed = runCatching { wm.removeViewImmediate(view) }.isSuccess
            if (!removed) runCatching { wm.removeView(view) }
        } else {
            // v1.33: 다른 스레드에서 불려도 반드시 메인 스레드에서 즉시 뗍니다.
            Handler(Looper.getMainLooper()).post {
                val removed = runCatching { wm.removeViewImmediate(view) }.isSuccess
                if (!removed) runCatching { wm.removeView(view) }
            }
        }
    }

    /** 접근성 전체 화면 창의 LayoutParams. 100% 불투명 + 터치 완전 통과. */
    fun overlayLayoutParams(width: Int, height: Int): WindowManager.LayoutParams {
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        return WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            // 접근성 오버레이는 신뢰 창이라 시스템 alpha 상한(0.8)을 받지 않습니다.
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

    companion object {
        @Volatile
        private var instance: TranslationAccessibilityService? = null

        /** CaptureService 가 연결/해제를 알려 받는 콜백(단일 소비자). */
        @Volatile
        private var stateListener: (() -> Unit)? = null

        /** 접근성 서비스가 현재 연결되어 있는지. */
        fun isRunning(): Boolean = instance != null

        /** 현재 연결된 서비스 인스턴스(없으면 null). */
        fun active(): TranslationAccessibilityService? = instance

        /** 서비스 연결/해제 때 불릴 콜백을 등록합니다(null 이면 해제). */
        fun setStateListener(listener: (() -> Unit)?) {
            stateListener = listener
        }

        private fun notifyStateChanged() {
            runCatching { stateListener?.invoke() }
        }
    }
}
