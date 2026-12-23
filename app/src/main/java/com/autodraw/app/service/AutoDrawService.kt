package com.autodraw.app.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.autodraw.app.overlay.OverlayController

/** Dịch vụ trợ năng: vừa phát cử chỉ chạm/vuốt, vừa là nơi gắn cửa sổ nổi (không cần quyền "hiển thị trên ứng dụng khác"). */
class AutoDrawService : AccessibilityService() {

    var runner: GestureRunner? = null
        private set
    var overlay: OverlayController? = null
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        com.autodraw.app.image.ImageAnalyzer.load(this)
        val r = GestureRunner(this)
        runner = r
        overlay = OverlayController(this, r)
        if (com.autodraw.app.image.ImageStore.useShizuku(this)) com.autodraw.app.shizuku.ShizukuInput.connect(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    /** Chụp màn hình (Android 11+). [onDone] chạy trên main thread; null nếu lỗi / bị chặn. */
    fun grabScreen(onDone: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onDone(null)
            return
        }
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    val bmp = try {
                        Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                            ?.copy(Bitmap.Config.ARGB_8888, false)
                    } catch (e: Throwable) {
                        null
                    }
                    screenshot.hardwareBuffer.close()
                    onDone(bmp)
                }

                override fun onFailure(errorCode: Int) = onDone(null)
            })
        } catch (e: Throwable) {
            onDone(null)
        }
    }

    override fun onInterrupt() {
        runner?.stop()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        overlay?.hide()
        runner?.stop()
        overlay = null
        runner = null
        instance = null
        return super.onUnbind(intent)
    }

    companion object {
        @Volatile
        var instance: AutoDrawService? = null
    }
}
