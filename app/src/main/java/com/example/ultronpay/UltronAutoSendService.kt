package com.example.ultronpay

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Taps WhatsApp's Send button, only for a message Ultron has just opened. */
class UltronAutoSendService : AccessibilityService() {

    companion object {
        var isEnabled = false
            private set
        private var pendingText: String? = null
        private var deadline = 0L

        fun arm(message: String) {
            pendingText = message
            deadline = SystemClock.elapsedRealtime() + 8000L
        }
    }

    override fun onServiceConnected() {
        isEnabled = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val expected = pendingText ?: return
        if (SystemClock.elapsedRealtime() > deadline) {
            pendingText = null
            return
        }
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString() ?: return
        if (pkg != "com.whatsapp" && pkg != "com.whatsapp.w4b") return

        // Send only if the text box holds exactly our message
        val entry = find(root, "$pkg:id/entry") ?: return
        if (entry.text?.toString()?.trim() != expected.trim()) return

        val send = find(root, "$pkg:id/send") ?: return
        if (send.performAction(AccessibilityNodeInfo.ACTION_CLICK)) pendingText = null
    }

    private fun find(root: AccessibilityNodeInfo, id: String): AccessibilityNodeInfo? =
        root.findAccessibilityNodeInfosByViewId(id).firstOrNull()

    override fun onInterrupt() {}

    override fun onDestroy() {
        isEnabled = false
        pendingText = null
        super.onDestroy()
    }
}
