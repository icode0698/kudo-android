package com.kudo.android

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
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

    @Test fun expandableSheetPinsGeometryWhileIdleBeforeFirstGesture() {
        val visibility = MutableTransitionState(true)
        var growth = 0.dp
        var listTopPx = 0f
        compose.setContent { KudoTheme(DisplaySettings()) {
            CommunitySheet(visibility, "长回复", { visibility.targetState = false },
                expandable = true, expandedTopInset = 64.dp, animateContentHeight = true) {
                growth = LocalSheetExpandGrowth.current
                val state = rememberLazyListState()
                LazyColumn(state = state, modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp).testTag("expand-list")) {
                    items(80) { Text("回复 $it", Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        } }
        val sheet = compose.onNodeWithTag("liquid-action-sheet")
        // 关键回归点：首次手势之前、进入动画结束后，几何就必须已定型。
        // LocalSheetExpandGrowth 一次给到终值（>0），说明 pinned 在进入动画结束时
        // 已置位，而不是拖到首次上滑第一帧才触发 —— 后者正是首次到顶停顿的结构根因。
        compose.waitForIdle()
        compose.runOnIdle { assertTrue("geometry should pin while idle, growth=$growth", growth > 0.dp) }
        listTopPx = sheet.fetchSemanticsNode().boundsInRoot.top
        // 定型只改布局尺寸、不改变折叠视觉位置，面板仍停在原处。
        compose.waitForIdle()
        assertEquals(listTopPx, sheet.fetchSemanticsNode().boundsInRoot.top, 2f)
        // 定型后首次上滑：到顶当帧列表必须接续滚动，无停顿。
        compose.onNodeWithTag("expand-list").performTouchInput {
            down(center)
            repeat(20) { moveBy(Offset(0f, -80f)); advanceEventTime(16) }
            repeat(4) { moveBy(Offset(0f, -80f)); advanceEventTime(16) }
            up()
        }
        compose.waitForIdle()
        assertTrue(sheet.fetchSemanticsNode().boundsInRoot.top < listTopPx - 10f)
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
