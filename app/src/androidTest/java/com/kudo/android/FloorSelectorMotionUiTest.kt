package com.kudo.android

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kudo.android.data.*
import com.kudo.android.ui.components.liquid.LiquidSlider
import com.kudo.android.ui.theme.KudoTheme
import com.kudo.android.ui.topic.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FloorSelectorMotionUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun continuousMovementTracksThePointerAtFourEightAndSixteenMillisecondInput() {
        var highest by mutableIntStateOf(2)
        var raw by mutableStateOf("1")
        compose.setContent { KudoTheme(DisplaySettings(theme = ThemeMode.DARK)) {
            val backdrop = rememberLayerBackdrop()
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Box(Modifier.fillMaxSize().background(Color.Black).layerBackdrop(backdrop))
                FloorNavigationBar(raw, { raw = it }, highest, false, null, {}, backdrop, GlassMode.LIQUID,
                    Modifier.fillMaxWidth().padding(16.dp))
            }
        } }
        val slider = compose.onNodeWithTag("floor-slider", useUnmergedTree = true)
        val thumb = compose.onNodeWithTag("liquid-slider-thumb", useUnmergedTree = true)
        for (count in listOf(2, 3, 5, 100000)) for (period in listOf(4L, 8L, 16L)) {
            compose.runOnIdle { highest = count; raw = "1" }
            compose.waitForIdle()
            val bounds = slider.fetchSemanticsNode().boundsInRoot
            val resting = thumb.fetchSemanticsNode().boundsInRoot
            val startX = resting.center.x - bounds.left
            val pressedHalf = resting.width * .75f
            val usable = bounds.width - 2f * pressedHalf
            compose.mainClock.autoAdvance = false
            try {
                slider.performTouchInput { down(Offset(startX, centerY)) }
                for (direction in listOf(1, -1)) for (step in 1..12) {
                    val progress = .8f * if (direction == 1) step / 12f else 1f - step / 12f
                    val pointerX = startX + usable * progress
                    slider.performTouchInput {
                        val previous = requireNotNull(currentPosition()).x
                        val samples = (16L / period).toInt()
                        repeat(samples) { sample ->
                            moveTo(Offset(previous + (pointerX - previous) * (sample + 1) / samples, centerY), delayMillis = period)
                        }
                    }
                    frame()
                    val expected = bounds.left + pressedHalf + usable * progress
                    // The thumb centre follows the pointer pixel-for-pixel across the effective
                    // travel (track minus the pressed thumb's full width); compare interior only,
                    // while the endpoint test below covers the first and last pixels.
                    if (progress > .1f && progress < .9f) assertEquals(
                        "$count 楼 / ${period}ms / 方向 $direction / 帧 $step 必须持续跟手",
                        expected, thumb.fetchSemanticsNode().boundsInRoot.center.x, bounds.width * .025f)
                }
            } finally {
                slider.performTouchInput { up() }
                compose.mainClock.autoAdvance = true
            }
        }
    }

    @Test fun inputAndTrackClicksFinishAtTheSelectedFloorAndSingleFloorRemainsFinite() {
        var highest by mutableIntStateOf(5)
        var raw by mutableStateOf("3")
        compose.setContent { KudoTheme(DisplaySettings()) {
            FloorNavigationBar(raw, { raw = it }, highest, false, null, {}, rememberLayerBackdrop(), GlassMode.TRANSLUCENT)
        } }
        val slider = compose.onNodeWithTag("floor-slider", useUnmergedTree = true)
        val thumb = compose.onNodeWithTag("liquid-slider-thumb", useUnmergedTree = true)
        val bounds = slider.fetchSemanticsNode().boundsInRoot
        val pressedHalf = thumb.fetchSemanticsNode().boundsInRoot.width * .75f
        val usable = bounds.width - 2f * pressedHalf
        // Tap where floor 3 sits on the effective travel (50% of range 1..5).
        slider.performTouchInput { click(Offset(pressedHalf + usable * .5f, centerY)) }
        compose.runOnIdle { assertEquals("3", raw) }
        assertEquals(bounds.center.x, thumb.fetchSemanticsNode().boundsInRoot.center.x, 2f)
        compose.onNodeWithTag("floor-input", useUnmergedTree = true).performTextReplacement("4")
        assertEquals(bounds.left + pressedHalf + usable * .75f, thumb.fetchSemanticsNode().boundsInRoot.center.x, 2f)
        compose.runOnIdle { highest = 1; raw = "1" }
        slider.performTouchInput { swipeLeft() }
        compose.runOnIdle { assertEquals("1", raw) }
        assertTrue(thumb.fetchSemanticsNode().boundsInRoot.center.x.isFinite())
    }

    @Test fun endpointTapsAndEndpointDragsStayWithinThePressedThumbTravel() {
        var highest by mutableIntStateOf(5)
        var raw by mutableStateOf("3")
        compose.setContent { KudoTheme(DisplaySettings()) {
            FloorNavigationBar(raw, { raw = it }, highest, false, null, {}, rememberLayerBackdrop(), GlassMode.TRANSLUCENT)
        } }
        val slider = compose.onNodeWithTag("floor-slider", useUnmergedTree = true)
        val thumb = compose.onNodeWithTag("liquid-slider-thumb", useUnmergedTree = true)
        val bounds = slider.fetchSemanticsNode().boundsInRoot
        val pressedHalf = thumb.fetchSemanticsNode().boundsInRoot.width * .75f
        val usable = bounds.width - 2f * pressedHalf

        // Taps in the first/last pixel still address the exact endpoint, and the rendered
        // centre lands exactly one pressed half-width inside the track.
        slider.performTouchInput { click(Offset(1f, centerY)) }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals("1", raw) }
        assertEquals(bounds.left + pressedHalf, thumb.fetchSemanticsNode().boundsInRoot.center.x, 2f)
        slider.performTouchInput { click(Offset(width - 1f, centerY)) }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals("5", raw) }
        assertEquals(bounds.right - pressedHalf, thumb.fetchSemanticsNode().boundsInRoot.center.x, 2f)

        // A short drag starting on the thumb at either endpoint must move the thumb by
        // the same pixel amount as the finger, without a frozen segment near the edge.
        for (endpoint in listOf("1", "5")) {
            compose.runOnIdle { raw = endpoint }
            compose.waitForIdle()
            val before = thumb.fetchSemanticsNode().boundsInRoot.center.x
            // Half of the effective travel guarantees a floor change without hitting
            // the opposite clamp, while still starting from an endpoint.
            val step = if (endpoint == "1") usable * .5f else -usable * .5f
            slider.performTouchInput {
                down(Offset(before - bounds.left, centerY))
                moveBy(Offset(step, 0f), delayMillis = 8)
            }
            compose.waitForIdle()
            assertEquals("端点拖动必须跟手",
                before + step, thumb.fetchSemanticsNode().boundsInRoot.center.x, 3f)
            compose.runOnIdle { assertNotEquals("端点拖动必须改变楼层", endpoint, raw) }
            slider.performTouchInput { up() }
            compose.waitForIdle()
        }
    }
    @Test fun endpointTapGlidesToTheSelectedFloorInsteadOfSnapping() {
        var highest by mutableIntStateOf(5)
        var raw by mutableStateOf("3")
        compose.setContent { KudoTheme(DisplaySettings()) {
            FloorNavigationBar(raw, { raw = it }, highest, false, null, {}, rememberLayerBackdrop(), GlassMode.TRANSLUCENT)
        } }
        val slider = compose.onNodeWithTag("floor-slider", useUnmergedTree = true)
        val thumb = compose.onNodeWithTag("liquid-slider-thumb", useUnmergedTree = true)
        val bounds = slider.fetchSemanticsNode().boundsInRoot
        val pressedHalf = thumb.fetchSemanticsNode().boundsInRoot.width * .75f
        val startX = thumb.fetchSemanticsNode().boundsInRoot.center.x
        val endX = bounds.right - pressedHalf

        compose.mainClock.autoAdvance = false
        try {
            slider.performTouchInput { click(Offset(width - 1f, centerY)) }
            val positions = mutableListOf<Float>()
            repeat(16) {
                frame()
                positions += thumb.fetchSemanticsNode().boundsInRoot.center.x
            }
            compose.runOnIdle { assertEquals("点击末端的选中楼层应立即更新", "5", raw) }
            assertTrue("端点点击应经过中间位置而不是瞬移：$positions",
                positions.any { it > startX + 1f && it < endX - 1f })
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.waitForIdle()
        assertEquals(endX, thumb.fetchSemanticsNode().boundsInRoot.center.x, 2f)
    }

    @Test fun aSmallMoveWithinOneFloorStillMovesTheRenderedSlider() {
        var raw by mutableStateOf("3")
        compose.setContent { KudoTheme(DisplaySettings(theme = ThemeMode.DARK)) {
            val backdrop = rememberLayerBackdrop()
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Box(Modifier.fillMaxSize().background(Color.Black).layerBackdrop(backdrop))
                FloorNavigationBar(raw, { raw = it }, 5, false, null, {}, backdrop, GlassMode.LIQUID,
                    Modifier.fillMaxWidth().padding(16.dp))
            }
        } }
        val slider = compose.onNodeWithTag("floor-slider", useUnmergedTree = true)
        val thumb = compose.onNodeWithTag("liquid-slider-thumb", useUnmergedTree = true)
        val bounds = slider.fetchSemanticsNode().boundsInRoot
        val usable = bounds.width - thumb.fetchSemanticsNode().boundsInRoot.width * 1.5f
        val movement = usable / 4f * .24f
        compose.mainClock.autoAdvance = false
        try {
            slider.performTouchInput { down(center) }
            repeat(60) { frame() }
            val before = yellowEdge(slider)
            slider.performTouchInput { moveBy(Offset(movement, 0f), delayMillis = 4) }
            frame()
            compose.runOnIdle { assertEquals("楼层号还没有跨过取整边界", "3", raw) }
            val after = yellowEdge(slider)
            assertTrue("小于半楼的移动也必须在下一帧显示：before=$before after=$after movement=$movement",
                after - before > movement * .4f)
        } finally {
            slider.performTouchInput { cancel() }
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun narrowSliderCanSelectAndDragThroughTheMiddleOfItsRange() {
        var value by mutableFloatStateOf(50f)
        compose.setContent {
            val backdrop = rememberLayerBackdrop()
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Box(Modifier.matchParentSize().background(Color.White).layerBackdrop(backdrop))
                LiquidSlider(
                    value = { value },
                    onValueChange = { value = it },
                    valueRange = 0f..100f,
                    backdrop = backdrop,
                    modifier = Modifier.width(50.dp).testTag("narrow-slider"),
                )
            }
        }
        val slider = compose.onNodeWithTag("narrow-slider")
        val thumb = compose.onNodeWithTag("liquid-slider-thumb")
        val track = slider.fetchSemanticsNode().boundsInRoot

        slider.performTouchInput { click(Offset(1f, centerY)) }
        compose.runOnIdle { assertEquals(0f, value, .01f) }
        slider.performTouchInput { click(Offset(width / 2f, centerY)) }
        compose.runOnIdle { assertEquals(50f, value, .01f) }
        assertEquals(track.center.x, thumb.fetchSemanticsNode().boundsInRoot.center.x, 2f)
        slider.performTouchInput { click(Offset(width - 1f, centerY)) }
        compose.runOnIdle { assertEquals(100f, value, .01f) }

        val start = thumb.fetchSemanticsNode().boundsInRoot.center.x - track.left
        slider.performTouchInput {
            down(Offset(start, centerY))
            moveTo(Offset(width / 2f, centerY), delayMillis = 100)
        }
        try {
            compose.runOnIdle { assertEquals(50f, value, 2f) }
            assertEquals(track.center.x, thumb.fetchSemanticsNode().boundsInRoot.center.x, 2f)
        } finally {
            slider.performTouchInput { up() }
        }
    }

    @Test fun fillAndRailNeverShowOutsideTheThumbAtRangeEnds() {
        var value by mutableFloatStateOf(0f)
        var density = Density(1f)
        compose.setContent {
            density = LocalDensity.current
            KudoTheme(DisplaySettings(theme = ThemeMode.DARK)) {
                val backdrop = rememberLayerBackdrop()
                Box(Modifier.fillMaxSize().background(Color.Black).layerBackdrop(backdrop), contentAlignment = Alignment.Center) {
                    LiquidSlider(
                        value = { value },
                        onValueChange = { value = it },
                        valueRange = 0f..100f,
                        backdrop = backdrop,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(48.dp)
                            .testTag("range-end-slider"),
                    )
                }
            }
        }
        val slider = compose.onNodeWithTag("range-end-slider")
        val thumb = compose.onNodeWithTag("liquid-slider-thumb", useUnmergedTree = true)
        val fill = compose.onNodeWithTag("liquid-slider-fill", useUnmergedTree = true)
        val rail = compose.onNodeWithTag("liquid-slider-rail", useUnmergedTree = true)
        val tolerance = with(density) { 2.dp.toPx() }

        compose.runOnIdle { value = 0f }
        compose.waitForIdle()
        val minYellow = yellowColumns(slider.captureToImage().toPixelMap())
        assertTrue("最小位置不应露出黄色填充：$minYellow", minYellow.isEmpty())
        // Rail and fill must start at the same x. A wider rail leaves a grey stub outside
        // the fill that only the resting thumb could hide, and the thumb stops hiding it
        // while pressed (it turns into transparent glass) and while a settle squeezes it.
        assertEquals(
            "最小位置灰轨与填充应同起点，不留拇指中心外侧的灰轨",
            rail.fetchSemanticsNode().boundsInRoot.left,
            fill.fetchSemanticsNode().boundsInRoot.left,
            tolerance
        )

        compose.runOnIdle { value = 100f }
        compose.waitForIdle()
        val maxPixels = slider.captureToImage().toPixelMap()
        assertTrue("最大位置应有黄色填充", yellowColumns(maxPixels).isNotEmpty())
        val bounds = slider.fetchSemanticsNode().boundsInRoot
        val thumbBounds = thumb.fetchSemanticsNode().boundsInRoot
        // The resting thumb covers the end of the fill in the composed screenshot.
        val fillEnd = fill.fetchSemanticsNode().boundsInRoot.right
        assertEquals(
            "最大位置黄色填充终点应落在拇指中心",
            thumbBounds.center.x, fillEnd, tolerance
        )
        assertEquals(
            "最大位置灰轨与填充应同终点",
            rail.fetchSemanticsNode().boundsInRoot.right,
            fillEnd,
            tolerance
        )
        val thumbRight = thumbBounds.right - bounds.left
        val leaked = (0 until maxPixels.width).filter { x ->
            x > thumbRight + tolerance && (0 until maxPixels.height).any { y ->
                val color = maxPixels[x, y]
                maxOf(color.red, color.green, color.blue) > .05f
            }
        }
        assertTrue("最大位置拇指右侧不应再露出轨道：$leaked", leaked.isEmpty())
    }

    @Test fun floorSliderKeepsFixedTrackSpanInsideThumbAtBothEnds() {
        var raw by mutableStateOf("1")
        var density = Density(1f)
        compose.setContent {
            density = LocalDensity.current
            KudoTheme(DisplaySettings(theme = ThemeMode.DARK)) {
                val backdrop = rememberLayerBackdrop()
                Box(Modifier.fillMaxSize().background(Color.Black).layerBackdrop(backdrop), contentAlignment = Alignment.Center) {
                    FloorNavigationBar(raw, { raw = it }, 5, false, null, {}, backdrop, GlassMode.TRANSLUCENT,
                        Modifier.fillMaxWidth().padding(16.dp))
                }
            }
        }
        val slider = compose.onNodeWithTag("floor-slider", useUnmergedTree = true)
        val thumb = compose.onNodeWithTag("liquid-slider-thumb", useUnmergedTree = true)
        val rail = compose.onNodeWithTag("liquid-slider-rail", useUnmergedTree = true)
        val fill = compose.onNodeWithTag("liquid-slider-fill", useUnmergedTree = true)
        val bounds = slider.fetchSemanticsNode().boundsInRoot
        val restingThumb = thumb.fetchSemanticsNode().boundsInRoot
        val pressedHalf = restingThumb.width * .75f
        val pressedInset = pressedHalf * .6f
        val tolerance = with(density) { 2.dp.toPx() }

        val restingRail = rail.fetchSemanticsNode().boundsInRoot
        assertEquals("resting rail left inset", bounds.left + pressedInset, restingRail.left, tolerance)
        assertEquals("resting rail right inset", bounds.right - pressedInset, restingRail.right, tolerance)
        assertEquals("fill shares rail span start", restingRail.left, fill.fetchSemanticsNode().boundsInRoot.left, tolerance)

        compose.mainClock.autoAdvance = false
        try {
            slider.performTouchInput { down(Offset(restingThumb.center.x - bounds.left, centerY)) }
            repeat(45) { frame() }
            val pressedRail = rail.fetchSemanticsNode().boundsInRoot
            assertEquals("rail span must stay fixed while pressed", restingRail.left, pressedRail.left, tolerance)
            assertEquals("rail span must stay fixed while pressed", restingRail.right, pressedRail.right, tolerance)
            val pressedLeftEdge = restingThumb.left - restingThumb.width * .25f
            assertEquals("pressed left end sits 0.3 of pressed thumb width inside it",
                pressedInset, pressedRail.left - pressedLeftEdge, tolerance)
        } finally {
            slider.performTouchInput { cancel() }
            compose.mainClock.autoAdvance = true
        }
        compose.waitForIdle()

        compose.runOnIdle { raw = "5" }
        compose.waitForIdle()
        val maxRestingThumb = thumb.fetchSemanticsNode().boundsInRoot
        val maxRail = rail.fetchSemanticsNode().boundsInRoot
        assertEquals("max floor rail right inset", bounds.right - pressedInset, maxRail.right, tolerance)
        assertEquals("max floor fill must end at the fixed rail end", maxRail.right,
            fill.fetchSemanticsNode().boundsInRoot.right, tolerance)
        assertTrue("resting thumb must enclose the rail end", maxRail.right <= maxRestingThumb.right + tolerance)

        val maxCenter = maxRestingThumb.center.x - bounds.left
        compose.mainClock.autoAdvance = false
        try {
            slider.performTouchInput { down(Offset(maxCenter, centerY)) }
            repeat(45) { frame() }
            val pressedRail = rail.fetchSemanticsNode().boundsInRoot
            val pressedFill = fill.fetchSemanticsNode().boundsInRoot
            assertEquals("rail span must stay fixed at max floor while pressed", maxRail.left, pressedRail.left, tolerance)
            assertEquals("rail span must stay fixed at max floor while pressed", maxRail.right, pressedRail.right, tolerance)
            assertEquals("max floor fill must reach the fixed rail end while pressed", pressedRail.right, pressedFill.right, tolerance)
            val pressedRightEdge = maxRestingThumb.right + restingThumb.width * .25f
            assertEquals("pressed right end sits 0.3 of pressed thumb width inside it",
                pressedInset, pressedRightEdge - pressedRail.right, tolerance)
        } finally {
            slider.performTouchInput { cancel() }
            compose.mainClock.autoAdvance = true
        }
    }

    private fun yellowColumns(pixels: PixelMap): List<Int> {
        val center = pixels.height / 2
        return (0 until pixels.width).filter { x ->
            (center - 2..center + 2).any { y -> isYellow(pixels[x, y]) }
        }
    }

    private fun isYellow(color: Color) =
        color.red > .85f && color.green in .4f.. .85f && color.blue < .3f

    private fun yellowEdge(slider: SemanticsNodeInteraction): Int {
        val pixels = slider.captureToImage().toPixelMap()
        return yellowColumns(pixels).lastOrNull() ?: error("黄色轨道应可见")
    }

    private fun frame() { compose.mainClock.advanceTimeByFrame(); SystemClock.sleep(16) }
}
