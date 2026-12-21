package com.dsa.test02

import android.os.Build
import android.util.Log
import android.view.SurfaceControl
import android.view.View
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * v1.40: 우리 오버레이 창을 화면 캡처(MediaProjection 가상 디스플레이)에서 제외합니다.
 *
 * Android 의 숨은 API `SurfaceControl.Transaction#setSkipScreenshot(sc, true)` 는 해당 레이어를
 * 스크린샷과 보조(비보안) 디스플레이 합성에서 건너뛰게 합니다. 실제 화면(주 디스플레이)에는
 * 그대로 그려지므로, 번역 상자·접근성 전체 화면 창·버블을 **한 번도 숨기지 않고** 원본 동영상
 * 프레임을 캡처할 수 있습니다(깜박임의 근본 원인인 `INVISIBLE` 숨김 주기가 사라집니다).
 *
 * 숨은 API 접근은 LSPosed 의 HiddenApiBypass(Apache-2.0)로 우회합니다. 기기·ROM 에 따라 이
 * 플래그가 먹지 않을 수 있어서, 실제로 동작하는지는 [CaptureService] 가 탐침 창(자홍·청록 두 색)을
 * 실제 캡처 프레임에서 확인해 판단합니다. 여기서는 실패해도 예외를 밖으로 던지지 않고 false 만
 * 돌려주며, 서비스는 기존 "잠깐 숨기기" 방식으로 안전하게 폴백합니다.
 *
 * Android 클래스에 의존하므로 JVM 테스트 대상에서는 제외하고, 판정 규칙은 [CaptureExclusionPolicy] 를
 * 따로 두어 테스트합니다.
 */
object CaptureExclusion {
    private const val TAG = "CaptureExclusion"

    /** 창에 캡처 제외 플래그를 적용한 뒤 재시도하는 간격(ms). ViewRootImpl/서피스가 준비될 때까지 몇 번 더 시도합니다. */
    private val APPLY_RETRY_DELAYS_MS = longArrayOf(0L, 24L, 64L, 140L, 300L, 600L, 1000L)

    @Volatile
    private var bypassAttempted = false

    @Volatile
    private var bypassReady = false

    /** 숨은 API 접근 준비(프로세스에 한 번). 실패해도 앱 동작에는 영향이 없습니다. */
    private fun ensureBypass(): Boolean {
        if (bypassAttempted) return bypassReady
        synchronized(this) {
            if (bypassAttempted) return bypassReady
            bypassAttempted = true
            bypassReady = try {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                    false
                } else {
                    // SurfaceControl(Transaction 포함)과 View/ViewRootImpl 의 숨은 멤버만 예외 허용합니다.
                    HiddenApiBypass.addHiddenApiExemptions(
                        "Landroid/view/SurfaceControl",
                        "Landroid/view/View"
                    )
                    true
                }
            } catch (t: Throwable) {
                Log.w(TAG, "숨은 API 준비 실패", t)
                false
            }
        }
        return bypassReady
    }

    /**
     * [view] 가 붙은 창의 SurfaceControl 에 캡처 제외(`SKIP_SCREENSHOT`)를 적용합니다.
     *
     * @return 실제로 트랜잭션을 적용했으면 true. API 29 미만·미지원 기기·실패는 false.
     */
    fun applyTo(view: View): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return try {
            if (!ensureBypass()) return false
            val sc = surfaceControlOf(view) ?: return false
            setSkipScreenshot(sc)
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * [view] 가 창에 붙어 ViewRootImpl/서피스가 만들어질 때까지 몇 차례 나눠 [applyTo] 를 시도합니다.
     * `addView` 직후에 바로 부르면 됩니다. 실패해도 조용히 끝납니다(폴백은 탐침 판정이 처리).
     *
     * @param onPermanentFailure 모든 재시도가 끝나도록 적용하지 못했을 때 부릅니다(null 이면 무시).
     *   동영상 모드에서 번역 상자를 캡처에서 뺄 수 없다는 뜻이라 서비스가 숨김 폴백으로 돌아갑니다.
     */
    fun applyWhenReady(view: View, onPermanentFailure: (() -> Unit)? = null) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        scheduleApply(view, 0, onPermanentFailure)
    }

    private fun scheduleApply(view: View, attempt: Int, onPermanentFailure: (() -> Unit)?) {
        if (attempt >= APPLY_RETRY_DELAYS_MS.size) {
            runCatching { onPermanentFailure?.invoke() }
            return
        }
        val delay = APPLY_RETRY_DELAYS_MS[attempt]
        val action = Runnable {
            if (applyTo(view)) return@Runnable
            scheduleApply(view, attempt + 1, onPermanentFailure)
        }
        if (delay <= 0L) view.post(action) else view.postDelayed(action, delay)
    }

    /** View → ViewRootImpl → SurfaceControl. 모두 숨은 API 라 HiddenApiBypass.invoke 로 부릅니다. */
    private fun surfaceControlOf(view: View): SurfaceControl? {
        val vri = runCatching {
            HiddenApiBypass.invoke(View::class.java, view, "getViewRootImpl")
        }.getOrNull() ?: return null
        val viaGetter = runCatching {
            HiddenApiBypass.invoke(vri.javaClass, vri, "getSurfaceControl")
        }.getOrNull()
        if (viaGetter is SurfaceControl) return viaGetter
        // 일부 ROM 에서 getter 가 없거나 이름이 다를 때는 필드를 직접 읽습니다(예외 허용으로 접근 가능).
        val viaField = runCatching {
            val field = vri.javaClass.getDeclaredField("mSurfaceControl")
            field.isAccessible = true
            field.get(vri)
        }.getOrNull()
        return viaField as? SurfaceControl
    }

    /** `SurfaceControl.Transaction.setSkipScreenshot(sc, true)` (일부 ROM 은 setSkipCapture) 를 적용합니다. */
    private fun setSkipScreenshot(sc: SurfaceControl): Boolean {
        val tx = runCatching { SurfaceControl.Transaction() }.getOrNull() ?: return false
        try {
            val txClass = SurfaceControl.Transaction::class.java
            val marked = runCatching {
                HiddenApiBypass.invoke(txClass, tx, "setSkipScreenshot", sc, true)
            }.isSuccess || runCatching {
                HiddenApiBypass.invoke(txClass, tx, "setSkipCapture", sc, true)
            }.isSuccess || runCatching {
                HiddenApiBypass.invoke(txClass, tx, "setSkipScreenshot", sc)
            }.isSuccess
            if (!marked) return false
            return runCatching { tx.apply() }.isSuccess
        } finally {
            runCatching { tx.close() }
        }
    }
}
