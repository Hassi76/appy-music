/*
 * From Kyant0/AndroidLiquidGlass's catalog (Apache-2.0, see LICENSE-AndroidLiquidGlass.txt),
 * by way of dmitthedazed/am-glass. Sizes and springs retuned to the iOS 26 tab bar as
 * measured by Dm-code-prog/liquid-glass (MIT).
 */
package com.halo.music.glass

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

@Composable
fun LiquidBottomTabs(
    selectedTabIndex: () -> Int,
    onTabSelected: (index: Int) -> Unit,
    onTabReselected: (index: Int) -> Unit,
    backdrop: Backdrop,
    tabsCount: Int,
    glass: AdaptiveGlass,
    modifier: Modifier = Modifier,
    /** Whether one of these tabs is the open one. */
    chosen: Boolean = true,
    /** Whether the bubble becomes a lens while it moves. */
    lensed: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    // Follows the glass, not the system theme: the bar may be inverted.
    val isLightTheme = glass.isLight
    val accentColor = glass.accent

    val tabsBackdrop = rememberLayerBackdrop()

    BoxWithConstraints(
        modifier,
        contentAlignment = Alignment.CenterStart
    ) {
        val density = LocalDensity.current
        val tabWidth = with(density) {
            (constraints.maxWidth.toFloat() - 8f.dp.toPx()) / tabsCount
        }

        val offsetAnimation = remember { Animatable(0f) }
        val panelOffset by remember(density) {
            derivedStateOf {
                val fraction = (offsetAnimation.value / constraints.maxWidth).fastCoerceIn(-1f, 1f)
                with(density) {
                    4f.dp.toPx() * fraction.sign * EaseOut.transform(abs(fraction))
                }
            }
        }

        val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
        val animationScope = rememberCoroutineScope()
        var currentIndex by remember(selectedTabIndex) {
            mutableIntStateOf(selectedTabIndex())
        }
        // A tap on the selected tab lands on the drag indicator, not the tab: treat a release
        // without real movement on the same index as a reselect (native "back to root").
        var dragDistance by remember { mutableFloatStateOf(0f) }
        // Read live: a rebuilt animation would leave the finger holding the old one.
        val jelly by androidx.compose.runtime.rememberUpdatedState(glass.look.jelly)
        val open by androidx.compose.runtime.rememberUpdatedState(chosen)
        val reselect by androidx.compose.runtime.rememberUpdatedState(onTabReselected)
        val dampedDragAnimation = remember(animationScope) {
            DampedDragAnimation(
                animationScope = animationScope,
                initialValue = selectedTabIndex().toFloat(),
                valueRange = 0f..(tabsCount - 1).toFloat(),
                visibilityThreshold = 0.001f,
                initialScale = 1f,
                pressedScale = { (54f + 2 * 8.2f * jelly) / 54f },
                onDragStarted = { dragDistance = 0f },
                onDragStopped = {
                    val targetIndex = targetValue.fastRoundToInt().fastCoerceIn(0, tabsCount - 1)
                    if (targetIndex == currentIndex && dragDistance < tabWidth / 4f) onTabReselected(targetIndex)
                    currentIndex = targetIndex
                    animateToValue(targetIndex.toFloat())
                    animationScope.launch {
                        offsetAnimation.animateTo(
                            0f,
                            spring(1f, 300f, 0.5f)
                        )
                    }
                },
                onDrag = { _, dragAmount ->
                    dragDistance += abs(dragAmount.x)
                    updateValue(
                        (targetValue + dragAmount.x / tabWidth * if (isLtr) 1f else -1f)
                            .fastCoerceIn(0f, (tabsCount - 1).toFloat())
                    )
                    animationScope.launch {
                        offsetAnimation.snapTo(offsetAnimation.value + dragAmount.x)
                    }
                }
            )
        }
        LaunchedEffect(selectedTabIndex) {
            snapshotFlow { selectedTabIndex() }
                .collectLatest { index ->
                    currentIndex = index
                }
        }
        LaunchedEffect(dampedDragAnimation) {
            snapshotFlow { currentIndex }
                .drop(1)
                .collectLatest { index ->
                    dampedDragAnimation.animateToValue(index.toFloat())
                    onTabSelected(index)
                }
        }

        val interactiveHighlight = remember(animationScope) {
            InteractiveHighlight(
                animationScope = animationScope,
                position = { size, offset ->
                    Offset(
                        if (isLtr) (dampedDragAnimation.value + 0.5f) * tabWidth + panelOffset
                        else size.width - (dampedDragAnimation.value + 0.5f) * tabWidth + panelOffset,
                        size.height / 2f
                    )
                }
            )
        }

        Row(
            Modifier
                .graphicsLayer {
                    translationX = panelOffset
                }
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { Capsule() },
                    effects = { with(glass) { effects() } },
                    highlight = { glass.highlight() },
                    shadow = { glass.shadow() },
                    onDrawSurface = glass.drawSurface,
                    layerBlock = {
                        val progress = dampedDragAnimation.pressProgress
                        val scale = lerp(1f, 1f + 14f.dp.toPx() / size.width, progress)
                        scaleX = scale
                        scaleY = scale
                    }
                )
                .then(interactiveHighlight.modifier)
                .height(62f.dp)
                // A slide may start on any tab, not only the chosen one: the lens comes to the finger.
                .pointerInput(dampedDragAnimation, tabWidth, isLtr) {
                    fun under(x: Float) = ((if (isLtr) x else size.width - x) / tabWidth - 0.5f).fastCoerceIn(0f, (tabsCount - 1).toFloat())
                    fun settle() {
                        val to = dampedDragAnimation.targetValue.fastRoundToInt().fastCoerceIn(0, tabsCount - 1)
                        if (to == currentIndex) { dampedDragAnimation.animateToValue(to.toFloat()); if (!open) reselect(to) } else currentIndex = to
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { dampedDragAnimation.press(); dampedDragAnimation.updateValue(under(it.x)) },
                        onDragEnd = { settle() }, onDragCancel = { settle() },
                    ) { change, _ -> change.consume(); dampedDragAnimation.updateValue(under(change.position.x)) }
                }
                .fillMaxWidth()
                .padding(4f.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content
        )

        // The bar again in the accent colour, for the lens to look at. Both are drawn only while the lens is
        // touched or travelling: at rest it lies flat and bends nothing, so the bar looks the same without them.
        val moving by remember(dampedDragAnimation) {
            derivedStateOf { dampedDragAnimation.pressProgress > 0.004f || abs(dampedDragAnimation.value - dampedDragAnimation.targetValue) > 0.004f }
        }
        val lens = lensed && glass.mode != GlassMode.OFF && moving
        if (lens) CompositionLocalProvider(
            LocalLiquidBottomTabScale provides {
                lerp(1f, 1.16f, dampedDragAnimation.pressProgress)
            }
        ) {
            Row(
                Modifier
                    .clearAndSetSemantics {}
                    .alpha(0f)
                    .layerBackdrop(tabsBackdrop)
                    .graphicsLayer {
                        translationX = panelOffset
                    }
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { Capsule() },
                        effects = { with(glass) { effects(dampedDragAnimation.pressProgress) } },
                        onDrawSurface = glass.drawSurface,
                        highlight = {
                            val progress = dampedDragAnimation.pressProgress
                            glass.highlight(progress)
                        },
                    )
                    .then(interactiveHighlight.modifier)
                    .height(54f.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 4f.dp)
                    .graphicsLayer(colorFilter = ColorFilter.tint(accentColor)),
                verticalAlignment = Alignment.CenterVertically,
                content = content
            )
        }

        Box(
            Modifier
                .padding(horizontal = 4f.dp)
                .graphicsLayer {
                    translationX =
                        if (isLtr) dampedDragAnimation.value * tabWidth + panelOffset
                        else size.width - (dampedDragAnimation.value + 1f) * tabWidth + panelOffset
                }
                .then(interactiveHighlight.gestureModifier)
                .then(dampedDragAnimation.modifier)
                .graphicsLayer { alpha = if (chosen || moving) 1f else 0f }
                .then(if (!lens) Modifier.graphicsLayer {
                    scaleX = dampedDragAnimation.scaleX; scaleY = dampedDragAnimation.scaleY
                }.clip(Capsule()).background(if (isLightTheme) Color.Black.copy(0.1f) else Color.White.copy(0.1f)) else Modifier.drawBackdrop(
                    backdrop = rememberCombinedBackdrop(backdrop, tabsBackdrop),
                    shape = { Capsule() },
                    effects = {
                        val progress = dampedDragAnimation.pressProgress
                        with(glass) { selection(progress) }
                    },
                    highlight = {
                        val progress = dampedDragAnimation.pressProgress
                        glass.highlight(progress)
                    },
                    shadow = {
                        val progress = dampedDragAnimation.pressProgress
                        Shadow(alpha = progress)
                    },
                    innerShadow = {
                        val progress = dampedDragAnimation.pressProgress
                        InnerShadow(
                            radius = 8f.dp * progress,
                            alpha = progress
                        )
                    },
                    layerBlock = {
                        scaleX = dampedDragAnimation.scaleX
                        scaleY = dampedDragAnimation.scaleY
                        val velocity = dampedDragAnimation.velocity / 10f
                        scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                        scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                    },
                    onDrawSurface = {
                        val progress = dampedDragAnimation.pressProgress
                        drawRect(
                            if (isLightTheme) Color.Black.copy(0.1f)
                            else Color.White.copy(0.1f),
                            alpha = 1f - progress
                        )
                        drawRect(Color.Black.copy(alpha = 0.03f * progress))
                    }
                ))
                .height(54f.dp)
                .fillMaxWidth(1f / tabsCount)
        )
    }
}
