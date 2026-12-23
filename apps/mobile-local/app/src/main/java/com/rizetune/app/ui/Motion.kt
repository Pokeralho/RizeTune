package com.rizetune.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.rizetune.app.tr
import com.rizetune.app.ui.theme.*

// Motion shared by the screens (docs/DESIGN.md §5): short, ease-out, never in the way, and gone with "Reduzir animações".

/** A card that answers the finger: 3 % smaller while pressed. Reachable by TalkBack, unlike a bare gesture detector. */
@Composable
fun Modifier.tapCard(enabled: Boolean = true, onLong: (() -> Unit)? = null, onTap: () -> Unit): Modifier {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val k by animateFloatAsState(if (pressed) 0.97f else 1f, RizeMotion.tween(120), label = "card")
    return graphicsLayer { scaleX = k; scaleY = k }.combinedClickable(src, null, enabled = enabled, onLongClick = onLong, onClick = onTap)
}

/** A shelf or row that appears: fades in, and slides to its place when the ones around it change. */
@Composable
fun LazyItemScope.settle(): Modifier = Modifier.animateItem(RizeMotion.tween(200), RizeMotion.sheet(), RizeMotion.tween(110))

/** How the screens change: a tab slides a little towards its side, a page opened comes from the right, going back undoes it. */
enum class Move { TAB, OPEN, BACK }
fun screenChange(move: Move, side: Int): ContentTransform = when (move) {
    Move.TAB -> (fadeIn(RizeMotion.tween(180, 30)) + slideInHorizontally(RizeMotion.sheet()) { side * it / 24 }) togetherWith fadeOut(RizeMotion.tween(90))
    Move.OPEN -> (fadeIn(RizeMotion.tween(160)) + slideInHorizontally(RizeMotion.sheet()) { it / 7 }) togetherWith (fadeOut(RizeMotion.tween(120)) + slideOutHorizontally(RizeMotion.sheet()) { -it / 16 })
    Move.BACK -> (fadeIn(RizeMotion.tween(160)) + slideInHorizontally(RizeMotion.sheet()) { -it / 16 }) togetherWith (fadeOut(RizeMotion.tween(120)) + slideOutHorizontally(RizeMotion.sheet()) { it / 7 })
}

/** ▶ and ❚❚ change into each other. */
@Composable
fun PlayPauseIcon(playing: Boolean, tint: Color, size: Dp) =
    AnimatedContent(playing, transitionSpec = {
        (fadeIn(RizeMotion.tween(130)) + scaleIn(RizeMotion.snappy(), 0.7f)) togetherWith (fadeOut(RizeMotion.tween(80)) + scaleOut(RizeMotion.tween(100), 0.7f))
    }, contentAlignment = Alignment.Center, label = "play") { on ->
        Icon(if (on) Ico.Pause else Ico.Play, if (on) tr("Pausar", "Pause") else tr("Tocar", "Play"), tint = tint, modifier = Modifier.size(size))
    }

/** 1, with a small beat every time [key] changes (a heart that fills up). */
@Composable
fun beat(key: Any?): Float {
    val k = remember { Animatable(1f) }
    val first = remember { booleanArrayOf(true) }
    LaunchedEffect(key) {
        if (first[0]) first[0] = false
        else if (!Look.reduceMotion) { k.snapTo(0.74f); k.animateTo(1f, spring(0.5f, 700f)) }
    }
    return k.value
}

/** Shelves on their way: the shape of what is coming, instead of an empty page. */
@Composable
fun ShelfGhost(modifier: Modifier = Modifier) {
    val a = if (Look.reduceMotion) 0.7f else rememberInfiniteTransition(label = "ghost").animateFloat(0.45f, 0.9f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "ghost").value
    Column(modifier.fillMaxWidth().padding(top = 28.dp).graphicsLayer { alpha = a }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(150.dp).height(18.dp).clip(Corner).background(Rize.Elevated))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            repeat(3) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(CornerLg).background(Rize.Elevated))
                    Box(Modifier.fillMaxWidth(0.8f).height(11.dp).clip(Corner).background(Rize.Elevated))
                }
            }
        }
    }
}
