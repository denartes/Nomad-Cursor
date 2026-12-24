package com.denartes.nomad.cursor

// Adapted and modified from Nomad DEX TrackpadController; see repository NOTICE.
enum class MouseButton { PRIMARY, SECONDARY }

data class PointerAction(
    val type: Type,
    val deltaX: Int = 0,
    val deltaY: Int = 0,
    val button: MouseButton? = null,
    val scroll: Int = 0
) {
    enum class Type { RELATIVE_MOVE, DOWN, UP, SCROLL }
}

class TrackpadController(
    var pointerSensitivity: Float = 1f,
    var scrollSensitivity: Float = 1f,
    private val touchSlop: Float = 8f,
    private val tapTimeoutMs: Long = 250L,
    private val scrollSlop: Float = 10f
) {
    private var touching = false
    private var multiTouch = false
    private var moved = false
    private var held = false
    private var consumed = false
    private var lastX = 0f
    private var lastY = 0f
    private var accumulatedX = 0f
    private var accumulatedY = 0f
    private var fractionalX = 0f
    private var fractionalY = 0f
    private var multiStart = 0L
    private var multiStartY = 0f
    private var centroidY = 0f
    private var accumulatedScroll = 0f
    private var scrollRemainder = 0f
    private var pendingTap = false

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

    fun move(x: Float, y: Float): List<PointerAction> {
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
        fractionalX += mx * pointerSensitivity
        fractionalY += my * pointerSensitivity
        val deltaX = fractionalX.toInt()
        val deltaY = fractionalY.toInt()
        fractionalX -= deltaX
        fractionalY -= deltaY
        return if (deltaX == 0 && deltaY == 0) emptyList()
        else listOf(PointerAction(PointerAction.Type.RELATIVE_MOVE, deltaX, deltaY))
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
        return listOf(PointerAction(PointerAction.Type.SCROLL, scroll = amount))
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
        PointerAction(type, button = button)
}

object PointerSettings {
    const val PREFS = "pointer_settings"
    const val PREFERENCES = "pointer_settings"
    const val POINTER_SENSITIVITY = "pointer_sensitivity"
    const val SCROLL_SENSITIVITY = "scroll_sensitivity"
}
