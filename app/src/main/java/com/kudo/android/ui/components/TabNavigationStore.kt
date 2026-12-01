package com.kudo.android.ui.components

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue

internal class TabNavigationStore {
    private val positions = mutableMapOf<String, Pair<Int, Int>>()
    private val pages = mutableMapOf<String, Int>()
    private val heights = mutableMapOf<String, Int>()
    private val offsets = mutableMapOf<String, Float>()
    private var reselectTab by mutableIntStateOf(-1)
    private var reselectRevision by mutableLongStateOf(0L)

    fun position(key: String): Pair<Int, Int> = positions[key] ?: (0 to 0)

    fun savePosition(key: String, index: Int, offset: Int) {
        positions[key] = index.coerceAtLeast(0) to offset.coerceAtLeast(0)
    }

    fun page(key: String): Int = pages[key] ?: 0

    fun savePage(key: String, page: Int) {
        pages[key] = page.coerceAtLeast(0)
    }

    fun height(key: String): Int = heights[key] ?: 0

    fun saveHeight(key: String, height: Int) {
        heights[key] = height.coerceAtLeast(0)
    }

    fun offset(key: String): Float = offsets[key] ?: 0f

    fun saveOffset(key: String, value: Float) {
        offsets[key] = value
    }

    fun reselect(tab: Int) {
        reselectTab = tab
        reselectRevision++
    }

    fun revision(tab: Int): Long = if (reselectTab == tab) reselectRevision else 0L
}

internal val LocalTabNavigationStore = compositionLocalOf<TabNavigationStore?> { null }
