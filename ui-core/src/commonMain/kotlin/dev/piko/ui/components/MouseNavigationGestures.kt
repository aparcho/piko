package dev.piko.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isBackPressed
import androidx.compose.ui.input.pointer.isForwardPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.piko.shared.i18n.tr
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.time.TimeSource

/** 桌面鼠标右键拖拽与触控板水平轻扫的导航手势方向。 */
enum class MouseGestureDirection {
    LEFT,
    RIGHT,
    UP,
    DOWN,
}

/**
 * 当前页面可响应的鼠标/触控板导航动作集合（右键手势、触控板双指轻扫与鼠标物理侧键共用）。
 * 列表越靠后的注册项优先级越高，离开组合时自动弹栈恢复上一层默认行为。
 */
@Immutable
data class MouseGestureHandlers(
    val canBack: () -> Boolean = { false },
    val onBack: () -> Boolean = { false },
    val canForward: () -> Boolean = { false },
    val onForward: () -> Boolean = { false },
    val canUp: () -> Boolean = { false },
    val onUp: () -> Boolean = { false },
    val canRefresh: () -> Boolean = { false },
    val onRefresh: () -> Boolean = { false },
) {
    fun isAvailable(direction: MouseGestureDirection): Boolean = when (direction) {
        MouseGestureDirection.LEFT -> canBack()
        MouseGestureDirection.RIGHT -> canForward()
        MouseGestureDirection.UP -> canUp()
        MouseGestureDirection.DOWN -> canRefresh()
    }

    fun dispatch(direction: MouseGestureDirection): Boolean = when (direction) {
        MouseGestureDirection.LEFT -> if (canBack()) onBack() else false
        MouseGestureDirection.RIGHT -> if (canForward()) onForward() else false
        MouseGestureDirection.UP -> if (canUp()) onUp() else false
        MouseGestureDirection.DOWN -> if (canRefresh()) onRefresh() else false
    }
}

/** 进程窗口级的鼠标手势动作栈，供根宿主与子页面分层注册。 */
class MouseGestureRegistry {
    private class Entry(val key: Any, var handlers: MouseGestureHandlers)

    private val stack = ArrayList<Entry>()

    fun register(key: Any, handlers: MouseGestureHandlers) {
        val existing = stack.indexOfFirst { it.key === key }
        if (existing >= 0) {
            stack[existing].handlers = handlers
        } else {
            stack.add(Entry(key, handlers))
        }
    }

    fun unregister(key: Any) {
        stack.removeAll { it.key === key }
    }

    fun current(): MouseGestureHandlers = stack.lastOrNull()?.handlers ?: EmptyHandlers

    companion object {
        private val EmptyHandlers = MouseGestureHandlers()
    }
}

val LocalMouseGestureRegistry = staticCompositionLocalOf<MouseGestureRegistry?> { null }

/** 在当前界面作用域内注册鼠标手势与侧键处理器，离开作用域时自动注销。 */
@Composable
fun RegisterMouseGestureHandlers(handlers: MouseGestureHandlers) {
    val registry = LocalMouseGestureRegistry.current ?: return
    val key = remember { Any() }
    SideEffect {
        registry.register(key, handlers)
    }
    DisposableEffect(registry, key) {
        registry.register(key, handlers)
        onDispose { registry.unregister(key) }
    }
}

/**
 * 纯函数方向判定：当位移达到 [thresholdPx] 且主轴优势比达到 [axisDominanceRatio] 时返回对应方向，
 * 避免斜向误触或微抖动触发手势。
 */
internal fun resolveMouseGestureDirection(
    dx: Float,
    dy: Float,
    thresholdPx: Float,
    axisDominanceRatio: Float = 1.30f,
): MouseGestureDirection? {
    val distance = hypot(dx, dy)
    if (distance < thresholdPx) return null
    val absX = abs(dx)
    val absY = abs(dy)
    return when {
        absX >= absY * axisDominanceRatio -> if (dx < 0f) MouseGestureDirection.LEFT else MouseGestureDirection.RIGHT
        absY >= absX * axisDominanceRatio -> if (dy < 0f) MouseGestureDirection.UP else MouseGestureDirection.DOWN
        else -> null
    }
}

internal const val HORIZONTAL_SWIPE_THRESHOLD = 3.2f

/**
 * 触控板 / Magic Mouse 横向双指轻扫方向判定（遵循 macOS 自然滚动习惯）：
 * - 手指向右轻扫（scrollDelta.x < 0，内容向右移）→ 返回 / 后退（[MouseGestureDirection.LEFT]）
 * - 手指向左轻扫（scrollDelta.x > 0，内容向左移）→ 前进（[MouseGestureDirection.RIGHT]）
 */
internal fun resolveHorizontalSwipeDirection(
    accumulatedDeltaX: Float,
    threshold: Float = HORIZONTAL_SWIPE_THRESHOLD,
): MouseGestureDirection? = when {
    accumulatedDeltaX <= -threshold -> MouseGestureDirection.LEFT
    accumulatedDeltaX >= threshold -> MouseGestureDirection.RIGHT
    else -> null
}

/**
 * 桌面端全局鼠标与触控板导航手势宿主：
 * 1. **触控板 / Magic Mouse 双指左右轻扫**：在 `Initial` 阶段优先识别明确的水平轻扫（避免被内层竖向滚动列表吞掉），
 *    带实时跟手边缘进度气泡与惯性静默锁（一次轻扫严格只退一级）；
 * 2. **按住鼠标右键拖拽手势**：左划后退、右划前进、上划上一级、下划刷新，伴随淡雅轨迹线与玻璃胶囊提示；
 *    未超过拖拽阈值时完全不消费右键事件，让原有右键上下文菜单照常弹出；
 * 3. **鼠标物理侧键**：后退 / 前进侧键覆盖网盘、设置、资料库、阅读器等全部页面。
 */
@Composable
fun MouseNavigationGestureHost(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val registry = remember { MouseGestureRegistry() }
    val density = LocalDensity.current
    val thresholdPx = with(density) { 36.dp.toPx() }
    val activationSlopPx = with(density) { 12.dp.toPx() }
    // 顶部标签栏与地址栏区域保留水平滚动能力，不截获双指横向轻扫
    val topChromeExclusionPx = with(density) { 96.dp.toPx() }

    val trailPoints = remember { mutableStateListOf<Offset>() }
    var activeDirection by remember { mutableStateOf<MouseGestureDirection?>(null) }
    var gestureEngaged by remember { mutableStateOf(false) }

    // 触控板双指轻扫的实时跟手进度（-1f..1f，负值为右滑返回，正值为左滑前进）
    var swipeLiveProgress by remember { mutableFloatStateOf(0f) }
    var swipeLiveNonce by remember { mutableLongStateOf(0L) }
    var swipeTriggeredDirection by remember { mutableStateOf<MouseGestureDirection?>(null) }
    var swipeTriggeredAvailable by remember { mutableStateOf(true) }
    var swipeTriggeredNonce by remember { mutableLongStateOf(0L) }

    LaunchedEffect(swipeLiveNonce) {
        if (swipeLiveProgress != 0f) {
            delay(240)
            swipeLiveProgress = 0f
        }
    }
    LaunchedEffect(swipeTriggeredNonce) {
        if (swipeTriggeredDirection != null) {
            delay(420)
            swipeTriggeredDirection = null
        }
    }

    CompositionLocalProvider(LocalMouseGestureRegistry provides registry) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .mouseNavigationGestureDetector(
                    activationSlopPx = activationSlopPx,
                    thresholdPx = thresholdPx,
                    topChromeExclusionPx = topChromeExclusionPx,
                    onBackButton = { registry.current().dispatch(MouseGestureDirection.LEFT) },
                    onForwardButton = { registry.current().dispatch(MouseGestureDirection.RIGHT) },
                    onHorizontalSwipeProgress = { signedProgress ->
                        swipeLiveProgress = signedProgress
                        swipeLiveNonce++
                    },
                    onHorizontalSwipe = { direction ->
                        swipeLiveProgress = 0f
                        val handlers = registry.current()
                        val available = handlers.isAvailable(direction)
                        swipeTriggeredDirection = direction
                        swipeTriggeredAvailable = available
                        swipeTriggeredNonce++
                        if (available) handlers.dispatch(direction) else false
                    },
                    onTrailStart = { start ->
                        trailPoints.clear()
                        trailPoints.add(start)
                        activeDirection = null
                        gestureEngaged = false
                    },
                    onTrailMove = { point, engaged, direction ->
                        if (trailPoints.isEmpty() || hypot(point.x - trailPoints.last().x, point.y - trailPoints.last().y) >= 4f) {
                            if (trailPoints.size >= 96) trailPoints.removeAt(0)
                            trailPoints.add(point)
                        }
                        gestureEngaged = engaged
                        activeDirection = direction
                    },
                    onTrailEnd = { direction ->
                        val executed = direction?.let { registry.current().dispatch(it) } ?: false
                        trailPoints.clear()
                        activeDirection = null
                        gestureEngaged = false
                        executed
                    },
                    onTrailCancel = {
                        trailPoints.clear()
                        activeDirection = null
                        gestureEngaged = false
                    },
                ),
        ) {
            content()

            // 右键拖拽手势轨迹线
            val currentDirection = activeDirection
            if (gestureEngaged && trailPoints.size >= 2) {
                val primary = MaterialTheme.colorScheme.primary
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                val available = currentDirection?.let { registry.current().isAvailable(it) } ?: false
                val strokeColor = if (available) primary.copy(alpha = 0.55f) else muted.copy(alpha = 0.30f)
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val path = Path().apply {
                        moveTo(trailPoints.first().x, trailPoints.first().y)
                        for (i in 1 until trailPoints.size) {
                            val prev = trailPoints[i - 1]
                            val curr = trailPoints[i]
                            val midX = (prev.x + curr.x) / 2f
                            val midY = (prev.y + curr.y) / 2f
                            quadraticTo(prev.x, prev.y, midX, midY)
                        }
                        lineTo(trailPoints.last().x, trailPoints.last().y)
                    }
                    drawPath(
                        path = path,
                        color = strokeColor,
                        style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                    drawCircle(
                        color = strokeColor,
                        radius = 5.dp.toPx(),
                        center = trailPoints.last(),
                    )
                }
            }

            // 触控板双指轻扫实时跟手边缘指示气泡（类似 Safari / Finder）
            val edgeDirection = when {
                swipeTriggeredDirection != null -> swipeTriggeredDirection
                abs(swipeLiveProgress) >= 0.14f -> if (swipeLiveProgress < 0f) MouseGestureDirection.LEFT else MouseGestureDirection.RIGHT
                else -> null
            }
            if (edgeDirection != null && !gestureEngaged) {
                val progress = if (swipeTriggeredDirection != null) 1f else abs(swipeLiveProgress).coerceIn(0f, 1f)
                val available = if (swipeTriggeredDirection != null) {
                    swipeTriggeredAvailable
                } else {
                    registry.current().isAvailable(edgeDirection)
                }
                val isLeftEdge = edgeDirection == MouseGestureDirection.LEFT
                val slidePx = with(density) { (22.dp.toPx() * progress).roundToInt() }
                EdgeSwipeIndicator(
                    direction = edgeDirection,
                    progress = progress,
                    available = available,
                    triggered = swipeTriggeredDirection != null,
                    modifier = Modifier
                        .align(if (isLeftEdge) Alignment.CenterStart else Alignment.CenterEnd)
                        .offset { IntOffset(if (isLeftEdge) slidePx else -slidePx, 0) },
                )
            }

            // 右键拖拽手势居中胶囊提示
            AnimatedVisibility(
                visible = gestureEngaged && currentDirection != null,
                enter = fadeIn() + scaleIn(initialScale = 0.92f),
                exit = fadeOut() + scaleOut(targetScale = 0.94f),
                modifier = Modifier.align(Alignment.Center),
            ) {
                if (currentDirection != null) {
                    MouseGestureHudPill(
                        direction = currentDirection,
                        available = registry.current().isAvailable(currentDirection),
                    )
                }
            }
        }
    }
}

@Composable
private fun EdgeSwipeIndicator(
    direction: MouseGestureDirection,
    progress: Float,
    available: Boolean,
    triggered: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val isLight = colors.surface.luminance() > 0.5f
    val icon = if (direction == MouseGestureDirection.LEFT) {
        Icons.AutoMirrored.Outlined.ArrowBack
    } else {
        Icons.AutoMirrored.Outlined.ArrowForward
    }
    val ready = triggered || progress >= 0.85f
    val bgColor = when {
        ready && available -> colors.primary
        isLight -> Color.White.copy(alpha = 0.92f)
        else -> Color(0xFF1F242E).copy(alpha = 0.92f)
    }
    val tintColor = when {
        ready && available -> colors.onPrimary
        available -> colors.primary
        else -> colors.onSurfaceVariant.copy(alpha = 0.65f)
    }
    val borderColor = when {
        ready && available -> colors.primary
        isLight -> Color.Black.copy(alpha = 0.08f)
        else -> Color.White.copy(alpha = 0.12f)
    }
    val scale = 0.84f + 0.18f * progress
    Surface(
        shape = CircleShape,
        color = bgColor,
        shadowElevation = (4f + 6f * progress).dp,
        border = BorderStroke(0.75.dp, borderColor),
        modifier = modifier
            .size(44.dp)
            .graphicsLayer {
                alpha = (0.35f + 0.65f * progress).coerceIn(0f, 1f)
                scaleX = scale
                scaleY = scale
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tintColor,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun MouseGestureHudPill(
    direction: MouseGestureDirection,
    available: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val isLight = colors.surface.luminance() > 0.5f
    val icon: ImageVector = when (direction) {
        MouseGestureDirection.LEFT -> Icons.AutoMirrored.Outlined.ArrowBack
        MouseGestureDirection.RIGHT -> Icons.AutoMirrored.Outlined.ArrowForward
        MouseGestureDirection.UP -> Icons.Outlined.ArrowUpward
        MouseGestureDirection.DOWN -> Icons.Outlined.Refresh
    }
    val label = when (direction) {
        MouseGestureDirection.LEFT -> if (available) {
            tr("后退", "Back", "戻る", "뒤로", "上一頁")
        } else {
            tr("已在起点", "At start", "先頭です", "처음입니다", "已在起點")
        }
        MouseGestureDirection.RIGHT -> if (available) {
            tr("前进", "Forward", "進む", "앞으로", "下一頁")
        } else {
            tr("无法前进", "Cannot go forward", "進めません", "앞으로 갈 수 없음", "無法前進")
        }
        MouseGestureDirection.UP -> if (available) {
            tr("上一级", "Parent folder", "上の階層", "상위 폴더", "上一層")
        } else {
            tr("已在根目录", "At root", "ルートです", "최상위입니다", "已在根目錄")
        }
        MouseGestureDirection.DOWN -> if (available) {
            tr("刷新", "Refresh", "更新", "새로고침", "重新整理")
        } else {
            tr("当前页不支持刷新", "Refresh unavailable", "更新不可", "새로고침 불가", "此頁不支援重新整理")
        }
    }
    val containerColor = if (isLight) {
        Color.White.copy(alpha = if (available) 0.94f else 0.88f)
    } else {
        Color(0xFF1C1F26).copy(alpha = if (available) 0.94f else 0.88f)
    }
    val borderColor = when {
        available -> colors.primary.copy(alpha = 0.45f)
        isLight -> Color.Black.copy(alpha = 0.08f)
        else -> Color.White.copy(alpha = 0.12f)
    }
    val badgeBg = if (available) colors.primary else colors.surfaceContainerHighest
    val badgeTint = if (available) colors.onPrimary else colors.onSurfaceVariant
    val textColor = if (available) colors.onSurface else colors.onSurfaceVariant

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = containerColor,
        tonalElevation = 0.dp,
        shadowElevation = 12.dp,
        border = BorderStroke(0.75.dp, borderColor),
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier.size(30.dp).background(badgeBg, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = badgeTint,
                    modifier = Modifier.size(17.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = textColor,
            )
        }
    }
}

private fun Modifier.mouseNavigationGestureDetector(
    activationSlopPx: Float,
    thresholdPx: Float,
    topChromeExclusionPx: Float,
    onBackButton: () -> Boolean,
    onForwardButton: () -> Boolean,
    onHorizontalSwipeProgress: (Float) -> Unit,
    onHorizontalSwipe: (MouseGestureDirection) -> Boolean,
    onTrailStart: (Offset) -> Unit,
    onTrailMove: (Offset, Boolean, MouseGestureDirection?) -> Unit,
    onTrailEnd: (MouseGestureDirection?) -> Boolean,
    onTrailCancel: () -> Unit,
): Modifier = this then MouseNavigationGestureElement(
    activationSlopPx = activationSlopPx,
    thresholdPx = thresholdPx,
    topChromeExclusionPx = topChromeExclusionPx,
    onBackButton = onBackButton,
    onForwardButton = onForwardButton,
    onHorizontalSwipeProgress = onHorizontalSwipeProgress,
    onHorizontalSwipe = onHorizontalSwipe,
    onTrailStart = onTrailStart,
    onTrailMove = onTrailMove,
    onTrailEnd = onTrailEnd,
    onTrailCancel = onTrailCancel,
)

private class MouseNavigationGestureElement(
    private val activationSlopPx: Float,
    private val thresholdPx: Float,
    private val topChromeExclusionPx: Float,
    private val onBackButton: () -> Boolean,
    private val onForwardButton: () -> Boolean,
    private val onHorizontalSwipeProgress: (Float) -> Unit,
    private val onHorizontalSwipe: (MouseGestureDirection) -> Boolean,
    private val onTrailStart: (Offset) -> Unit,
    private val onTrailMove: (Offset, Boolean, MouseGestureDirection?) -> Unit,
    private val onTrailEnd: (MouseGestureDirection?) -> Boolean,
    private val onTrailCancel: () -> Unit,
) : ModifierNodeElement<MouseNavigationGestureNode>() {
    override fun create() = MouseNavigationGestureNode(
        activationSlopPx = activationSlopPx,
        thresholdPx = thresholdPx,
        topChromeExclusionPx = topChromeExclusionPx,
        onBackButton = onBackButton,
        onForwardButton = onForwardButton,
        onHorizontalSwipeProgress = onHorizontalSwipeProgress,
        onHorizontalSwipe = onHorizontalSwipe,
        onTrailStart = onTrailStart,
        onTrailMove = onTrailMove,
        onTrailEnd = onTrailEnd,
        onTrailCancel = onTrailCancel,
    )

    override fun update(node: MouseNavigationGestureNode) {
        node.activationSlopPx = activationSlopPx
        node.thresholdPx = thresholdPx
        node.topChromeExclusionPx = topChromeExclusionPx
        node.onBackButton = onBackButton
        node.onForwardButton = onForwardButton
        node.onHorizontalSwipeProgress = onHorizontalSwipeProgress
        node.onHorizontalSwipe = onHorizontalSwipe
        node.onTrailStart = onTrailStart
        node.onTrailMove = onTrailMove
        node.onTrailEnd = onTrailEnd
        node.onTrailCancel = onTrailCancel
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "mouseNavigationGestureDetector"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MouseNavigationGestureElement) return false
        return activationSlopPx == other.activationSlopPx &&
            thresholdPx == other.thresholdPx &&
            topChromeExclusionPx == other.topChromeExclusionPx &&
            onBackButton == other.onBackButton &&
            onForwardButton == other.onForwardButton &&
            onHorizontalSwipeProgress == other.onHorizontalSwipeProgress &&
            onHorizontalSwipe == other.onHorizontalSwipe &&
            onTrailStart == other.onTrailStart &&
            onTrailMove == other.onTrailMove &&
            onTrailEnd == other.onTrailEnd &&
            onTrailCancel == other.onTrailCancel
    }

    override fun hashCode(): Int {
        var result = activationSlopPx.hashCode()
        result = 31 * result + thresholdPx.hashCode()
        result = 31 * result + topChromeExclusionPx.hashCode()
        result = 31 * result + onBackButton.hashCode()
        result = 31 * result + onForwardButton.hashCode()
        result = 31 * result + onHorizontalSwipeProgress.hashCode()
        result = 31 * result + onHorizontalSwipe.hashCode()
        result = 31 * result + onTrailStart.hashCode()
        result = 31 * result + onTrailMove.hashCode()
        result = 31 * result + onTrailEnd.hashCode()
        result = 31 * result + onTrailCancel.hashCode()
        return result
    }
}

private class MouseNavigationGestureNode(
    var activationSlopPx: Float,
    var thresholdPx: Float,
    var topChromeExclusionPx: Float,
    var onBackButton: () -> Boolean,
    var onForwardButton: () -> Boolean,
    var onHorizontalSwipeProgress: (Float) -> Unit,
    var onHorizontalSwipe: (MouseGestureDirection) -> Boolean,
    var onTrailStart: (Offset) -> Unit,
    var onTrailMove: (Offset, Boolean, MouseGestureDirection?) -> Unit,
    var onTrailEnd: (MouseGestureDirection?) -> Boolean,
    var onTrailCancel: () -> Unit,
) : Modifier.Node(), PointerInputModifierNode {
    private var trackingSecondary = false
    private var engaged = false
    private var startPosition = Offset.Zero
    private var currentDirection: MouseGestureDirection? = null

    private var swipeAccumX = 0f
    private var lastSwipeMark: TimeSource.Monotonic.ValueTimeMark? = null
    private var swipeCooldownMark: TimeSource.Monotonic.ValueTimeMark? = null
    private var awaitingSwipeIdle = false
    private var lastTriggeredSign = 0
    private var minInertiaAbsDelta = Float.MAX_VALUE

    override fun onPointerEvent(
        pointerEvent: PointerEvent,
        pass: PointerEventPass,
        bounds: IntSize,
    ) {
        if (pass != PointerEventPass.Initial) return
        val change = pointerEvent.changes.firstOrNull() ?: return
        if (change.type == PointerType.Touch) return

        when (pointerEvent.type) {
            PointerEventType.Scroll -> {
                handleHorizontalSwipe(pointerEvent, change.position)
            }
            PointerEventType.Press -> {
                when {
                    pointerEvent.buttons.isBackPressed -> {
                        if (onBackButton()) change.consume()
                    }
                    pointerEvent.buttons.isForwardPressed -> {
                        if (onForwardButton()) change.consume()
                    }
                    pointerEvent.buttons.isSecondaryPressed -> {
                        trackingSecondary = true
                        engaged = false
                        startPosition = change.position
                        currentDirection = null
                        onTrailStart(change.position)
                    }
                }
            }
            PointerEventType.Move -> {
                if (!trackingSecondary) return
                // macOS AWT 右键拖拽帧中 buttons.isSecondaryPressed 可能抖动，以 change.pressed 为准
                if (!change.pressed) {
                    finishOrCancelSecondary(change)
                    return
                }
                val dx = change.position.x - startPosition.x
                val dy = change.position.y - startPosition.y
                val dist = hypot(dx, dy)
                if (!engaged && dist >= activationSlopPx) {
                    engaged = true
                }
                if (engaged) {
                    currentDirection = resolveMouseGestureDirection(dx, dy, thresholdPx)
                    onTrailMove(change.position, true, currentDirection)
                    change.consume()
                }
            }
            PointerEventType.Release -> {
                if (!trackingSecondary) return
                finishOrCancelSecondary(change)
            }
            else -> Unit
        }
    }

    private fun finishOrCancelSecondary(change: androidx.compose.ui.input.pointer.PointerInputChange) {
        val wasEngaged = engaged
        val direction = currentDirection
        reset(cancel = false)
        if (wasEngaged) {
            change.consume()
            onTrailEnd(direction)
        } else {
            onTrailCancel()
        }
    }

    private fun handleHorizontalSwipe(pointerEvent: PointerEvent, position: Offset) {
        // 顶部标签栏与地址栏面包屑区域保留原生横向滚动
        if (position.y < topChromeExclusionPx) return
        val delta = pointerEvent.changes.fold(Offset.Zero) { acc, c -> acc + c.scrollDelta }
        if (abs(delta.x) < 0.01f) return

        // 只有在水平分量明显大于竖向分量时才判定为水平导航手势；竖向滚动完全放行给列表
        if (abs(delta.x) <= abs(delta.y) * 1.15f) {
            if (abs(delta.y) > 0.3f) {
                swipeAccumX = 0f
                onHorizontalSwipeProgress(0f)
            }
            return
        }

        val now = TimeSource.Monotonic.markNow()
        val last = lastSwipeMark
        val gapMs = last?.elapsedNow()?.inWholeMilliseconds ?: Long.MAX_VALUE
        lastSwipeMark = now

        val cooldownMs = swipeCooldownMark?.elapsedNow()?.inWholeMilliseconds ?: Long.MAX_VALUE
        val currentAbsX = abs(delta.x)
        val currentSign = if (delta.x < 0f) -1 else 1

        // 触发一次后过滤同一划的单调衰减惯性滚尾；
        // 但一旦满足以下任一条件即立刻识别为「全新第二下手势」，绝不吞掉连续第二划：
        // 1) 静默间隔 >= 160ms；
        // 2) 方向反转且已过 200ms；
        // 3) 已过 300ms 冷却且速度相对惯性谷底明显重新抬升（手指再次发力）。
        if (awaitingSwipeIdle) {
            val isDirectionReversed = lastTriggeredSign != 0 && currentSign != lastTriggeredSign && cooldownMs >= 200L
            val isReaccelerated = cooldownMs >= SWIPE_COOLDOWN_MS &&
                minInertiaAbsDelta < Float.MAX_VALUE &&
                currentAbsX >= maxOf(minInertiaAbsDelta * 2.0f, 0.35f)
            if (gapMs >= SWIPE_IDLE_RESET_MS || isDirectionReversed || isReaccelerated) {
                awaitingSwipeIdle = false
                minInertiaAbsDelta = Float.MAX_VALUE
                swipeAccumX = 0f
            } else {
                if (currentAbsX < minInertiaAbsDelta) minInertiaAbsDelta = currentAbsX
                swipeAccumX = 0f
                pointerEvent.changes.forEach { it.consume() }
                return
            }
        }
        if (cooldownMs < SWIPE_COOLDOWN_MS) {
            swipeAccumX = 0f
            pointerEvent.changes.forEach { it.consume() }
            return
        }
        if (gapMs > SWIPE_SESSION_GAP_MS) {
            swipeAccumX = 0f
        }
        // 反向折返时重置累积量，避免来回晃动误触
        if (swipeAccumX != 0f && (swipeAccumX > 0f) != (delta.x > 0f)) {
            swipeAccumX = 0f
        }

        swipeAccumX += delta.x
        // 消费掉本次明确水平滚动，防止内层 LazyVerticalGrid 因微小 delta.y 抖动或吞掉事件
        pointerEvent.changes.forEach { it.consume() }

        val direction = resolveHorizontalSwipeDirection(swipeAccumX)
        if (direction != null) {
            swipeAccumX = 0f
            awaitingSwipeIdle = true
            lastTriggeredSign = currentSign
            minInertiaAbsDelta = currentAbsX
            swipeCooldownMark = now
            onHorizontalSwipe(direction)
        } else {
            val signedProgress = (swipeAccumX / HORIZONTAL_SWIPE_THRESHOLD).coerceIn(-1f, 1f)
            onHorizontalSwipeProgress(signedProgress)
        }
    }

    override fun onCancelPointerInput() {
        if (trackingSecondary) reset(cancel = true)
        swipeAccumX = 0f
        awaitingSwipeIdle = false
        minInertiaAbsDelta = Float.MAX_VALUE
        onHorizontalSwipeProgress(0f)
    }

    override fun onDetach() {
        if (trackingSecondary) reset(cancel = true)
        swipeAccumX = 0f
        awaitingSwipeIdle = false
        minInertiaAbsDelta = Float.MAX_VALUE
    }

    private fun reset(cancel: Boolean) {
        trackingSecondary = false
        engaged = false
        currentDirection = null
        if (cancel) onTrailCancel()
    }

    private companion object {
        const val SWIPE_SESSION_GAP_MS = 320L
        const val SWIPE_IDLE_RESET_MS = 160L
        const val SWIPE_COOLDOWN_MS = 300L
    }
}
