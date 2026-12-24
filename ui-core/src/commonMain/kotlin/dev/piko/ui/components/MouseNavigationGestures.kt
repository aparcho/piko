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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.piko.shared.i18n.tr
import kotlin.math.abs
import kotlin.math.hypot

/** 桌面鼠标右键拖拽手势方向。 */
enum class MouseGestureDirection {
    LEFT,
    RIGHT,
    UP,
    DOWN,
}

/**
 * 当前页面可响应的鼠标导航动作集合（右键手势与鼠标物理侧键共用）。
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
    axisDominanceRatio: Float = 1.35f,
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

/**
 * 桌面端全局鼠标导航手势宿主：
 * - 按住鼠标右键拖动触发方向手势（左划后退、右划前进、上划上一级、下划刷新），伴随淡雅轨迹线与胶囊提示；
 * - 未超过拖拽阈值时完全不消费右键事件，让原有右键上下文菜单照常弹出；
 * - 统一处理鼠标物理侧键（后退 / 前进），覆盖网盘、设置、资料库、阅读器等全部页面。
 */
@Composable
fun MouseNavigationGestureHost(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val registry = remember { MouseGestureRegistry() }
    val density = LocalDensity.current
    val thresholdPx = with(density) { 36.dp.toPx() }
    val activationSlopPx = with(density) { 14.dp.toPx() }

    val trailPoints = remember { mutableStateListOf<Offset>() }
    var activeDirection by remember { mutableStateOf<MouseGestureDirection?>(null) }
    var gestureEngaged by remember { mutableStateOf(false) }

    CompositionLocalProvider(LocalMouseGestureRegistry provides registry) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .mouseNavigationGestureDetector(
                    activationSlopPx = activationSlopPx,
                    thresholdPx = thresholdPx,
                    onBackButton = { registry.current().dispatch(MouseGestureDirection.LEFT) },
                    onForwardButton = { registry.current().dispatch(MouseGestureDirection.RIGHT) },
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

            val currentDirection = activeDirection
            if (gestureEngaged && trailPoints.size >= 2) {
                val primary = MaterialTheme.colorScheme.primary
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                val available = currentDirection?.let { registry.current().isAvailable(it) } ?: false
                val strokeColor = if (available) primary.copy(alpha = 0.45f) else muted.copy(alpha = 0.28f)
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

            AnimatedVisibility(
                visible = gestureEngaged && currentDirection != null,
                enter = fadeIn() + scaleIn(initialScale = 0.92f),
                exit = fadeOut() + scaleOut(targetScale = 0.94f),
                modifier = Modifier.align(Alignment.Center),
            ) {
                if (currentDirection != null) {
                    val available = registry.current().isAvailable(currentDirection)
                    MouseGestureHudPill(direction = currentDirection, available = available)
                }
            }
        }
    }
}

@Composable
private fun MouseGestureHudPill(
    direction: MouseGestureDirection,
    available: Boolean,
) {
    val colors = MaterialTheme.colorScheme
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
    val containerColor = if (available) {
        colors.surfaceContainerHigh.copy(alpha = 0.94f)
    } else {
        colors.surfaceContainer.copy(alpha = 0.88f)
    }
    val borderColor = if (available) {
        colors.primary.copy(alpha = 0.35f)
    } else {
        colors.outlineVariant.copy(alpha = 0.35f)
    }
    val badgeBg = if (available) colors.primaryContainer else colors.surfaceContainerHighest
    val badgeTint = if (available) colors.onPrimaryContainer else colors.onSurfaceVariant
    val textColor = if (available) colors.onSurface else colors.onSurfaceVariant

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = containerColor,
        tonalElevation = 6.dp,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, borderColor),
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
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                color = textColor,
            )
        }
    }
}

private fun Modifier.mouseNavigationGestureDetector(
    activationSlopPx: Float,
    thresholdPx: Float,
    onBackButton: () -> Boolean,
    onForwardButton: () -> Boolean,
    onTrailStart: (Offset) -> Unit,
    onTrailMove: (Offset, Boolean, MouseGestureDirection?) -> Unit,
    onTrailEnd: (MouseGestureDirection?) -> Boolean,
    onTrailCancel: () -> Unit,
): Modifier = this then MouseNavigationGestureElement(
    activationSlopPx = activationSlopPx,
    thresholdPx = thresholdPx,
    onBackButton = onBackButton,
    onForwardButton = onForwardButton,
    onTrailStart = onTrailStart,
    onTrailMove = onTrailMove,
    onTrailEnd = onTrailEnd,
    onTrailCancel = onTrailCancel,
)

private class MouseNavigationGestureElement(
    private val activationSlopPx: Float,
    private val thresholdPx: Float,
    private val onBackButton: () -> Boolean,
    private val onForwardButton: () -> Boolean,
    private val onTrailStart: (Offset) -> Unit,
    private val onTrailMove: (Offset, Boolean, MouseGestureDirection?) -> Unit,
    private val onTrailEnd: (MouseGestureDirection?) -> Boolean,
    private val onTrailCancel: () -> Unit,
) : ModifierNodeElement<MouseNavigationGestureNode>() {
    override fun create() = MouseNavigationGestureNode(
        activationSlopPx = activationSlopPx,
        thresholdPx = thresholdPx,
        onBackButton = onBackButton,
        onForwardButton = onForwardButton,
        onTrailStart = onTrailStart,
        onTrailMove = onTrailMove,
        onTrailEnd = onTrailEnd,
        onTrailCancel = onTrailCancel,
    )

    override fun update(node: MouseNavigationGestureNode) {
        node.activationSlopPx = activationSlopPx
        node.thresholdPx = thresholdPx
        node.onBackButton = onBackButton
        node.onForwardButton = onForwardButton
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
            onBackButton == other.onBackButton &&
            onForwardButton == other.onForwardButton &&
            onTrailStart == other.onTrailStart &&
            onTrailMove == other.onTrailMove &&
            onTrailEnd == other.onTrailEnd &&
            onTrailCancel == other.onTrailCancel
    }

    override fun hashCode(): Int {
        var result = activationSlopPx.hashCode()
        result = 31 * result + thresholdPx.hashCode()
        result = 31 * result + onBackButton.hashCode()
        result = 31 * result + onForwardButton.hashCode()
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
    var onBackButton: () -> Boolean,
    var onForwardButton: () -> Boolean,
    var onTrailStart: (Offset) -> Unit,
    var onTrailMove: (Offset, Boolean, MouseGestureDirection?) -> Unit,
    var onTrailEnd: (MouseGestureDirection?) -> Boolean,
    var onTrailCancel: () -> Unit,
) : Modifier.Node(), PointerInputModifierNode {
    private var trackingSecondary = false
    private var engaged = false
    private var startPosition = Offset.Zero
    private var currentDirection: MouseGestureDirection? = null

    override fun onPointerEvent(
        pointerEvent: PointerEvent,
        pass: PointerEventPass,
        bounds: IntSize,
    ) {
        if (pass != PointerEventPass.Initial) return
        val change = pointerEvent.changes.firstOrNull() ?: return
        if (change.type == PointerType.Touch) return

        when (pointerEvent.type) {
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
                if (!pointerEvent.buttons.isSecondaryPressed) {
                    reset(cancel = true)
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
            else -> Unit
        }
    }

    override fun onCancelPointerInput() {
        if (trackingSecondary) reset(cancel = true)
    }

    override fun onDetach() {
        if (trackingSecondary) reset(cancel = true)
    }

    private fun reset(cancel: Boolean) {
        trackingSecondary = false
        engaged = false
        currentDirection = null
        if (cancel) onTrailCancel()
    }
}
