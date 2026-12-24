package com.denartes.nomad.cursor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackpadControllerTest {
    @Test
    fun boundedDemoMovementClampsItsVisualCursor() {
        val controller = TrackpadController(100, 100)
        controller.down(20f, 20f, 0)
        val movement = controller.move(80f, 20f, 100f, 100f)
        assertEquals(PointerAction.Type.HOVER, movement.single().type)
        assertEquals(99f, controller.cursorX)
        assertTrue(controller.up(100).isEmpty())
    }

    @Test
    fun relativeMovementExceedsDisplayDimensionsIndefinitelyInBothDirections() {
        fun cumulativeMovement(start: Float, end: Float): Int {
            val controller = TrackpadController(1080, 2340, movementMode = MovementMode.RELATIVE)
            var total = 0
            repeat(1_000) { index ->
                val time = index * 2_000L
                controller.down(start, 0f, time)
                total += controller.move(end, 0f, 1080f, 2340f).sumOf {
                    assertEquals(PointerAction.Type.RELATIVE_MOVE, it.type)
                    it.x
                }
                controller.up(time + 1_000L)
            }
            return total
        }

        assertTrue(cumulativeMovement(0f, 100f) > 1080)
        assertTrue(cumulativeMovement(100f, 0f) < -1080)
    }

    @Test
    fun relativeMovementPreservesFractionalDeltas() {
        val controller = TrackpadController(
            1080,
            2340,
            pointerSensitivity = 0.25f,
            movementMode = MovementMode.RELATIVE
        )
        controller.down(0f, 0f, 0)
        assertTrue(controller.move(9f, 0f, 1080f, 2340f).isEmpty())
        assertTrue(controller.move(10f, 0f, 1080f, 2340f).isEmpty())
        assertTrue(controller.move(11f, 0f, 1080f, 2340f).isEmpty())
        assertEquals(1, controller.move(12f, 0f, 1080f, 2340f).single().x)
    }

    @Test
    fun repositioningFingerDoesNotCreateRelativeMovementJump() {
        val controller = TrackpadController(1080, 2340, movementMode = MovementMode.RELATIVE)
        controller.down(500f, 300f, 0)
        controller.move(510f, 300f, 1080f, 2340f)
        controller.up(100)

        controller.down(2f, 3f, 200)
        assertTrue(controller.move(3f, 3f, 1080f, 2340f).isEmpty())
        assertEquals(13, controller.move(23f, 3f, 1080f, 2340f).single().x)
    }

    @Test
    fun tapIsDeferredUntilConfirmedAndDoubleTapProducesTwoClicks() {
        val controller = TrackpadController(100, 100)
        controller.down(20f, 20f, 0)
        controller.up(50)
        assertEquals(2, controller.confirmTap().size)

        controller.down(20f, 20f, 100)
        val doubleClick = controller.doubleClick()
        assertEquals(4, doubleClick.size)
        assertTrue(doubleClick.all { it.button == MouseButton.PRIMARY })
    }

    @Test
    fun longPressDragReleasesButtonOnUpAndCancel() {
        val controller = TrackpadController(100, 100)
        controller.down(20f, 20f, 0)
        assertEquals(PointerAction.Type.DOWN, controller.beginDrag().single().type)
        assertEquals(PointerAction.Type.MOVE, controller.move(40f, 20f, 100f, 100f).single().type)
        assertEquals(PointerAction.Type.UP, controller.up(500).single().type)

        controller.down(20f, 20f, 600)
        controller.beginDrag()
        assertEquals(PointerAction.Type.UP, controller.cancel().single().type)
    }

    @Test
    fun twoFingerTapClicksSecondaryAndMovementScrolls() {
        val controller = TrackpadController(100, 100)
        controller.down(20f, 20f, 0)
        controller.secondFinger(50f, 10)
        assertEquals(MouseButton.SECONDARY, controller.up(100).first().button)

        controller.down(20f, 20f, 200)
        controller.secondFinger(50f, 210)
        assertEquals(PointerAction.Type.SCROLL, controller.twoFingerMove(30f).single().type)
        assertTrue(controller.up(500).isEmpty())
    }
}
