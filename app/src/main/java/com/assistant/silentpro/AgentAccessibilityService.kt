package com.assistant.silentpro

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class AgentAccessibilityService : AccessibilityService() {

    companion object {
        var instance: AgentAccessibilityService? = null

        fun isServiceEnabled(): Boolean = instance != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Real-time window changes are tracked via rootInActiveWindow when requested
    }

    override fun onInterrupt() {
        instance = null
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
    }

    fun readCurrentScreenText(): String {
        val rootNode = rootInActiveWindow ?: return "স্ক্রিন ডাটা পাওয়া যায়নি (Accessibility সার্ভিস চালু আছে কি না দেখুন)।"
        val sb = StringBuilder()
        val pkgName = rootNode.packageName?.toString() ?: "Unknown App"
        sb.appendLine("Active App Package: $pkgName")
        extractTextRecursive(rootNode, sb, 0)
        val result = sb.toString().trim()
        return if (result.length > 3500) result.substring(0, 3500) else result
    }

    private fun extractTextRecursive(node: AccessibilityNodeInfo?, sb: StringBuilder, depth: Int) {
        if (node == null || depth > 25) return

        val text = node.text?.toString()?.trim()
        val desc = node.contentDescription?.toString()?.trim()

        if (!text.isNullOrEmpty()) {
            val tag = if (node.isClickable) "[Button/Link]" else if (node.isEditable) "[InputBox]" else "[Text]"
            sb.appendLine("$tag $text")
        } else if (!desc.isNullOrEmpty()) {
            val tag = if (node.isClickable) "[IconButton]" else "[Label]"
            sb.appendLine("$tag $desc")
        }

        for (i in 0 until node.childCount) {
            extractTextRecursive(node.getChild(i), sb, depth + 1)
        }
    }

    fun clickElementByText(targetText: String): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        val targetLower = targetText.trim().lowercase()
        val matchedNode = findNodeByTextOrDesc(rootNode, targetLower) ?: return false

        var current: AccessibilityNodeInfo? = matchedNode
        while (current != null) {
            if (current.isClickable) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
        }
        return matchedNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun findNodeByTextOrDesc(node: AccessibilityNodeInfo?, targetLower: String): AccessibilityNodeInfo? {
        if (node == null) return null

        val text = node.text?.toString()?.trim()?.lowercase() ?: ""
        val desc = node.contentDescription?.toString()?.trim()?.lowercase() ?: ""

        if (text == targetLower || desc == targetLower || text.contains(targetLower) || desc.contains(targetLower)) {
            return node
        }

        for (i in 0 until node.childCount) {
            val found = findNodeByTextOrDesc(node.getChild(i), targetLower)
            if (found != null) return found
        }
        return null
    }

    fun inputTextToField(textToType: String, hintTarget: String = ""): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        val editableNode = findEditableNode(rootNode, hintTarget.trim().lowercase()) ?: return false

        editableNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, textToType)
        }
        return editableNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findEditableNode(node: AccessibilityNodeInfo?, hintLower: String): AccessibilityNodeInfo? {
        if (node == null) return null

        if (node.isEditable) {
            if (hintLower.isEmpty()) return node
            val text = node.text?.toString()?.lowercase() ?: ""
            val desc = node.contentDescription?.toString()?.lowercase() ?: ""
            val hint = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                node.hintText?.toString()?.lowercase() ?: ""
            } else ""
            if (text.contains(hintLower) || desc.contains(hintLower) || hint.contains(hintLower)) {
                return node
            }
        }

        for (i in 0 until node.childCount) {
            val found = findEditableNode(node.getChild(i), hintLower)
            if (found != null) return found
        }
        return null
    }

    fun scrollScreen(forward: Boolean = true): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        val scrollableNode = findScrollableNode(rootNode) ?: return false
        val action = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        return scrollableNode.performAction(action)
    }

    private fun findScrollableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isScrollable) return node
        for (i in 0 until node.childCount) {
            val found = findScrollableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    fun performBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun performHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
}
