package com.example.agent

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import com.example.data.ScreenNode
import com.example.data.ScreenSnapshot

object ScreenTreeExtractor {
    private const val MAX_NODES = 55

    fun extract(service: AccessibilityService): ScreenSnapshot {
        val (width, height) = getScreenSize(service)
        val root = service.rootInActiveWindow
        val packageName = root?.packageName?.toString().orEmpty()
        val nodes = mutableListOf<ScreenNode>()

        if (root != null) {
            val counter = intArrayOf(1)
            traverse(root, width, height, nodes, counter)
        }

        return ScreenSnapshot(
            packageName = packageName,
            screenWidth = width,
            screenHeight = height,
            nodes = nodes
        )
    }

    private fun traverse(
        node: AccessibilityNodeInfo,
        screenWidth: Int,
        screenHeight: Int,
        out: MutableList<ScreenNode>,
        counter: IntArray
    ) {
        if (out.size >= MAX_NODES) return

        val rect = Rect()
        node.getBoundsInScreen(rect)
        val visibleOnScreen = node.isVisibleToUser &&
            rect.width() > 4 &&
            rect.height() > 4 &&
            rect.right > 0 &&
            rect.bottom > 0 &&
            rect.left < screenWidth &&
            rect.top < screenHeight

        if (visibleOnScreen) {
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                node.hintText?.toString()?.trim().orEmpty()
            } else ""
            val viewId = node.viewIdResourceName?.trim().orEmpty()
            val interactive = node.isClickable || node.isEditable || node.isScrollable ||
                node.isCheckable || node.isLongClickable
            val hasLabel = text.isNotEmpty() || desc.isNotEmpty() || hint.isNotEmpty()

            if (interactive || hasLabel) {
                out.add(
                    ScreenNode(
                        id = counter[0]++,
                        className = node.className?.toString().orEmpty(),
                        text = text,
                        contentDescription = desc,
                        hintText = hint,
                        viewId = viewId,
                        isClickable = node.isClickable,
                        isEditable = node.isEditable,
                        isScrollable = node.isScrollable,
                        isChecked = node.isChecked,
                        isCheckable = node.isCheckable,
                        bounds = rect
                    )
                )
            }
        }

        val childCount = node.childCount
        for (i in 0 until childCount) {
            if (out.size >= MAX_NODES) break
            val child = node.getChild(i) ?: continue
            traverse(child, screenWidth, screenHeight, out, counter)
        }
    }

    fun findNodeAtBounds(
        root: AccessibilityNodeInfo?,
        targetBounds: Rect
    ): AccessibilityNodeInfo? {
        if (root == null) return null
        val rect = Rect()
        root.getBoundsInScreen(rect)
        if (rect == targetBounds) {
            return root
        }
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            val match = findNodeAtBounds(child, targetBounds)
            if (match != null) return match
        }
        return null
    }

    private fun getScreenSize(service: AccessibilityService): Pair<Int, Int> {
        val wm = service.getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            @Suppress("DEPRECATION")
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }
}
