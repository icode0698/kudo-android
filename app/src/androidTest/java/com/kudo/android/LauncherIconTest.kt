package com.kudo.android

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.TypedValue
import android.view.ContextThemeWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LauncherIconTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun launcherIconIsAdaptiveWithMonochromeLayer() {
        val icon = requireNotNull(context.getDrawable(R.mipmap.ic_launcher) as? AdaptiveIconDrawable)
        assertNotNull(icon.background)
        assertNotNull(icon.foreground)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            assertNotNull("API 33+ 应提供 monochrome 单色层", icon.monochrome)
        }
    }

    @Test fun lightIconKeepsOriginalBrandColors() {
        val background = render(requireNotNull(context.getDrawable(R.drawable.ic_launcher_background)))
        assertEquals(0xFFFFB003.toInt(), background.getPixel(54, 54))
        background.recycle()

        val foreground = render(requireNotNull(context.getDrawable(R.drawable.ic_launcher_foreground)))
        assertEquals(0xFF1C1C1E.toInt(), foreground.getPixel(35, 54))
        assertEquals(0xFFFFFFFF.toInt(), foreground.getPixel(69, 69))
        assertEquals(0, Color.alpha(foreground.getPixel(5, 5)))
        foreground.recycle()
    }

    @Test fun nightIconReversesBrandColorsOnDarkGradient() {
        val night = nightContext()
        val icon = requireNotNull(night.getDrawable(R.mipmap.ic_launcher) as? AdaptiveIconDrawable)
        val nightBackground = render(requireNotNull(icon.background))
        val center = nightBackground.getPixel(54, 54)
        assertTrue("夜间背景应为深色渐变，实际=${Integer.toHexString(center)}",
            Color.red(center) < 80 && Color.blue(center) < 90)
        nightBackground.recycle()

        val background = render(requireNotNull(night.getDrawable(R.drawable.ic_launcher_background_dark)))
        val topLeft = background.getPixel(6, 6)
        val bottomRight = background.getPixel(101, 101)
        assertTrue("夜间背景左上应比右下亮", Color.red(topLeft) > Color.red(bottomRight) + 15)
        background.recycle()

        val foreground = render(requireNotNull(night.getDrawable(R.drawable.ic_launcher_foreground_dark)))
        assertEquals(0xFFFFB003.toInt(), foreground.getPixel(35, 54))
        assertEquals(0xFFFFFFFF.toInt(), foreground.getPixel(69, 69))
        foreground.recycle()
    }

    @Test fun foregroundAndMonochromeStayInsideSafeZone() {
        val resources = listOf(
            R.drawable.ic_launcher_foreground,
            R.drawable.ic_launcher_foreground_dark,
            R.drawable.ic_launcher_monochrome,
        )
        for (res in resources) {
            val bitmap = render(requireNotNull(context.getDrawable(res)))
            val safeRadius = 33f * bitmap.width / 108f
            for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                if (Color.alpha(bitmap.getPixel(x, y)) <= 16) continue
                val dx = x + 0.5f - bitmap.width / 2f
                val dy = y + 0.5f - bitmap.height / 2f
                assertTrue("资源 $res 超出 66dp 安全区 ($x, $y)",
                    dx * dx + dy * dy <= safeRadius * safeRadius + 1f)
            }
            bitmap.recycle()
        }
    }

    @Test fun monochromeKeepsTwoToneDotOpacity() {
        val monochrome = render(requireNotNull(context.getDrawable(R.drawable.ic_launcher_monochrome)))
        assertEquals(0xFFFFFFFF.toInt(), monochrome.getPixel(35, 54))
        val dot = monochrome.getPixel(69, 69)
        assertEquals(0xFFFFFF, dot and 0xFFFFFF)
        assertTrue("圆点应低于 K 的不透明度，实际 alpha=${Color.alpha(dot)}",
            Color.alpha(dot) in 135..145)
        assertEquals(0, Color.alpha(monochrome.getPixel(5, 5)))
        monochrome.recycle()
    }

    @Test fun nightThemeUsesDarkWindowBackgroundAndBars() {
        val nightTheme = ContextThemeWrapper(nightContext(), R.style.Theme_Kudo).theme
        val background = TypedValue()
        assertTrue(nightTheme.resolveAttribute(android.R.attr.windowBackground, background, true))
        assertEquals(0xFF101113.toInt(), background.data)
        val lightBars = TypedValue()
        assertTrue(nightTheme.resolveAttribute(android.R.attr.windowLightStatusBar, lightBars, true))
        assertEquals(0, lightBars.data)

        val lightTheme = ContextThemeWrapper(context, R.style.Theme_Kudo).theme
        val lightBackground = TypedValue()
        assertTrue(lightTheme.resolveAttribute(android.R.attr.windowBackground, lightBackground, true))
        assertEquals(0xFFF5F5F7.toInt(), lightBackground.data)
        val lightBarsMode = TypedValue()
        assertTrue(lightTheme.resolveAttribute(android.R.attr.windowLightStatusBar, lightBarsMode, true))
        assertEquals(1, lightBarsMode.data)
    }

    private fun nightContext(): Context {
        val config = Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        }
        return context.createConfigurationContext(config)
    }

    private fun render(drawable: Drawable, size: Int = 108): Bitmap =
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
            drawable.setBounds(0, 0, size, size)
            drawable.draw(Canvas(it))
        }
}
