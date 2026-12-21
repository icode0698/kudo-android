package com.kudo.android

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kudo.android.data.*
import com.kudo.android.ui.account.SettingsScreen
import com.kudo.android.ui.components.CommunityButton
import com.kudo.android.ui.components.CommunitySheet
import com.kudo.android.ui.components.LocalSheetExpandGrowth
import com.kudo.android.ui.theme.KudoTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SheetGestureUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun sheetTracksFingerReturnsFromSmallDragAndDismissesWithoutChangingSettings() {
        var updates = 0
        compose.setContent { KudoTheme(DisplaySettings()) { SettingsScreen(DisplaySettings(), { updates++ }, null, {}, {}, {}) } }
        compose.onNodeWithText("主题风格").performClick()
        val handle = compose.onNodeWithTag("sheet-drag-handle").assertIsDisplayed()
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        val top = sheet.fetchSemanticsNode().boundsInRoot.top
        handle.performTouchInput { down(center); moveBy(Offset(0f, 100f)); advanceEventTime(300) }
        assertTrue(sheet.fetchSemanticsNode().boundsInRoot.top > top + 10f)
        handle.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(top, sheet.fetchSemanticsNode().boundsInRoot.top, 2f)
        handle.performTouchInput { swipe(center, center + Offset(0f, 550f), 600) }
        sheet.assertDoesNotExist()
        compose.onNodeWithText("主题风格").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, updates) }
    }

    @Test fun scrollingContentConsumesDragBeforeTheSheetAndOverflowAtTopDismisses() {
        val visibility = MutableTransitionState(true)
        compose.setContent { KudoTheme(DisplaySettings()) {
            CommunitySheet(visibility, "长列表", { visibility.targetState = false }) {
                repeat(50) { Text("条目 $it", Modifier.fillMaxWidth().height(48.dp)) }
            }
        } }
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        val top = sheet.fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithText("条目 30").performScrollTo()
        compose.onNode(hasScrollAction()).performTouchInput { swipe(center, center + Offset(0f, 160f), 600) }
        sheet.assertIsDisplayed()
        assertEquals(top, sheet.fetchSemanticsNode().boundsInRoot.top, 2f)
        compose.onNodeWithText("条目 0").assertIsNotDisplayed().performScrollTo()
        compose.onNode(hasScrollAction()).performTouchInput { swipe(center, center + Offset(0f, 600f), 600) }
        sheet.assertDoesNotExist()
    }

    @Test fun expandableSheetHandsOffListScrollWithinSameGesture() {
        val visibility = MutableTransitionState(true)
        var listState: LazyListState? = null
        compose.setContent { KudoTheme(DisplaySettings()) {
            CommunitySheet(visibility, "长回复", { visibility.targetState = false },
                expandable = true, expandedTopInset = 64.dp, animateContentHeight = true) {
                val state = rememberLazyListState()
                listState = state
                LazyColumn(state = state, modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp).testTag("expand-list")) {
                    items(80) { Text("回复 $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        val initialTop = sheet.fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithTag("expand-list").performTouchInput {
            down(center)
            repeat(20) { moveBy(Offset(0f, -80f)); advanceEventTime(16) }
            // 到顶后继续上滑：列表必须在同一手势内接续滚动，面板不再位移
            repeat(4) { moveBy(Offset(0f, -80f)); advanceEventTime(16) }
            up()
        }
        compose.waitForIdle()
        val state = listState!!
        assertTrue(state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 0)
        assertTrue(sheet.fetchSemanticsNode().boundsInRoot.top < initialTop - 10f)
    }

    @Test fun expandableSheetStopsMovingAtTopWhileListKeepsScrolling() {
        val visibility = MutableTransitionState(true)
        var listState: LazyListState? = null
        compose.setContent { KudoTheme(DisplaySettings()) {
            CommunitySheet(visibility, "长回复", { visibility.targetState = false },
                expandable = true, expandedTopInset = 64.dp, animateContentHeight = true) {
                val state = rememberLazyListState()
                listState = state
                LazyColumn(state = state, modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp).testTag("expand-list")) {
                    items(80) { Text("回复 $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        val state = listState!!
        // 第一段手势上滑到顶；抬手后 fullyExpanded 直接 return，面板停在顶部不再有后台补间。
        compose.onNodeWithTag("expand-list").performTouchInput {
            down(center)
            repeat(20) { moveBy(Offset(0f, -80f)); advanceEventTime(16) }
            up()
        }
        compose.waitForIdle()
        val topAtReach = sheet.fetchSemanticsNode().boundsInRoot.top
        val scrollAtReach = state.firstVisibleItemIndex * 1000 + state.firstVisibleItemScrollOffset
        // 第二段手势继续上滑：面板 top 必须保持不动，列表偏移必须继续增长。
        // 这验证了展开行程与关闭行程共用同一个 layout-phase 位移后，到顶交接不再有空档帧。
        compose.onNodeWithTag("expand-list").performTouchInput {
            down(center)
            repeat(6) { moveBy(Offset(0f, -80f)); advanceEventTime(16) }
            up()
        }
        compose.waitForIdle()
        assertEquals(topAtReach, sheet.fetchSemanticsNode().boundsInRoot.top, 2f)
        assertTrue(state.firstVisibleItemIndex * 1000 + state.firstVisibleItemScrollOffset > scrollAtReach)
    }

    @Test fun expandableSheetDefersGeometryPinningUntilFirstGesture() {
        val visibility = MutableTransitionState(true)
        var growth = 0.dp
        compose.setContent { KudoTheme(DisplaySettings()) {
            CommunitySheet(visibility, "长回复", { visibility.targetState = false },
                expandable = true, expandedTopInset = 64.dp, animateContentHeight = true) {
                growth = LocalSheetExpandGrowth.current
                val state = rememberLazyListState()
                LazyColumn(state = state, modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp).testTag("expand-list")) {
                    items(80) { Text("回复 $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        // 用户还没起手不能定型：入场动画结束后才加载完的回复，折叠高度要能继续跟随内容。
        // 此前 pin 在 isIdle 的静止帧就置位，占位内容的高度会被锁死，顺带关掉 animateContentSize。
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(0.dp, growth) }
        val idleTop = sheet.fetchSemanticsNode().boundsInRoot.top
        // 首次手势当帧定型，此后整段手势不再改布局。
        compose.onNodeWithTag("expand-list").performTouchInput {
            down(center)
            repeat(4) { moveBy(Offset(0f, -60f)); advanceEventTime(16) }
        }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue("geometry should pin on the first gesture, growth=$growth", growth > 0.dp) }
        compose.onNodeWithTag("expand-list").performTouchInput { up() }
        compose.waitForIdle()
        // 定型只改布局尺寸、不改变折叠视觉位置；上滑已经把行程撑开。
        assertTrue(sheet.fetchSemanticsNode().boundsInRoot.top < idleTop - 10f)
    }

    @Test fun expandableSheetCollapsedHeightFollowsRepliesLoadedAfterEnter() {
        val visibility = MutableTransitionState(true)
        var count by mutableStateOf(2)
        var growth = 0.dp
        compose.setContent { KudoTheme(DisplaySettings()) {
            CommunitySheet(visibility, "长回复", { visibility.targetState = false },
                expandable = true, expandedTopInset = 64.dp, animateContentHeight = true) {
                growth = LocalSheetExpandGrowth.current
                Column(Modifier.fillMaxWidth()) {
                    repeat(count) { Text("回复 $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        compose.waitForIdle()
        val topBefore = sheet.fetchSemanticsNode().boundsInRoot.top
        // 回复在入场动画结束后才加载完：折叠高度必须继续跟着内容长，而不是停在占位高度。
        compose.runOnIdle { count = 12 }
        compose.waitForIdle()
        val topAfter = sheet.fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle { assertEquals(0.dp, growth) }
        assertTrue("collapsed sheet must grow with late content: $topBefore -> $topAfter", topAfter < topBefore - 8f)
    }

    @Test fun expandableSheetHandleRetractsTravelBeforeDraggingDown() {
        val visibility = MutableTransitionState(true)
        var densityValue = 1f
        compose.setContent { KudoTheme(DisplaySettings()) {
            densityValue = LocalDensity.current.density
            CommunitySheet(visibility, "长回复", { visibility.targetState = false },
                expandable = true, expandedTopInset = 64.dp, animateContentHeight = true) {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
                    items(80) { Text("回复 $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        val handle = compose.onNodeWithTag("sheet-drag-handle")
        compose.waitForIdle()
        val collapsedTop = sheet.fetchSemanticsNode().boundsInRoot.top
        // 从把手上拖 16dp（不到 20dp 展开阈值），再往下拖 6dp 后松手：
        // 下拉必须先退回展开行程，整块面板回到折叠位置，不能停在半开高度。
        // 注入坐标是像素，按 density 换算成 dp。
        handle.performTouchInput {
            down(center)
            moveBy(Offset(0f, -16f * densityValue)); advanceEventTime(200)
            moveBy(Offset(0f, 6f * densityValue)); advanceEventTime(200)
        }
        handle.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(collapsedTop, sheet.fetchSemanticsNode().boundsInRoot.top, 2f)
    }

    @Test fun expandableSheetReturnsToCollapsedWhenReleasedDuringAListDragBack() {
        val visibility = MutableTransitionState(true)
        var density = 1f
        compose.setContent { KudoTheme(DisplaySettings()) {
            density = LocalDensity.current.density
            CommunitySheet(visibility, "长回复", { visibility.targetState = false },
                expandable = true, expandedTopInset = 64.dp) {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 96.dp).testTag("expand-list")) {
                    items(80) { Text("回复 $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        val list = compose.onNodeWithTag("expand-list")
        val collapsedTop = sheet.fetchSemanticsNode().boundsInRoot.top
        list.performTouchInput {
            down(center)
            repeat(6) { moveBy(Offset(0f, -16f * density), delayMillis = 16) }
            advanceEventTime(160)
            repeat(4) { moveBy(Offset(0f, 4f * density), delayMillis = 16) }
        }
        try {
            assertTrue(collapsedTop - sheet.fetchSemanticsNode().boundsInRoot.top > 40f * density)
        } finally {
            list.performTouchInput { up() }
        }
        compose.waitForIdle()
        assertEquals(collapsedTop, sheet.fetchSemanticsNode().boundsInRoot.top, 2f)
    }

    @Test fun expandableSheetCollapsedHeightFollowsRepliesAfterAbortedDrag() {
        val visibility = MutableTransitionState(true)
        var count by mutableStateOf(2)
        var density = 1f
        var growth = 0.dp
        compose.setContent { KudoTheme(DisplaySettings()) {
            density = LocalDensity.current.density
            CommunitySheet(visibility, "长回复", { visibility.targetState = false },
                expandable = true, expandedTopInset = 64.dp, animateContentHeight = true) {
                growth = LocalSheetExpandGrowth.current
                repeat(count) { Text("回复 $it", Modifier.fillMaxWidth().height(48.dp)) }
            }
        } }
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        val handle = compose.onNodeWithTag("sheet-drag-handle")
        val collapsedTop = sheet.fetchSemanticsNode().boundsInRoot.top
        // 上拖 16dp（不到 20dp 展开阈值）后松手，未达阈值必须回弹到折叠位置。
        handle.performTouchInput { down(center); moveBy(Offset(0f, -16f * density)) }
        try {
            compose.runOnIdle { assertTrue(growth > 0.dp) }
        } finally {
            handle.performTouchInput { up() }
        }
        compose.waitForIdle()
        assertEquals(collapsedTop, sheet.fetchSemanticsNode().boundsInRoot.top, 2f)
        compose.runOnIdle { count = 12 }
        assertTrue(sheet.fetchSemanticsNode().boundsInRoot.top < collapsedTop - 8f)
    }

    @Test fun expandableSheetConsumesUpdatedTopInsetBeforeHandingOffToTheList() {
        val visibility = MutableTransitionState(true)
        var inset by mutableStateOf(Dp.Unspecified)
        var listState: LazyListState? = null
        var densityValue = 1f
        compose.setContent { KudoTheme(DisplaySettings()) {
            densityValue = LocalDensity.current.density
            CommunitySheet(visibility, "长回复", { visibility.targetState = false },
                expandable = true, expandedTopInset = inset, animateContentHeight = true) {
                val state = rememberLazyListState()
                listState = state
                LazyColumn(state = state, modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp).testTag("expand-list")) {
                    items(80) { Text("回复 $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        val list = compose.onNodeWithTag("expand-list")
        // 组合时 inset 还是 Dp.Unspecified，顶栏测量后才更新；嵌套滚动连接在首次组合时已创建。
        compose.waitForIdle()
        compose.runOnIdle { inset = 64.dp }
        compose.waitForIdle()
        fun scroll() = listState!!.let { it.firstVisibleItemIndex * 1_000_000f + it.firstVisibleItemScrollOffset }
        val samples = mutableListOf<Pair<Float, Float>>()
        var previous = Float.MAX_VALUE
        var flat = 0
        var steps = 0
        list.performTouchInput { down(center) }
        // 先走 20dp 吃掉触摸容差（注入坐标是像素，按 density 换算），再逐步 8dp 慢拖，
        // 直到面板连续两步不再上移（= 行程到顶），记录每一步的面板位置与列表偏移。
        // 8dp 步长让「旧 inset 多吃的 64dp」对应 8 步，与判定阈值 2 步有足够距离。
        list.performTouchInput { moveBy(Offset(0f, -20f * densityValue)); advanceEventTime(16) }
        compose.waitForIdle()
        while (steps < 80 && flat < 2) {
            list.performTouchInput { moveBy(Offset(0f, -8f * densityValue)); advanceEventTime(16) }
            compose.waitForIdle()
            val top = sheet.fetchSemanticsNode().boundsInRoot.top
            samples += top to scroll()
            flat = if (top >= previous - .5f) flat + 1 else 0
            previous = top
            steps++
        }
        list.performTouchInput { up() }
        assertEquals("panel should reach the top within the drag", 2, flat)
        val stopIndex = samples.size - 2
        val listStart = samples.indexOfFirst { it.second > 0f }
        // 面板到顶后必须当帧把余量交给列表。按旧 inset（组合时的 0）消费会再多吃掉约一个顶栏高度，
        // 表现为面板看着已经到顶、列表却要再滑一段才开始动。
        assertTrue(
            "list must take over right after the panel stops, stop=$stopIndex listStart=$listStart",
            listStart >= 0 && listStart - stopIndex <= 2
        )
        assertTrue(
            "panel must stop below the top bar, top=${samples[stopIndex].first} inset=${64f * densityValue}",
            samples[stopIndex].first >= 64f * densityValue - 6f
        )
    }

    @Test fun expandableSheetExpandThresholdIsTwentyDp() {
        val visibility = MutableTransitionState(true)
        var density = 1f
        compose.setContent { KudoTheme(DisplaySettings()) {
            density = LocalDensity.current.density
            CommunitySheet(visibility, "长回复", { visibility.targetState = false },
                expandable = true, expandedTopInset = 64.dp, animateContentHeight = true) {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
                    items(80) { Text("回复 $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        val handle = compose.onNodeWithTag("sheet-drag-handle")
        compose.waitForIdle()
        val collapsedTop = sheet.fetchSemanticsNode().boundsInRoot.top
        // 松手展开阈值 20dp：上拖 16dp 未达阈值必须回弹到折叠位置。
        handle.performTouchInput { down(center); moveBy(Offset(0f, -16f * density)); advanceEventTime(200) }
        handle.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(collapsedTop, sheet.fetchSemanticsNode().boundsInRoot.top, 2f)
        // 上拖超过 20dp 松手后弹簧展开到顶。
        handle.performTouchInput { down(center); moveBy(Offset(0f, -48f * density)); advanceEventTime(200) }
        handle.performTouchInput { up() }
        compose.waitForIdle()
        assertTrue(sheet.fetchSemanticsNode().boundsInRoot.top < collapsedTop - 10f)
    }

    @Test fun expandableSheetExpandedDismissThresholdRemainsFortyDp() {
        val visibility = MutableTransitionState(true)
        var density = 1f
        compose.setContent { KudoTheme(DisplaySettings()) {
            density = LocalDensity.current.density
            CommunitySheet(visibility, "长回复", { visibility.targetState = false },
                expandable = true, expandedTopInset = 64.dp, animateContentHeight = true) {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
                    items(80) { Text("回复 $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        val handle = compose.onNodeWithTag("sheet-drag-handle")
        compose.waitForIdle()
        // 先把面板展开到顶。
        handle.performTouchInput {
            down(center)
            repeat(12) { moveBy(Offset(0f, -40f * density)); advanceEventTime(16) }
            up()
        }
        compose.waitForIdle()
        val expandedTop = sheet.fetchSemanticsNode().boundsInRoot.top
        // 到顶后下滑 24dp 未达 40dp 关闭阈值，松手回弹到顶，弹窗保留。
        handle.performTouchInput { down(center); moveBy(Offset(0f, 24f * density)); advanceEventTime(200) }
        handle.performTouchInput { up() }
        compose.waitForIdle()
        sheet.assertIsDisplayed()
        assertEquals(expandedTop, sheet.fetchSemanticsNode().boundsInRoot.top, 2f)
        // 下滑超过 40dp 松手直接关闭。
        handle.performTouchInput {
            down(center)
            repeat(2) { moveBy(Offset(0f, 32f * density)); advanceEventTime(100) }
        }
        handle.performTouchInput { up() }
        compose.waitForIdle()
        sheet.assertDoesNotExist()
    }

    @Test fun collapsedSheetDismissTravelStaysWithinPanelHeight() {
        val visibility = MutableTransitionState(true)
        compose.setContent { KudoTheme(DisplaySettings()) {
            CommunitySheet(visibility, "折叠关闭", { visibility.targetState = false },
                expandable = true, expandedTopInset = 64.dp) {
                Column(Modifier.fillMaxWidth()) {
                    repeat(2) { Text("回复 $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        compose.waitForIdle()
        val before = sheet.getUnclippedBoundsInRoot()
        val panelHeight = before.bottom - before.top
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { visibility.targetState = false }
        compose.mainClock.advanceTimeBy(120)
        compose.waitForIdle()
        val moved = sheet.getUnclippedBoundsInRoot().top - before.top
        // 退出位移走布局通道后，折叠态松手关闭的行程只能是面板自身高度；
        // 旧实现按 maxHeight（整屏高）取样，半程位移就已超过面板高度。
        assertTrue("dismiss slide must move downward: moved=$moved", moved > 4.dp)
        assertTrue("collapsed dismiss must stay within panel height: moved=$moved panel=$panelHeight", moved < panelHeight)
        // 零速临界阻尼弹簧收尾约 506ms，占位动画留余量到 580ms 才移除内容。
        compose.mainClock.advanceTimeBy(700)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        sheet.assertDoesNotExist()
    }

    @Test fun sheetStaysVisibleUntilExitSlideCompletes() {
        val visibility = MutableTransitionState(true)
        compose.setContent { KudoTheme(DisplaySettings()) {
            CommunitySheet(visibility, "退出时长", { visibility.targetState = false },
                expandable = true, expandedTopInset = 64.dp) {
                Column(Modifier.fillMaxWidth()) {
                    repeat(2) { Text("回复 $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { visibility.targetState = false }
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
        // 退出进度改由临界阻尼弹簧驱动（零速收尾约 506ms），占位弹簧同参数延后移除内容；
        // 不再是原来的 240ms tween，面板在 200ms 与 420ms 时都必须仍存在。
        sheet.assertExists()
        compose.mainClock.advanceTimeBy(220)
        compose.waitForIdle()
        sheet.assertExists()
        compose.mainClock.advanceTimeBy(220)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        sheet.assertDoesNotExist()
    }

    @Test fun enteringSheetSlidesUpInLayoutChannelWithFrozenTravel() {
        val visibility = MutableTransitionState(false)
        compose.setContent { KudoTheme(DisplaySettings()) {
            CommunitySheet(visibility, "进入动画", { visibility.targetState = false }) {
                Column(Modifier.fillMaxWidth()) {
                    repeat(3) { Text("行 $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { visibility.targetState = true }
        compose.mainClock.advanceTimeBy(48)
        compose.waitForIdle()
        compose.onNodeWithTag("modal-scrim").assertExists()
        val early = compose.onNodeWithTag("liquid-action-sheet").getUnclippedBoundsInRoot()
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        val mid = compose.onNodeWithTag("liquid-action-sheet").getUnclippedBoundsInRoot()
        compose.mainClock.advanceTimeBy(400)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val settled = compose.onNodeWithTag("liquid-action-sheet").getUnclippedBoundsInRoot()
        // 进入位移并入 .offset 布局通道后，面板从下方向上单调滑入，面板高度进入期间不变。
        assertTrue("entering sheet must slide upward: early=${early.top} mid=${mid.top} settled=${settled.top}",
            early.top > mid.top + 1.dp && mid.top > settled.top + 10.dp)
        assertEquals("enter slide must not resize panel",
            (settled.bottom - settled.top).value, (mid.bottom - mid.top).value, 1f)
    }

    @Test fun scrimTapDuringExitDoesNotDismissAgain() {
        val visibility = MutableTransitionState(true)
        var dismissed = 0
        compose.setContent { KudoTheme(DisplaySettings()) {
            CommunitySheet(visibility, "退出遮罩", { dismissed++; visibility.targetState = false },
                expandable = true, expandedTopInset = 64.dp) {
                Column(Modifier.fillMaxWidth()) {
                    repeat(2) { Text("回复 $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("modal-scrim").performTouchInput { click(Offset(2f, 2f)) }
        compose.mainClock.advanceTimeBy(32)
        compose.waitForIdle()
        assertEquals("first scrim tap dismisses once", 1, dismissed)
        // 退出期间遮罩不再可点，重复点击不会再次调用 dismiss。
        compose.onNodeWithTag("modal-scrim").performTouchInput { click(Offset(2f, 2f)) }
        compose.mainClock.advanceTimeBy(16)
        compose.waitForIdle()
        assertEquals("scrim tap during exit must not dismiss again", 1, dismissed)
        compose.mainClock.advanceTimeBy(700)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithTag("liquid-action-sheet").assertDoesNotExist()
    }

    @Test fun scrimPassesTouchThroughToUnderlyingContentDuringExit() {
        val visibility = MutableTransitionState(true)
        var underlayClicks = 0
        compose.setContent { KudoTheme(DisplaySettings()) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().testTag("underlay")
                    .clickable(interactionSource = null, indication = null) { underlayClicks++ })
                CommunitySheet(visibility, "退出穿透", { visibility.targetState = false },
                    expandable = true, expandedTopInset = 64.dp) {
                    Column(Modifier.fillMaxWidth()) {
                        repeat(2) { Text("回复 $it", Modifier.fillMaxWidth().height(48.dp)) }
                    }
                }
            }
        } }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        // 可见期遮罩消费点击：点上方空白区只触发 dismiss，不穿透下层。
        compose.onNodeWithTag("modal-scrim").performTouchInput { click(Offset(20f, 20f)) }
        compose.mainClock.advanceTimeBy(32)
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(0, underlayClicks) }
        // 退出期遮罩不挂点击节点，同一点击直接穿透到下层可点击内容（关闭动画期间底层即可响应）。
        compose.onNodeWithTag("modal-scrim").performTouchInput { click(Offset(20f, 20f)) }
        compose.mainClock.advanceTimeBy(32)
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, underlayClicks) }
        compose.mainClock.advanceTimeBy(700)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithTag("liquid-action-sheet").assertDoesNotExist()
    }

    @Test fun expandedSheetDismissKeepsPanelHeightAndMovesDownward() {
        val visibility = MutableTransitionState(true)
        var density = 1f
        compose.setContent { KudoTheme(DisplaySettings()) {
            density = LocalDensity.current.density
            CommunitySheet(visibility, "长回复", { visibility.targetState = false },
                expandable = true, expandedTopInset = 64.dp, animateContentHeight = true) {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
                    items(80) { Text("回复 $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        val handle = compose.onNodeWithTag("sheet-drag-handle")
        compose.waitForIdle()
        handle.performTouchInput {
            down(center)
            repeat(12) { moveBy(Offset(0f, -40f * density)); advanceEventTime(16) }
            up()
        }
        compose.waitForIdle()
        val expanded = sheet.getUnclippedBoundsInRoot()
        val expandedHeight = expanded.bottom - expanded.top
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { visibility.targetState = false }
        compose.mainClock.advanceTimeBy(48)
        compose.waitForIdle()
        val early = sheet.getUnclippedBoundsInRoot()
        compose.mainClock.advanceTimeBy(72)
        compose.waitForIdle()
        val mid = sheet.getUnclippedBoundsInRoot()
        // 退出位移并入 .offset 布局通道后，面板尺寸保持不变、位置逐帧单调下移，起点不向上回跳。
        assertEquals("panel height must stay fixed during dismiss", expandedHeight.value, (mid.bottom - mid.top).value, 1f)
        assertTrue("dismiss must move downward: early=${early.top} mid=${mid.top}", early.top > expanded.top + 0.5.dp && mid.top > early.top + 1.dp)
        compose.mainClock.advanceTimeBy(700)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        sheet.assertDoesNotExist()
    }

    @Test fun fastFlingDismissOutpacesSlowRelease() {
        val visibility = MutableTransitionState(true)
        var density = 1f
        compose.setContent { KudoTheme(DisplaySettings()) {
            density = LocalDensity.current.density
            CommunitySheet(visibility, "退出速度", { visibility.targetState = false }) {
                Column(Modifier.fillMaxWidth()) {
                    repeat(6) { Text("回复 $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        val handle = compose.onNodeWithTag("sheet-drag-handle")
        compose.waitForIdle()
        val settledTop = sheet.getUnclippedBoundsInRoot().top
        compose.mainClock.autoAdvance = false
        // 慢拖：同样的位移，但松手前停顿 400ms，松手速度接近 0，弹簧从静止开始收尾。
        handle.performTouchInput {
            down(center)
            repeat(4) { moveBy(Offset(0f, 36f * density)); advanceEventTime(24) }
            advanceEventTime(400)
        }
        handle.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(64)
        compose.waitForIdle()
        val slowMoved = (sheet.getUnclippedBoundsInRoot().top - settledTop).value
        compose.mainClock.advanceTimeBy(1200)
        compose.waitForIdle()
        sheet.assertDoesNotExist()
        // 重新打开后快甩：位移相同，松手速度很高（归一化后截断在 ω），64ms 时应明显走得更远。
        compose.runOnIdle { visibility.targetState = true }
        compose.mainClock.advanceTimeBy(800)
        compose.waitForIdle()
        sheet.assertExists()
        val settledTopAgain = sheet.getUnclippedBoundsInRoot().top
        handle.performTouchInput {
            down(center)
            repeat(4) { moveBy(Offset(0f, 36f * density)); advanceEventTime(16) }
            up()
        }
        compose.mainClock.advanceTimeBy(64)
        compose.waitForIdle()
        val fastMoved = (sheet.getUnclippedBoundsInRoot().top - settledTopAgain).value
        assertTrue("fast fling must outpace slow release: slow=$slowMoved fast=$fastMoved", fastMoved > slowMoved + 8f)
        compose.mainClock.advanceTimeBy(700)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        sheet.assertDoesNotExist()
    }

    @Test fun reopenDuringExitRestoresSheetWithoutReset() {
        val visibility = MutableTransitionState(true)
        var disposed = false
        compose.setContent { KudoTheme(DisplaySettings()) {
            CommunitySheet(visibility, "退出重开", { visibility.targetState = false }) {
                DisposableEffect(Unit) { onDispose { disposed = true } }
                Column(Modifier.fillMaxWidth()) {
                    repeat(2) { Text("回复 $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        compose.waitForIdle()
        val settledTop = sheet.getUnclippedBoundsInRoot().top
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("modal-scrim").performTouchInput { click(Offset(20f, 20f)) }
        compose.mainClock.advanceTimeBy(120)
        compose.waitForIdle()
        // 退出弹簧尚未收尾时重新打开：停回原位、内容不被销毁重建。
        compose.runOnIdle { visibility.targetState = true }
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        sheet.assertExists()
        assertTrue("sheet content must not be disposed on mid-exit reopen", !disposed)
        assertEquals(settledTop.value, sheet.getUnclippedBoundsInRoot().top.value, 2f)
        // 重开后再关闭仍能正常走完退出弹簧。
        compose.onNodeWithTag("modal-scrim").performTouchInput { click(Offset(20f, 20f)) }
        compose.mainClock.advanceTimeBy(800)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        sheet.assertDoesNotExist()
    }

    @Test fun shortWindowKeepsCancelReachableAndBusySheetCannotBeDismissed() {
        val visibility = MutableTransitionState(true)
        var busy by mutableStateOf(true)
        compose.setContent { KudoTheme(DisplaySettings(fontScale = 1.3f)) {
            Box(Modifier.fillMaxWidth().height(320.dp)) {
                CommunitySheet(visibility, "选择内容", { visibility.targetState = false }, dismissEnabled = !busy, showActions = true,
                    actions = { CommunityButton("取消", { visibility.targetState = false }, Modifier.fillMaxWidth(), enabled = !busy) }) {
                    repeat(30) { Text("选项 $it", Modifier.fillMaxWidth().heightIn(min = 48.dp)) }
                }
            }
        } }
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        val top = sheet.fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithText("取消").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithTag("sheet-drag-handle").performTouchInput { swipe(center, center + Offset(0f, 450f), 600) }
        compose.onNodeWithTag("modal-scrim").performTouchInput { click(Offset(2f, 2f)) }
        sheet.assertIsDisplayed()
        assertEquals(top, sheet.fetchSemanticsNode().boundsInRoot.top, 2f)
        compose.runOnIdle { busy = false }
        compose.onNodeWithText("取消").assertIsEnabled().performClick()
        sheet.assertDoesNotExist()
    }
}
