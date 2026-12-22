package dev.filemanager.downloadprobe.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/** Figma 37:16199. Compose applies the OS duration scale, including zero. */
internal object Motion {
    const val Instant = 0
    const val Press = 80
    const val Fast = 120
    const val Normal = 180
    const val Medium = 220
    const val Standard = 250
    const val Slow = 300
    const val Complex = 350
    val standard = CubicBezierEasing(.2f, 0f, 0f, 1f)
    val enter = CubicBezierEasing(0f, 0f, 0f, 1f)
    val exit = CubicBezierEasing(.3f, 0f, 1f, 1f)
    val emphasized = CubicBezierEasing(.16f, 0f, .05f, 1f)
    // A custom frame clock (including instrumentation) can replace Compose's scale.
    // Preserve Android's explicit "off" even when a replacement clock advances.
    fun <T> time(ms: Int = Normal, easing: Easing = standard) =
        tween<T>(if(android.animation.ValueAnimator.areAnimatorsEnabled())ms else Instant, easing = easing)
    val rise get() = slideInVertically(time(Medium, enter)) { it } + fadeIn(time(Fast))
    val fall get() = slideOutVertically(time(Normal, exit)) { it } + fadeOut(time(Fast))
}

@Composable internal fun Modifier.pressScale(source: MutableInteractionSource): Modifier {
    val down by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (down) .95f else 1f,
        Motion.time(if (down) Motion.Press else Motion.Fast), label = "按压反馈")
    return graphicsLayer { scaleX = scale; scaleY = scale }
}

// The platform also sends an empty flow for the back key. Commit only on
// completion. Cancellation must leave the active route and its selection intact.
@Composable internal fun backGesture(enabled: Boolean, animate: Boolean, back: () -> Unit): Modifier {
    var progress by remember { mutableFloatStateOf(0f) }
    var tracking by remember { mutableStateOf(false) }
    PredictiveBackHandler(enabled) { events ->
        try {
            events.collect { event ->
                if (animate && android.animation.ValueAnimator.areAnimatorsEnabled()) {
                    tracking = true
                    progress = event.progress.coerceIn(0f, 1f)
                }
            }
            back()
        } finally {
            tracking = false
            progress = 0f
        }
    }
    val fraction by animateFloatAsState(progress, if (tracking) snap() else Motion.time(Motion.Fast), label="返回手势")
    return Modifier.graphicsLayer {
        translationX = 40.dp.toPx() * fraction
        scaleX = 1f - .05f * fraction
        scaleY = scaleX
        alpha = 1f - .22f * fraction
    }
}

// Keep exactly one live destination. A second composition would attach the same
// list state twice and duplicate preview decoding and request effects.
@Composable internal fun Modifier.travel(route: String, back: Boolean, zoom: Boolean = false): Modifier {
    val initial = remember { route }
    var last by remember { mutableStateOf(initial) }
    val progress = remember(route) { Animatable(if (route == last) 1f else 0f) }
    LaunchedEffect(route) {
        last = route
        progress.animateTo(1f, Motion.time(when { zoom -> Motion.Slow; back -> Motion.Medium; else -> Motion.Standard },
            if (zoom) Motion.emphasized else Motion.enter))
    }
    return graphicsLayer {
        val amount = 1f - progress.value
        alpha = 1f - .55f * amount
        if (zoom) {
            scaleX = 1f - .12f * amount
            scaleY = scaleX
        } else translationX = (if (back) -48.dp else 48.dp).toPx() * amount
    }
}

@Composable internal fun MovingLabel(value: String, content: @Composable (String) -> Unit) {
    AnimatedContent(value, transitionSpec = {
        (fadeIn(Motion.time(Motion.Fast)) + slideInVertically(Motion.time()) { it / 3 })
            .togetherWith(fadeOut(Motion.time(Motion.Press)) + slideOutVertically(Motion.time()) { -it / 3 })
    }, label = "状态文字") { text -> content(text) }
}
