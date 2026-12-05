package com.autodraw.app.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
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
        val r = GestureRunner(this)
        runner = r
        overlay = OverlayController(this, r)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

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
