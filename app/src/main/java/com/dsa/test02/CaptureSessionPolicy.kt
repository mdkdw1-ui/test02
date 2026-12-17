package com.dsa.test02

/**
 * 화면 공유(MediaProjection) 세션 유지 규칙.
 *
 * - 한 번 허용해 살아 있는 세션([projectionActive] && [serviceRunning])이 있으면
 *   앱을 다시 열거나 설정을 저장하거나 시작 버튼을 다시 눌러도 OS 권한 창을 다시 띄우지 않습니다.
 * - 서비스가 토큰 없이(시스템 재시작 등) 깨어났고 살아 있는 세션도 없으면 캡처할 수 없으므로
 *   서비스를 정리합니다.
 * - VirtualDisplay 는 살아 있는 동안 재사용하고, 화면 크기·밀도가 바뀔 때만 리사이즈합니다.
 */
object CaptureSessionPolicy {
    /** 앱에서 화면 공유 권한 창을 다시 띄워야 하는지. */
    fun needsPermission(projectionActive: Boolean, serviceRunning: Boolean): Boolean =
        !(projectionActive && serviceRunning)

    /** 서비스가 계속 살아 있을 수 있는지(새 토큰이 있거나 기존 세션이 살아 있음). */
    fun canKeepService(projectionActive: Boolean, hasNewToken: Boolean): Boolean =
        projectionActive || hasNewToken

    /** VirtualDisplay 를 새 크기·밀도로 리사이즈해야 하는지. */
    fun needsResize(
        currentWidth: Int,
        currentHeight: Int,
        currentDensity: Int,
        newWidth: Int,
        newHeight: Int,
        newDensity: Int
    ): Boolean {
        if (currentWidth <= 0 || currentHeight <= 0) return true
        if (currentWidth != newWidth || currentHeight != newHeight) return true
        return currentDensity > 0 && newDensity > 0 && currentDensity != newDensity
    }

    /** 새 MediaProjection 콜백이 이전 세션의 것인지(무시해야 하는지). */
    fun isStaleCallback(holderProjection: Any?, stoppedProjection: Any?): Boolean =
        holderProjection == null || holderProjection !== stoppedProjection
}
