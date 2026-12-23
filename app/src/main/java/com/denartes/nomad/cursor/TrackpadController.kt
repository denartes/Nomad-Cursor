package com.denartes.nomad.cursor

// Adapted and modified from Nomad DEX TrackpadController; see repository NOTICE.
enum class MouseButton { PRIMARY, SECONDARY }

data class PointerAction(
    val type: Type,
    val x: Int,
    val y: Int,
    val button: MouseButton? = null,
    val scroll: Int = 0
) {
    enum class Type { HOVER, MOVE, DOWN, UP, SCROLL }
}

class TrackpadController(
    private val width: Int,
    private val height: Int,
    var pointerSensitivity: Float = 1f,
    var scrollSensitivity: Float = 1f,
    private val touchSlop: Float = 8f,
    private val tapTimeoutMs: Long = 250L,
    private val scrollSlop: Float = 10f
) {
    var cursorX = width / 2f
        private set
    var cursorY = height / 2f
        private set
    private var touching = false
    private var multiTouch = false
    private var moved = false
    private var held = false
    private var consumed = false
    private var lastX = 0f
    private var lastY = 0f
    private var accumulatedX = 0f
    private var accumulatedY = 0f
    private var multiStart = 0L
    private var multiStartY = 0f
    private var centroidY = 0f
    private var accumulatedScroll = 0f
    private var scrollRemainder = 0f
    private var pendingTap = false

    init {
        require(width > 0 && height > 0)
    }

    fun down(x: Float, y: Float, time: Long) {
        touching = true
        multiTouch = false
        moved = false
        held = false
        consumed = false
        lastX = x
        lastY = y
        accumulatedX = 0f
        accumulatedY = 0f
    }

    fun move(x: Float, y: Float, viewWidth: Float, viewHeight: Float): List<PointerAction> {
        if (!touching || multiTouch) return emptyList()
        val dx = x - lastX
        val dy = y - lastY
        lastX = x
        lastY = y
        var mx = dx
        var my = dy
        if (!moved) {
            accumulatedX += dx
            accumulatedY += dy
            val distance = kotlin.math.hypot(accumulatedX, accumulatedY)
            if (distance == 0f || distance < touchSlop) return emptyList()
            val beyond = (distance - touchSlop) / distance
            mx = accumulatedX * beyond
            my = accumulatedY * beyond
            moved = true
        }
        val scale = minOf(viewWidth / width, viewHeight / height)
        if (scale <= 0f) return emptyList()
        cursorX = (cursorX + mx * pointerSensitivity / scale).coerceIn(0f, (width - 1).toFloat())
        cursorY = (cursorY + my * pointerSensitivity / scale).coerceIn(0f, (height - 1).toFloat())
        return listOf(action(if (held) PointerAction.Type.MOVE else PointerAction.Type.HOVER))
    }

    fun up(time: Long): List<PointerAction> {
        if (!touching) return emptyList()
        touching = false
        if (multiTouch) {
            multiTouch = false
            return if (accumulatedScroll < scrollSlop && time - multiStart <= tapTimeoutMs) {
                click(MouseButton.SECONDARY)
            } else emptyList()
        }
        if (held) {
            held = false
            return listOf(action(PointerAction.Type.UP, MouseButton.PRIMARY))
        }
        if (!moved && !consumed) pendingTap = true
        return emptyList()
    }

    fun confirmTap(): List<PointerAction> {
        if (!pendingTap) return emptyList()
        pendingTap = false
        return click(MouseButton.PRIMARY)
    }

    fun doubleClick(): List<PointerAction> {
        if (!touching || multiTouch || held) return emptyList()
        pendingTap = false
        consumed = true
        return click(MouseButton.PRIMARY) + click(MouseButton.PRIMARY)
    }

    fun beginDrag(): List<PointerAction> {
        if (!touching || multiTouch || moved || held) return emptyList()
        pendingTap = false
        consumed = true
        held = true
        return listOf(action(PointerAction.Type.DOWN, MouseButton.PRIMARY))
    }

    fun secondFinger(centroid: Float, time: Long): List<PointerAction> {
        val release = if (held) listOf(action(PointerAction.Type.UP, MouseButton.PRIMARY)) else emptyList()
        held = false
        pendingTap = false
        consumed = true
        touching = true
        multiTouch = true
        multiStart = time
        multiStartY = centroid
        centroidY = centroid
        accumulatedScroll = 0f
        scrollRemainder = 0f
        return release
    }

    fun twoFingerMove(centroid: Float): List<PointerAction> {
        if (!multiTouch) return emptyList()
        val delta = centroid - centroidY
        centroidY = centroid
        accumulatedScroll += kotlin.math.abs(delta)
        if (kotlin.math.abs(centroid - multiStartY) < scrollSlop) return emptyList()
        scrollRemainder += -delta * scrollSensitivity
        val amount = scrollRemainder.toInt()
        if (amount == 0) return emptyList()
        scrollRemainder -= amount
        return listOf(PointerAction(PointerAction.Type.SCROLL, cursorX.toInt(), cursorY.toInt(), scroll = amount))
    }

    fun cancel(): List<PointerAction> {
        val result = if (held) listOf(action(PointerAction.Type.UP, MouseButton.PRIMARY)) else emptyList()
        touching = false
        multiTouch = false
        held = false
        pendingTap = false
        return result
    }

    private fun click(button: MouseButton) = listOf(
        action(PointerAction.Type.DOWN, button),
        action(PointerAction.Type.UP, button)
    )

    private fun action(type: PointerAction.Type, button: MouseButton? = null) =
        PointerAction(type, cursorX.toInt(), cursorY.toInt(), button)
}

object PointerSettings {
    const val PREFS = "pointer_settings"
    const val PREFERENCES = "pointer_settings"
    const val POINTER_SENSITIVITY = "pointer_sensitivity"
    const val SCROLL_SENSITIVITY = "scroll_sensitivity"
}
