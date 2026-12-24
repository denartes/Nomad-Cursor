package com.denartes.nomad.cursor

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View

class TrackpadActivity : Activity() {
    private lateinit var connection: AdbPrivilegedConnection
    private var bridge: UhidBridge? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TrackpadSurface())
        bridge = UhidBridge(this, onDiagnostic = { message -> DiagnosticLog.add(this, message) })
        connection = AdbPrivilegedConnection(this) { message ->
            if (message == "CONNECTION_ENDPOINT") {
                connection.connectionPort?.let { port ->
                    connection.connectAsync { result ->
                        result.onSuccess {
                            if (bridge?.ready != true) bridge?.start(port)
                        }.onFailure {
                            DiagnosticLog.add(this, "Trackpad test ADB connection failed: ${FailureDetails.describe("Trackpad test", it)}")
                        }
                    }
                }
            }
        }
        connection.startDiscovery()
        DiagnosticLog.add(this, "Trackpad gesture test opened; UHID initialization is being attempted.")
    }

    override fun onDestroy() {
        connection.close()
        bridge?.close()
        super.onDestroy()
    }

    private inner class TrackpadSurface : View(this@TrackpadActivity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val settings = getSharedPreferences(PointerSettings.PREFERENCES, MODE_PRIVATE)
        private val controller = TrackpadController(
            1080,
            2340,
            pointerSensitivity = settings.getFloat(PointerSettings.POINTER_SENSITIVITY, 1f),
            scrollSensitivity = settings.getFloat(PointerSettings.SCROLL_SENSITIVITY, 1f)
        )
        private val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                controller.confirmTap().forEach { bridge?.perform(it) }
                invalidate()
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                controller.doubleClick().forEach { bridge?.perform(it) }
                invalidate()
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                controller.beginDrag().forEach { bridge?.perform(it) }
                invalidate()
            }
        })

        init {
            setBackgroundColor(Color.rgb(25, 30, 38))
            isFocusable = true
            contentDescription = "Trackpad test surface. Tap, drag and use two fingers."
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> controller.down(event.x, event.y, event.eventTime)
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount == 2) controller.secondFinger(
                        (event.getY(0) + event.getY(1)) / 2f, event.eventTime
                    ).forEach { bridge?.perform(it) }
                }
                MotionEvent.ACTION_MOVE -> if (event.pointerCount >= 2) {
                    controller.twoFingerMove((event.getY(0) + event.getY(1)) / 2f).forEach { bridge?.perform(it) }
                } else controller.move(event.x, event.y, width.toFloat(), height.toFloat()).forEach { bridge?.perform(it) }
                MotionEvent.ACTION_UP -> controller.up(event.eventTime).forEach { bridge?.perform(it) }
                MotionEvent.ACTION_CANCEL -> controller.cancel().forEach { bridge?.perform(it) }
            }
            detector.onTouchEvent(event)
            invalidate()
            return true
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            paint.color = Color.WHITE
            paint.textSize = 42f
            canvas.drawText("TRACKPAD TEST", 48f, 90f, paint)
            paint.textSize = 30f
            canvas.drawText("Experimental surface · no system interception", 48f, 145f, paint)
            paint.color = Color.CYAN
            canvas.drawCircle(controller.cursorX * width / 1080f, controller.cursorY * height / 2340f, 18f, paint)
            paint.color = Color.LTGRAY
            canvas.drawText("One finger: move · tap: click · hold: drag", 48f, height - 110f, paint)
            canvas.drawText("Two finger: scroll · two-finger tap: right click", 48f, height - 60f, paint)
        }
    }
}
