package dev.filemanager.downloadprobe.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collectLatest

/** One gesture uses content coordinates. The finger and scroll deltas are both
 * live inputs, never animation targets. Only the gap and the release animate. */
private class TabDrag(
    val key: String,
    val from: Int,
    val width: Int,
    val lastIndex: Int,
    val scroll: ScrollState,
    val grabX: Float
) {
    private val initialScroll = scroll.value
    var delta by mutableFloatStateOf(0f)
    private val fingerX get() = from * width + grabX + delta - initialScroll
    private val liveX get() = (from * width + delta + scroll.value - initialScroll)
        .coerceIn(0f, (lastIndex * width).toFloat())
    val gap by derivedStateOf { (liveX / width).roundToInt() }
    private var releasedX by mutableStateOf<Float?>(null)
    val released get() = releasedX != null
    val lift = Animatable(1f)
    fun x(slot: Int): Float {
        val start = releasedX ?: return liveX
        val end = (slot * width).toFloat()
        return end + (start - end) * lift.value
    }

    fun finish(cancel: Boolean, ui: UiController) {
        if (released) return
        val to = if (cancel) from else gap
        releasedX = liveX
        ui.reorderTab(key, to - from)
    }

    // Compensating for consumed scroll keeps the grabbed point under the
    // finger, including while the finger is held still at a clipped edge.
    suspend fun scrollAtEdge() {
        val edge = width * .24f
        snapshotFlow {
            when {
                delta < 0 && fingerX < edge -> (fingerX - edge) / edge
                delta > 0 && fingerX > scroll.viewportSize - edge ->
                    (fingerX - scroll.viewportSize + edge) / edge
                else -> 0f
            }.coerceIn(-1f, 1f)
        }.collectLatest { speed ->
            if (speed == 0f) return@collectLatest
            var lastFrame = withFrameNanos { it }
            while (!released) {
                val now = withFrameNanos { it }
                if (released) break
                val elapsed = (now - lastFrame).coerceAtMost(40_000_000L) / 1e9f
                lastFrame = now
                if (scroll.scrollBy(speed * width * 4 * elapsed) == 0f) break
            }
        }
    }
}

@Composable internal fun Tabs(ui: UiController) {
    val scroll = rememberScrollState()
    val open = ui.tabs
    val indexes = remember(open) { open.mapIndexed { index, tab -> tab.key to index }.toMap() }
    // Retain a closing tab only while its width collapses. Resolve every
    // action by the current key, never by the index of a retiring element.
    val initial = remember { indexes.keys }
    var displayed by remember { mutableStateOf(open) }
    LaunchedEffect(open) {
        val next = open.toMutableList()
        displayed.forEachIndexed { i,old ->
            if (old.key !in indexes) next.add(i.coerceAtMost(next.size),old)
        }
        displayed = next
    }
    val active = ui.active?.let(indexes::get) ?: -1
    // The two edge controls never participate in horizontal scrolling. Reserve
    // enough room for four characters even at larger system font scales.
    val compact = open.size >= 3
    val labelSize = if (compact) 13.sp else 14.sp
    val closeWidth = when (open.size) {
        0, 1 -> 48.dp
        2 -> 36.dp
        else -> 28.dp
    }
    val homeWidth = when (open.size) {
        0 -> 86.dp
        1 -> 102.dp
        2 -> 94.dp
        else -> 64.dp
    }
    val textInset = if (compact) 2.dp else 6.dp
    val tabWidth = with(LocalDensity.current) {
        val preferred = when (open.size) {
            0, 1 -> 126.dp
            2 -> 108.dp
            // Fit three tabs between the two fixed controls as in 26.16
            // on a 360 dp screen. At larger font scales let the strip scroll.
            else -> 82.5.dp
        }
        // Round the parts individually as Row does to avoid clipping the last glyph.
        val required = kotlin.math.ceil(4 * labelSize.toPx()).toInt() +
            textInset.roundToPx() + closeWidth.roundToPx()
        maxOf(preferred, required.toDp())
    }
    val width = with(LocalDensity.current) { tabWidth.roundToPx() }
    var drag by remember(width, open.size, ui.target) { mutableStateOf<TabDrag?>(null) }
    val gesture = drag
    LaunchedEffect(gesture, gesture?.released) {
        if (gesture == null) return@LaunchedEffect
        if (!gesture.released) gesture.scrollAtEdge()
        else {
            // The prototype's timed handoff is the actual pointer-up on Android.
            gesture.lift.animateTo(0f, Motion.time(140, EaseOut))
            drag = null
        }
    }
    val offset by animateDpAsState(tabWidth * active.coerceAtLeast(0), Motion.time(), label = "标签指示器")
    // Reveal once layout has made the new slot available, including during expansion.
    LaunchedEffect(ui.active, active, width, scroll.maxValue, scroll.viewportSize) {
        if (gesture != null) return@LaunchedEffect
        val left = active * width
        val right = left + width
        val destination = when {
            active < 0 -> return@LaunchedEffect
            left < scroll.value -> left
            right > scroll.value + scroll.viewportSize -> right - scroll.viewportSize
            else -> return@LaunchedEffect
        }
        scroll.animateScrollTo(destination.coerceIn(0, scroll.maxValue), Motion.time(Motion.Medium))
    }
    val cards = gesture != null || (open.size == 2 && active >= 0 && ui.parent != null)
    Row(Modifier.fillMaxWidth().background(if (cards) Palette.Soft else Palette.Canvas)
        .height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(homeWidth)) {
            TextButton(
                enabled = ui.target == null || ui.canUseWorkspaceTarget(),
                onClick = { ui.workspace(root = ui.inWorkspace) },
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.testTag("workspace-tab").fillMaxWidth().height(48.dp)
            ) {
                Text("工作区", maxLines = 1, fontSize = labelSize, fontWeight = FontWeight.Medium,
                    color = if (ui.inWorkspace && active < 0) Palette.Blue else Palette.Muted)
            }
            if (active < 0) Spacer(Modifier.align(Alignment.BottomCenter).width(64.dp)
                .height(3.dp).background(Palette.Blue, RoundedCornerShape(2.dp)))
        }
        Box(Modifier.weight(1f).horizontalScroll(scroll)) {
            Row {
                displayed.forEachIndexed { position, tab -> key(tab.key) {
                    val index = indexes[tab.key] ?: -1
                    val visible = remember { MutableTransitionState(tab.key in initial) }
                    visible.targetState = index >= 0
                    if (index < 0 && !visible.currentState && visible.isIdle) LaunchedEffect(tab.key) {
                        displayed = displayed.filterNot { it.key == tab.key }
                    }

                    // Key by identity and animate absolute slots. When the order is
                    // committed, the layout origin changes but the on-screen X does not.
                    val moving = gesture?.takeIf { it.key == tab.key }
                    val preview = if (gesture != null && !gesture.released && index >= 0)
                        previewTabSlot(index, gesture.from, gesture.gap) else index
                    val slot by key(open.size) {
                        animateFloatAsState(
                            preview.toFloat(), if (moving != null) snap() else Motion.time(240, EaseOut),
                            label = "相邻标签让位"
                        )
                    }
                    val shape = RoundedCornerShape(8.dp)
                    AnimatedVisibility(
                        visible, Modifier.zIndex(if (moving != null) 1f else 0f)
                            .graphicsLayer {
                                translationX = when {
                                    moving != null -> moving.x(index) - position * width
                                    displayed.size == open.size -> (slot - position) * width
                                    else -> 0f
                                }
                                if (moving != null) {
                                    translationY = -2.dp.toPx() * moving.lift.value
                                    shadowElevation = 4.dp.toPx() * moving.lift.value
                                    this.shape = shape
                                }
                            },
                        enter = expandHorizontally(Motion.time(Motion.Medium), Alignment.Start) + fadeIn(Motion.time()),
                        exit = shrinkHorizontally(Motion.time(), Alignment.Start) + fadeOut(Motion.time(Motion.Fast))
                    ) {
                        val selected = index == active && index >= 0
                        val fill = if (moving != null || selected && cards) Palette.Pale else Palette.Canvas
                        Row(
                            Modifier.width(tabWidth).height(48.dp).background(fill, shape)
                                .testTag(if (tab.kind == TabKind.RECENT && index >= 0) "recent-tab" else "folder-tab-$index")
                                .clickable(enabled = index >= 0) { ui.tab(tab) }
                                .pointerInput(tab.key, index, open.size, ui.target, width) {
                                    if (index < 0 || ui.target != null) return@pointerInput
                                    var held: TabDrag? = null
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { point ->
                                            held = TabDrag(tab.key, index, width, open.lastIndex, scroll, point.x)
                                            drag = held
                                        },
                                        onDragCancel = { held?.finish(true, ui) },
                                        onDragEnd = { held?.finish(false, ui) }
                                    ) { change, amount ->
                                        change.consume()
                                        held?.let { it.delta += amount.x }
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(tab.name, Modifier.weight(1f).padding(start = textInset),
                                textAlign = TextAlign.Center, letterSpacing = 0.sp, fontSize = labelSize, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, color = when {
                                    selected -> Palette.Blue
                                    cards -> Palette.Ink
                                    else -> Palette.Muted
                                })
                            if (ui.target == null && index >= 0) {
                                IconButton(enabled = moving == null, onClick = {
                                    ui.tabs.indexOfFirst { it.key == tab.key }.takeIf { it >= 0 }?.let(ui::close)
                                }, modifier = Modifier.width(closeWidth).height(48.dp)) {
                                    Symbol(Glyph.Close, label = "关闭${tab.name}", size = 18, color = Palette.Muted)
                                }
                            }
                        }
                    }
                } }
            }
            if (active >= 0 && !cards) {
                Spacer(Modifier.align(Alignment.BottomStart).offset { IntOffset(offset.roundToPx(), 0) }
                    .width(tabWidth).height(3.dp).background(Palette.Blue, RoundedCornerShape(2.dp)))
            }
        }
        if (ui.target == null) {
            val press = remember { MutableInteractionSource() }
            IconButton(onClick = ui::landing, interactionSource = press, modifier = Modifier.size(48.dp).pressScale(press)) {
                Symbol(Glyph.Add, label = "新建标签页", size = 24)
            }
        }
    }
    HorizontalDivider(color = if (cards) Palette.Soft else Palette.Line)
}
