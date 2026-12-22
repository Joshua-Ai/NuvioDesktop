package com.nuvio.app.features.player.desktop

import java.awt.Insets
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopWindowGeometryTest {
    @Test
    fun primaryScreenUsesNativeMaximizeBounds() {
        assertNull(desktopMaximizedBounds(true, Rectangle(0, 0, 2327, 1309), Insets(0, 0, 44, 0)))
    }

    @Test
    fun secondaryScreenKeepsItsOwnTaskbarAndNegativeOrigin() {
        val screen = Rectangle(-1920, -120, 1920, 1080)
        val taskbar = Insets(0, 50, 0, 0)
        assertEquals(Rectangle(-1870, -120, 1870, 1080), desktopMaximizedBounds(false, screen, taskbar))
    }

    private fun geometry(width: Float, height: Float) =
        DesktopWindowGeometry(x = 100f, y = 100f, width = width, height = height)

    @Test
    fun slivers_saved_during_window_transitions_are_not_usable() {
        assertFalse(geometry(width = 1f, height = 38f).hasUsableSize)
        assertFalse(geometry(width = 1f, height = 133f).hasUsableSize)
        assertFalse(geometry(width = 1280f, height = 1f).hasUsableSize)
    }

    @Test
    fun normal_window_sizes_are_usable() {
        assertTrue(geometry(width = 1280f, height = 820f).hasUsableSize)
        assertTrue(geometry(width = 200f, height = 200f).hasUsableSize)
    }

    @Test
    fun oversized_geometry_from_a_bigger_monitor_is_clamped_to_the_work_area() {
        // Saved on an ultrawide, restored on a 1280x800 panel (taskbar below).
        val clamped = clampDesktopWindowGeometry(
            DesktopWindowGeometry(x = -900f, y = -300f, width = 3000f, height = 1600f),
            Rectangle(0, 0, 1280, 760),
        )
        assertEquals(1280f, clamped.width)
        assertEquals(760f, clamped.height)
        assertTrue(clamped.x >= -1080f && clamped.x <= 1080f)
        // Title bar back on-screen.
        assertEquals(0f, clamped.y)
    }

    @Test
    fun geometry_inside_the_work_area_is_unchanged() {
        val geometry = DesktopWindowGeometry(x = 100f, y = 80f, width = 1280f, height = 700f)
        assertEquals(
            geometry,
            clampDesktopWindowGeometry(geometry, Rectangle(0, 0, 1920, 1040)),
        )
    }

    @Test
    fun negative_origin_monitor_keeps_its_placement() {
        val geometry = DesktopWindowGeometry(x = -1800f, y = 40f, width = 1200f, height = 800f)
        assertEquals(
            geometry,
            clampDesktopWindowGeometry(geometry, Rectangle(-1920, 0, 1920, 1040)),
        )
    }
}
