package com.denartes.nomad.cursor

import android.hardware.input.InputManagerGlobal
import android.os.Handler
import android.os.HandlerThread
import android.view.Display
import android.view.InputEvent
import android.view.InputEventReceiver
import android.view.InputMonitor
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SystemTouchCapture(
    width: Int,
    height: Int,
    pointerSensitivity: Float,
    scrollSensitivity: Float,
    private val onAction: (PointerAction) -> Unit,
    private val onFailure: (Throwable) -> Unit
) : AutoCloseable {
    private val thread = HandlerThread("nomad-cursor-input-monitor").apply { start() }
    private val handler = Handler(thread.looper)
    private val closed = AtomicBoolean(false)
    private val monitor: InputMonitor
    private val gestures = GestureProcessor(width, height, pointerSensitivity, scrollSensitivity, handler, onAction)
    private var pilfered = false
    private val receiver: InputEventReceiver

    init {
        monitor = InputManagerGlobal.getInstance().monitorGestureInput(
            "Nomad Cursor experimental trackpad",
            Display.DEFAULT_DISPLAY
        )
        receiver = try {
            object : InputEventReceiver(monitor.inputChannel, thread.looper) {
            override fun onInputEvent(event: InputEvent) {
                var handled = false
                var failure: Throwable? = null
                try {
                    if (event is MotionEvent &&
                        event.source and InputDevice.SOURCE_TOUCHSCREEN == InputDevice.SOURCE_TOUCHSCREEN
                    ) {
                        if (event.actionMasked == MotionEvent.ACTION_DOWN && !pilfered) {
                            monitor.pilferPointers()
                            pilfered = true
                        }
                        if (pilfered) {
                            gestures.accept(event)
                            handled = true
                        }
                        if (event.actionMasked == MotionEvent.ACTION_UP ||
                            event.actionMasked == MotionEvent.ACTION_CANCEL
                        ) pilfered = false
                    }
                } catch (problem: Throwable) {
                    failure = problem
                }
                runCatching { finishInputEvent(event, handled) }
                failure?.let {
                    onFailure(it)
                    close()
                }
            }
            }
        } catch (failure: Throwable) {
            runCatching { monitor.dispose() }
            thread.quitSafely()
            throw failure
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val disposed = CountDownLatch(1)
        val dispose = Runnable {
            try {
                handler.removeCallbacksAndMessages(null)
                runCatching { receiver.dispose() }
                runCatching { monitor.dispose() }
                thread.quitSafely()
            } finally {
                disposed.countDown()
            }
        }
        if (android.os.Looper.myLooper() == thread.looper) {
            dispose.run()
        } else {
            if (handler.post(dispose)) disposed.await(750, TimeUnit.MILLISECONDS)
        }
    }

    private class GestureProcessor(
        width: Int,
        height: Int,
        pointerSensitivity: Float,
        scrollSensitivity: Float,
        private val handler: Handler,
        private val emit: (PointerAction) -> Unit
    ) {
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
                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(beginDrag)
                    handler.removeCallbacks(confirmTap)
                    controller.cancel().forEach(emit)
                    touching = false
                    pointerCount = 0
                    pendingTap = false
                }
            }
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
            controller.move(event.x, event.y, controllerWidth.toFloat(), controllerHeight.toFloat()).forEach(emit)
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

        private val controllerWidth = width
        private val controllerHeight = height
    }
}
