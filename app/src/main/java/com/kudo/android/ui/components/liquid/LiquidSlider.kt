/*
 * Adapted from Kyant0/AndroidLiquidGlass catalog (Apache License 2.0).
 * Source revision: 896a94a3ade1cc1a940b92365f942a34971fecda (Android 1.0.6).
 * https://github.com/Kyant0/AndroidLiquidGlass
 * Changes: package/internal visibility, theme accent, enabled state,
 * full-height tap target, current callbacks and single-value range handling,
 * endpoint thumb centred on the track ends with rail and fill on one span,
 * optional pressed track reveal beyond the thumb edges.
 * Full license: app/src/main/assets/licenses/backdrop-demo-LICENSE.txt
 */
package com.kudo.android.ui.components.liquid

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kudo.android.ui.theme.LogoYellow
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
import kotlinx.coroutines.flow.collectLatest

@Composable
internal fun LiquidSlider(
    value: () -> Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    backdrop: Backdrop,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    pressRevealFraction: Float = 0f,
) {
    val isLightTheme = !isSystemInDarkTheme()
    val accentColor = LogoYellow
    val trackColor =
        if (isLightTheme) Color(0xFF787878).copy(0.2f)
        else Color(0xFF787880).copy(0.36f)

    val trackBackdrop = rememberLayerBackdrop()
    val latestValue by rememberUpdatedState(value)
    val latestChange by rememberUpdatedState(onValueChange)
    val canInteract by rememberUpdatedState(enabled && valueRange.endInclusive > valueRange.start)
    val span = valueRange.endInclusive - valueRange.start
    fun normalize(value: Float) = if (span > 0f) ((value - valueRange.start) / span).coerceIn(0f, 1f) else 0f

    BoxWithConstraints(
        modifier.fillMaxWidth(),
        contentAlignment = Alignment.CenterStart
    ) {
        val trackWidth = constraints.maxWidth
        val pressedScale = 1.5f
        val density = LocalDensity.current
        // Keep about half of a narrow track available for travel, even while pressed.
        val thumbWidth = minOf(40.dp, maxWidth / (2f * pressedScale))
        val thumbWidthPx = with(density) { thumbWidth.roundToPx() }
        val pressedHalf = thumbWidthPx * pressedScale / 2f
        val effectiveTrack = (trackWidth - 2f * pressedHalf).coerceAtLeast(1f)
        // Rail and fill share one span: at rest [pressedHalf, trackWidth - pressedHalf]
        // ends under the thumb centre; while pressed it expands symmetrically to
        // [-revealPx, trackWidth + revealPx] and fill stays span * progress.
        val revealPx = 2f * pressedHalf * pressRevealFraction

        val latestEffectiveTrack by rememberUpdatedState(effectiveTrack)
        val latestPressedHalf by rememberUpdatedState(pressedHalf)
        val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
        val animationScope = rememberCoroutineScope()
        var didDrag by remember { mutableStateOf(false) }
        var dragging by remember { mutableStateOf(false) }
        var settleRevision by remember { mutableIntStateOf(0) }
        // Position is a continuous fraction, independent of the number of floors or layout width.
        val dampedDragAnimation = remember(animationScope, valueRange, isLtr) {
            var dragValue = normalize(value())
            DampedDragAnimation(
                animationScope = animationScope,
                initialValue = normalize(value()),
                valueRange = 0f..1f,
                visibilityThreshold = .0001f,
                initialScale = 1f,
                pressedScale = pressedScale,
                onDragStarted = { didDrag = false; dragging = true; dragValue = this.value },
                onDragStopped = {
                    if (didDrag) settleRevision++
                    dragging = false
                },
                onDrag = { _, dragAmount ->
                    if (!canInteract || dragAmount.x == 0f) return@DampedDragAnimation
                    didDrag = true
                    val delta = dragAmount.x / latestEffectiveTrack
                    dragValue = (dragValue + if (isLtr) delta else -delta).coerceIn(0f, 1f)
                    updateValue(dragValue)
                    latestChange(valueRange.start + dragValue * span)
                }
            )
        }
        LaunchedEffect(dampedDragAnimation) {
            var handledRevision = settleRevision
            snapshotFlow { if (dragging) null else latestValue() to settleRevision }
                .collectLatest { update ->
                    val (value, revision) = update ?: return@collectLatest
                    val target = normalize(value)
                    if (revision != handledRevision) {
                        handledRevision = revision
                        dampedDragAnimation.animatePressedValue(target)
                    } else if (dampedDragAnimation.targetValue != target) {
                        // External selection (track click, text input, accessibility action)
                        // settles with the same spring instead of snapping across the track.
                        dampedDragAnimation.animatePressedValue(target)
                    }
                }
        }

        val trackSpan = Modifier.fillMaxWidth().height(6f.dp).layout { measurable, constraints ->
            val extra = if (revealPx > 0f) (pressedHalf + revealPx) * dampedDragAnimation.pressProgress else 0f
            val start = (pressedHalf - extra).fastRoundToInt()
            val span = (constraints.maxWidth - 2f * pressedHalf + 2f * extra).fastRoundToInt()
            val placeable = measurable.measure(Constraints.fixed(span.coerceAtLeast(0), constraints.maxHeight))
            layout(constraints.maxWidth, placeable.height) {
                placeable.place(start, 0)
            }
        }
        Box(Modifier.fillMaxWidth().height(48.dp)
            .pointerInput(dampedDragAnimation, enabled) {
                if (canInteract) detectTapGestures { position ->
                    val fraction = ((position.x - latestPressedHalf) / latestEffectiveTrack).coerceIn(0f, 1f)
                    val delta = span * fraction
                    val targetValue = (if (isLtr) valueRange.start + delta
                        else valueRange.endInclusive - delta).coerceIn(valueRange)
                    latestChange(targetValue)
                }
            }
            .layerBackdrop(trackBackdrop), contentAlignment = Alignment.CenterStart) {
            Box(trackSpan, contentAlignment = Alignment.CenterStart) {
                Box(
                    Modifier
                        .testTag("liquid-slider-rail")
                        .clip(Capsule())
                        .background(trackColor)
                        .fillMaxSize()
                )
            }

            Box(trackSpan, contentAlignment = Alignment.CenterStart) {
                Box(
                    Modifier
                        .testTag("liquid-slider-fill")
                        .clip(Capsule())
                        .background(accentColor)
                        .height(6f.dp)
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            val width = (constraints.maxWidth * dampedDragAnimation.progress).fastRoundToInt()
                            layout(width, placeable.height) {
                                placeable.place(0, 0)
                            }
                        }
                )
            }
        }

        Box(
            Modifier
                .graphicsLayer {
                    translationX =
                        (pressedHalf - size.width / 2f + effectiveTrack * dampedDragAnimation.progress) *
                            (if (isLtr) 1f else -1f)
                }
                .then(if (enabled) dampedDragAnimation.modifier else Modifier)
                .drawBackdrop(
                    backdrop = rememberCombinedBackdrop(
                        backdrop,
                        rememberBackdrop(trackBackdrop) { drawBackdrop ->
                            val progress = dampedDragAnimation.pressProgress
                            val scaleX = lerp(2f / 3f, 1f, progress)
                            val scaleY = lerp(0f, 1f, progress)
                            scale(scaleX, scaleY) {
                                drawBackdrop()
                            }
                        }
                    ),
                    shape = { Capsule() },
                    effects = {
                        val progress = dampedDragAnimation.pressProgress
                        blur(8f.dp.toPx() * (1f - progress))
                        lens(
                            10f.dp.toPx() * progress,
                            14f.dp.toPx() * progress,
                            chromaticAberration = true
                        )
                    },
                    highlight = {
                        val progress = dampedDragAnimation.pressProgress
                        Highlight.Ambient.copy(
                            width = Highlight.Ambient.width / 1.5f,
                            blurRadius = Highlight.Ambient.blurRadius / 1.5f,
                            alpha = progress
                        )
                    },
                    shadow = {
                        Shadow(
                            radius = 4f.dp,
                            color = Color.Black.copy(alpha = 0.05f)
                        )
                    },
                    innerShadow = {
                        val progress = dampedDragAnimation.pressProgress
                        InnerShadow(
                            radius = 4f.dp * progress,
                            alpha = progress
                        )
                    },
                    layerBlock = {
                        val velocity = dampedDragAnimation.velocity / 10f
                        val stretch = 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                        val progress = dampedDragAnimation.progress
                        val edgeDistance = pressedHalf + effectiveTrack * minOf(progress, 1f - progress)
                        scaleX = dampedDragAnimation.scaleX / stretch
                        if (size.width > 0f) scaleX = minOf(scaleX, edgeDistance * 2f / size.width)
                        scaleY = dampedDragAnimation.scaleY * (1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f))
                    },
                    onDrawSurface = {
                        val progress = dampedDragAnimation.pressProgress
                        drawRect(Color.White.copy(alpha = 1f - progress))
                    }
                )
                .size(thumbWidth, 24.dp)
                .testTag("liquid-slider-thumb")
        )
    }
}
