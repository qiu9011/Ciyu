package io.github.qiu9011.ciyu

import androidx.activity.compose.LocalActivity
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlinx.coroutines.flow.map

// Coordinates are local to the safe window, in dp. A crease can have zero thickness.
internal data class Fold(val vertical: Boolean, val start: Int, val end: Int)
internal data class Pane(val x: Int, val y: Int, val width: Int, val height: Int)
internal data class Workspace(val list: Pane, val detail: Pane? = null) {
    val split get() = detail != null
}

internal fun workspace(width: Int, height: Int, fontScale: Float, fold: Fold?, single: Boolean = false): Workspace {
    fun centered(x: Int, y: Int, w: Int, h: Int): Pane {
        val span = w.coerceAtMost(760)
        return Pane(x + (w - span) / 2, y, span, h)
    }
    if (fold != null) {
        val extent = if (fold.vertical) width else height
        if (fold.start in 1 until extent && fold.end in fold.start until extent) {
            val first = (fold.start - 8).coerceAtLeast(0)
            val last = (extent - fold.end - 8).coerceAtLeast(0)
            val a = if (fold.vertical) centered(0, 0, first, height) else centered(0, 0, width, first)
            val b = if (fold.vertical) centered(width-last, 0, last, height) else centered(0, height-last, width, last)
            if (single || minOf(first, last) < if (fold.vertical) 310 else 265)
                return Workspace(if (first > last) a else b)
            return Workspace(a, b)
        }
    }
    val minWidth = if (fontScale >= 1.5f) 880 else 760
    if (single || width < minWidth || height < 400) return Workspace(centered(0, 0, width, height))
    val span = width.coerceAtMost(1280)
    val start = (width - span) / 2
    val left = (span * .42f).toInt().coerceIn(340, 510)
    return Workspace(Pane(start, 0, left, height), Pane(start + left + 12, 0, span - left - 12, height))
}

@Composable
internal fun WindowWorkspace(single: Boolean, content: @Composable (Workspace) -> Unit) {
    val activity = requireNotNull(LocalActivity.current)
    val folds = remember(activity) {
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).map { info ->
            info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull {
                it.isSeparating || it.occlusionType == FoldingFeature.OcclusionType.FULL
            }
        }
    }
    val feature by folds.collectAsStateWithLifecycle(null)
    val safe = WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.waterfall)
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    // The keyboard resizes each pane independently. It must never change the route or split.
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(safe)) {
        val hinge = feature?.let {
            val bounds = it.bounds
            val vertical = it.orientation == FoldingFeature.Orientation.VERTICAL
            val origin = if (vertical) safe.getLeft(density, direction) else safe.getTop(density)
            fun local(px: Int) = with(density) { (px - origin).toDp().value.toInt() }
            Fold(vertical, local(if (vertical) bounds.left else bounds.top),
                local(if (vertical) bounds.right else bounds.bottom))
        }
        val plan = workspace(maxWidth.value.toInt(), maxHeight.value.toInt(), density.fontScale, hinge, single)
        val modal = if (hinge == null) null else {
            val pane = plan.detail ?: plan.list
            ModalArea(
                (pane.x + pane.width/2).dp - maxWidth/2,
                (pane.y + pane.height/2).dp - maxHeight/2,
                pane.width.dp, pane.height.dp
            )
        }
        CompositionLocalProvider(LocalModalArea provides modal) {
            if (single) Box(Modifier.inPane(plan.list)) { content(plan) } else content(plan)
        }
    }
}

internal fun Modifier.inPane(pane: Pane) = absoluteOffset(pane.x.dp, pane.y.dp)
    .size(pane.width.dp, pane.height.dp).clipToBounds().imePadding()

// The system already animates Dialog windows. Keep that one transition and move the
// actual window (including its outside-tap bounds), not just the drawn surface.
internal data class ModalArea(val dx: Dp, val dy: Dp, val width: Dp, val height: Dp)
internal val LocalModalArea = compositionLocalOf<ModalArea?> { null }

@Composable
internal fun PositionDialog() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    val area = LocalModalArea.current
    val density = LocalDensity.current
    SideEffect {
        val x = with(density) { (area?.dx ?: 0.dp).roundToPx() }
        val y = with(density) { (area?.dy ?: 0.dp).roundToPx() }
        val params = window.attributes
        // Full-width dialog windows are clamped to x = 0 by WindowManager.
        val width = if (area == null) android.view.WindowManager.LayoutParams.WRAP_CONTENT
            else with(density) { minOf(area.width - 24.dp, 560.dp).roundToPx() }
        if (params.x != x || params.y != y || params.width != width) {
            params.width = width
            params.x = x
            params.y = y
            window.attributes = params
        }
    }
}

@Composable
internal fun CiyuDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null
) {
    val area = LocalModalArea.current
    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = if (area == null) Modifier else Modifier.sizeIn(
            maxWidth = area.width - 24.dp, maxHeight = area.height - 24.dp),
        title = { PositionDialog(); title() }, text = text,
        confirmButton = confirmButton, dismissButton = dismissButton
    )
}
