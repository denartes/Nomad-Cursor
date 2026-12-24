package com.denartes.nomad.cursor

import android.os.Handler
import android.view.MotionEvent
import android.view.ViewConfiguration

internal class TouchGestureProcessor(
    private val width: Int,
    private val height: Int,
    pointerSensitivity: Float,
    scrollSensitivity: Float,
    private val handler: Handler,
    private val emit: (PointerAction) -> Unit
) : AutoCloseable {
    private val controller = TrackpadController(
        width,
        height,
        pointerSensitivity.coerceIn(0.25f, 3f),
        scrollSensitivity.coerceIn(0.25f, 3f)
    )
    private val touchSlop = 8f
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var lastUpX = 0f
    private var lastUpY = 0f
    private var lastUpTime = 0L
    private var touching = false
    private var moved = false
    private var dragging = false
    private var doubleTap = false
    private var pendingTap = false
    private var pointerCount = 0
    private val confirmTap = Runnable {
        controller.confirmTap().forEach(emit)
        pendingTap = false
    }
    private val beginDrag = Runnable {
        if (touching && pointerCount == 1 && !moved) {
            controller.beginDrag().forEach(emit)
            dragging = true
        }
    }

    fun accept(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> down(event)
            MotionEvent.ACTION_POINTER_DOWN -> {
                handler.removeCallbacks(beginDrag)
                handler.removeCallbacks(confirmTap)
                pendingTap = false
                if (event.pointerCount == 2) {
                    controller.secondFinger(
                        (event.getY(0) + event.getY(1)) / 2f,
                        event.eventTime
                    ).forEach(emit)
                }
                pointerCount = event.pointerCount
            }
            MotionEvent.ACTION_MOVE -> move(event)
            MotionEvent.ACTION_UP -> up(event)
            MotionEvent.ACTION_CANCEL -> cancel()
        }
    }

    fun cancel() {
        handler.removeCallbacks(beginDrag)
        handler.removeCallbacks(confirmTap)
        controller.cancel().forEach(emit)
        touching = false
        pointerCount = 0
        pendingTap = false
        dragging = false
        doubleTap = false
    }

    override fun close() {
        cancel()
    }

    private fun down(event: MotionEvent) {
        val isDoubleTap = pendingTap &&
            event.eventTime - lastUpTime <= ViewConfiguration.getDoubleTapTimeout() &&
            kotlin.math.hypot(event.x - lastUpX, event.y - lastUpY) <= touchSlop
        if (isDoubleTap) {
            handler.removeCallbacks(confirmTap)
        } else if (pendingTap) {
            handler.removeCallbacks(confirmTap)
            controller.confirmTap().forEach(emit)
        }
        pendingTap = false
        controller.down(event.x, event.y, event.eventTime)
        touching = true
        moved = false
        dragging = false
        doubleTap = isDoubleTap
        pointerCount = 1
        downX = event.x
        downY = event.y
        downTime = event.eventTime
        if (doubleTap) {
            controller.doubleClick().forEach(emit)
        } else {
            handler.removeCallbacks(beginDrag)
            handler.postDelayed(beginDrag, ViewConfiguration.getLongPressTimeout().toLong())
        }
    }

    private fun move(event: MotionEvent) {
        pointerCount = event.pointerCount
        if (event.pointerCount >= 2) {
            controller.twoFingerMove((event.getY(0) + event.getY(1)) / 2f).forEach(emit)
            return
        }
        if (kotlin.math.hypot(event.x - downX, event.y - downY) >= touchSlop) {
            moved = true
            handler.removeCallbacks(beginDrag)
        }
        controller.move(event.x, event.y, width.toFloat(), height.toFloat()).forEach(emit)
    }

    private fun up(event: MotionEvent) {
        handler.removeCallbacks(beginDrag)
        pointerCount = 0
        controller.up(event.eventTime).forEach(emit)
        touching = false
        if (!doubleTap && !moved && !dragging) {
            pendingTap = true
            lastUpX = event.x
            lastUpY = event.y
            lastUpTime = event.eventTime
            handler.postDelayed(confirmTap, ViewConfiguration.getDoubleTapTimeout().toLong())
        }
        if (event.eventTime < downTime) pendingTap = false
        doubleTap = false
        dragging = false
    }
}

internal object TouchEventSource {
    fun isPhysicalTouchscreen(source: Int): Boolean =
        (source and android.view.InputDevice.SOURCE_TOUCHSCREEN) ==
            android.view.InputDevice.SOURCE_TOUCHSCREEN
}
