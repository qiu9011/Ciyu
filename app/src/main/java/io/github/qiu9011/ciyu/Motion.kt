package io.github.qiu9011.ciyu

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.input.pointer.PointerEventPass
import kotlinx.coroutines.launch
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.layer.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.interaction.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight

// Retain the list and its search index across navigation. An inactive page is neither
// placed nor hit-tested once it has faded, and is hidden from accessibility immediately.
@Composable
internal fun HomePage(active: Boolean, side: Int, content: @Composable () -> Unit) {
    var visited by remember { mutableStateOf(active) }
    val reduced = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor == 0f
    val amount = animateFloatAsState(
        if (active) 1f else 0f,
        tween(if (active) 190 else 135, easing = FastOutSlowInEasing),
        label = "主页面"
    )
    if (!active && !visited) return
    if (!visited) SideEffect { visited = true }
    val placed by remember(active, reduced) { derivedStateOf { active || (!reduced && amount.value > 0f) } }
    val sign = if (LocalLayoutDirection.current == LayoutDirection.Ltr) side else -side
    Box(Modifier.fillMaxSize().zIndex(if (active) 1f else 0f)
        .then(if (active) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() })
        .layout { measurable, constraints ->
            val p = measurable.measure(constraints)
            layout(p.width, p.height) {
                if (placed) p.place(0, 0)
            }
        }
        .graphicsLayer {
            alpha = if (reduced) 1f else amount.value
            translationX = sign * 20.dp.toPx() * (1f - alpha)
        }
        .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }) {
        content()
    }
}

internal val LocalPageActive = compositionLocalOf { true }

// The outgoing screen is tied to its own immutable destination. No extra size animation,
// and no input/back handlers left active on the screen moving underneath the new one.
@Composable
internal fun <T> PageChange(
    value: T, modifier: Modifier = Modifier, order: (T) -> Int, content: @Composable (T) -> Unit
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val reduced = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor == 0f
    AnimatedContent(value, modifier.clipToBounds(), transitionSpec = {
        if (reduced) return@AnimatedContent (EnterTransition.None togetherWith ExitTransition.None).using(null)
        val direction = if ((order(targetState) >= order(initialState)) != rtl) 1 else -1
        val enter = fadeIn(tween(175, easing = LinearOutSlowInEasing)) +
            slideInHorizontally(tween(210, easing = LinearOutSlowInEasing)) { direction * it / 12 }
        val exit = fadeOut(tween(130)) + slideOutHorizontally(tween(145)) { -direction * it / 22 }
        (enter togetherWith exit).using(null)
    }, label = "页面切换") { page ->
        val active = page == value && LocalPageActive.current
        CompositionLocalProvider(LocalPageActive provides active) {
            val outgoing = if (active) Modifier else Modifier
                .clearAndSetSemantics { hideFromAccessibility() }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                }
            Box(Modifier.fillMaxSize().then(outgoing)) {
                content(page)
            }
        }
    }
}

// Keep drag progress in the layer. Cancellation returns to the same editor and never
// invokes its confirmation path. The system duration scale also governs the settle.
@Composable
internal fun Modifier.backGesture(enabled: Boolean, onBack: () -> Unit): Modifier {
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val scale = scope.coroutineContext[MotionDurationScale]
    PredictiveBackHandler(enabled && LocalPageActive.current) { events ->
        try {
            events.collect { event ->
                if (scale?.scaleFactor != 0f) offset.snapTo(if (event.swipeEdge == 0) event.progress else -event.progress)
            }
            onBack()
        } finally {
            scope.launch { offset.animateTo(0f, tween(145, easing = LinearOutSlowInEasing)) }
        }
    }
    return graphicsLayer {
        val progress = offset.value
        translationX = progress * 36.dp.toPx()
        scaleX = 1f - kotlin.math.abs(progress) * .045f
        scaleY = scaleX
    }
}

@Composable
internal fun AudioMark(modifier:Modifier=Modifier) {
    Image(
        painter = androidx.compose.ui.res.painterResource(R.drawable.ic_ciyu_mark),
        contentDescription = null,
        modifier = modifier.size(32.dp)
    )
}


internal val LocalMist = staticCompositionLocalOf<GraphicsLayer?> { null }

@Composable
internal fun Modifier.mistBackground(mist: GraphicsLayer):Modifier {
    val c=colors
    val dark=c.surface.luminance()<.4f
    return drawWithCache {
        val w=112f
        val h=(w*size.height/size.width.coerceAtLeast(1f)).coerceIn(1f,400f).toInt().toFloat()
        fun haze(day:Long,night:Long,x:Float,y:Float,r:Float):Brush {
            val tint=Color(if(dark)night else day)
            return Brush.radialGradient(listOf(tint,tint.copy(alpha=0f)),Offset(x*w,y*h),r*w)
        }
        val layers=listOf(
            haze(0xffb4efda,0xff184d42,-.06f,.06f,.99f),
            haze(0xffc1e3ff,0xff19354a,1.04f,.33f,.86f),
            haze(0xffd2f5e3,0xff163e34,.02f,.8f,.85f),
            haze(0xffc2e9ff,0xff1a3544,.9f,1.08f,.75f))
        // Bake the static haze once, instead of blending four full-screen gradients per frame.
        val tile=ImageBitmap(w.toInt(),h.toInt())
        CanvasDrawScope().draw(this,layoutDirection,Canvas(tile),Size(w,h)) {
            drawRect(c.background)
            layers.forEach { drawRect(it) }
        }
        onDrawBehind {
            mist.record { drawImage(tile, dstSize = IntSize(size.width.toInt(), size.height.toInt())) }
            drawLayer(mist)
        }
    }
}

// Static surfaces that move with their own content.
@Composable
internal fun Modifier.frost(shape:Shape=CircleShape,accent:Boolean=false):Modifier {
    val dark=colors.surface.luminance()<.4f
    val tint=when {
        accent && dark -> listOf(0x66307d70,0x52396c73,0x5a245c58)
        accent -> listOf(0x9af5fffc,0x8ab0eadc,0x899adbdc)
        dark -> listOf(0x71415a5e,0x522d4449,0x60374853)
        else -> listOf(0xa8ffffff,0x68ffffff,0x89f7fffc)
    }.map {Color(it.toLong())}
    val rim=if(dark) Color.White.copy(.23f) else Color.White.copy(.96f)
    return this.clip(shape).background(Brush.linearGradient(tint))
        .border(1.dp,Brush.linearGradient(listOf(rim,colors.primary.copy(if(accent).26f else .09f),rim.copy(if(dark).13f else .76f))),shape)
}

@Composable
internal fun FrostButton(onClick:()->Unit,modifier:Modifier=Modifier,enabled:Boolean=true,
    contentPadding:PaddingValues=PaddingValues(horizontal=18.dp,vertical=10.dp),
    content:@Composable RowScope.()->Unit) {
    val source=remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale=animateFloatAsState(if(pressed).96f else 1f,spring(.78f,650f),label="按下")
    Box(modifier,contentAlignment=Alignment.Center){
        Button(onClick=onClick,enabled=enabled,interactionSource=source,
            modifier=Modifier.graphicsLayer { scaleX=scale.value;scaleY=scale.value;alpha=if(enabled)1f else .5f }
                .frost(accent=true),contentPadding=contentPadding,
            colors=ButtonDefaults.buttonColors(containerColor=Color.Transparent,contentColor=colors.primary,
                disabledContainerColor=Color.Transparent,disabledContentColor=colors.onSurfaceVariant),
            content=content)
    }
}

@Composable
internal fun GlassPanel(content:@Composable ColumnScope.()->Unit) {
    Column(Modifier.fillMaxWidth().frost(RoundedCornerShape(26.dp)).padding(horizontal=17.dp,vertical=15.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp),content=content)
}

internal class PageBackdrop(val layer: GraphicsLayer) {
    var origin by mutableStateOf(Offset.Zero)
}

// Only the scrolling page is captured. The foreground controls never sample themselves.
@Composable
internal fun GlassStack(
    modifier: Modifier,
    fullWidthOverlay: Boolean = true,
    content: @Composable (bottomInset: Dp) -> Unit,
    overlay: @Composable ColumnScope.(PageBackdrop) -> Unit
) {
    val layer = rememberGraphicsLayer()
    val page = remember(layer) { PageBackdrop(layer) }
    val density = LocalDensity.current
    var height by remember { mutableIntStateOf(0) }
    Box(modifier) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { page.origin = it.positionInRoot() }
            .drawWithContent {
                layer.record { this@drawWithContent.drawContent() }
                // Leave the gaps between editor panels clear, while retaining the full blur source.
                val visibleHeight = if (fullWidthOverlay) size.height - height else size.height
                clipRect(bottom = visibleHeight.coerceAtLeast(0f)) { drawLayer(layer) }
            }) {
            content(with(density) { height.toDp() })
        }
        Column(Modifier.align(Alignment.BottomCenter).onSizeChanged { height = it.height }
            // Keep taps between buttons from reaching obscured lyric rows or tag fields.
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
            horizontalAlignment = Alignment.CenterHorizontally) {
            overlay(page)
        }
    }
}

@Composable
internal fun Modifier.liveGlass(page: PageBackdrop, shape: Shape = CircleShape): Modifier {
    val sample = rememberGraphicsLayer()
    val mist = LocalMist.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    val base = colors.surface
    val rim = if (base.luminance() < .4f) Color.White.copy(.25f) else Color.White.copy(.88f)
    return onGloballyPositioned { origin = it.positionInRoot() }.clip(shape).drawWithCache {
        // Render only this panel and a small bleed area at half resolution.
        val bleed = 12.dp.toPx()
        val sampleSize = IntSize(
            (size.width / 2 + bleed).toInt().coerceAtLeast(1),
            (size.height / 2 + bleed).toInt().coerceAtLeast(1)
        )
        val radius = 6.dp.toPx() / 2
        sample.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
        val tint = Brush.verticalGradient(listOf(base.copy(.36f), base.copy(.18f)))
        onDrawBehind {
            val offset = page.origin - origin
            sample.record(size = sampleSize) {
                drawRect(base)
                scale(.5f, pivot = Offset.Zero) {
                    if (mist != null) translate(bleed - origin.x, bleed - origin.y) { drawLayer(mist) }
                    translate(offset.x + bleed, offset.y + bleed) { drawLayer(page.layer) }
                }
            }
            translate(-bleed, -bleed) {
                scale(2f, pivot = Offset.Zero) { drawLayer(sample) }
            }
            drawRect(tint)
        }
    }.border(1.dp, Brush.linearGradient(listOf(rim, rim.copy(alpha = rim.alpha * .35f), rim)), shape)
}

@Composable
internal fun Dock(modifier:Modifier,settings:Boolean,onSelect:(Boolean)->Unit){
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    val offset=animateFloatAsState(if(settings) 1f else 0f,tween(190, easing = FastOutSlowInEasing),label="导航")
    Box(modifier.shadow(7.dp,CircleShape,ambientColor=Color(0xff356963),spotColor=Color(0xff275e63))
        .width(248.dp).height(62.dp).background(colors.surface.copy(.96f), CircleShape).frost()) {
        Box(Modifier.matchParentSize().padding(5.dp)){
            Box(Modifier.fillMaxHeight().fillMaxWidth(.5f)
                .graphicsLayer { translationX=direction*size.width*offset.value }.frost(accent=true))
            Row(Modifier.fillMaxSize().selectableGroup()){
                for(i in 0..1) {
                    val selected=settings==(i==1)
                    val tint=if(selected) colors.primary else colors.onSurfaceVariant
                    Row(Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                        .selectable(selected,role=Role.Tab,onClick={onSelect(i==1)}),
                        horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
                        Icon(if(i==0)Icons.Rounded.LibraryMusic else Icons.Rounded.Tune,null,
                            Modifier.size(21.dp).graphicsLayer {
                                val active=if(i==0)1-offset.value else offset.value
                                scaleX=.92f+active*.12f
                                scaleY=scaleX
                            },tint=tint)
                        Spacer(Modifier.width(6.dp))
                        Text(if(i==0)"曲库" else "设置",fontWeight=if(selected)FontWeight.Bold else FontWeight.Medium,color=tint)
                    }
                }
            }
        }
    }
}

@Composable
internal fun GlassSwitch(checked:Boolean,onCheckedChange:((Boolean)->Unit)?,enabled:Boolean=true) {
    Switch(checked=checked,onCheckedChange=onCheckedChange,enabled=enabled,
        colors=SwitchDefaults.colors(
            checkedThumbColor=colors.primary,checkedTrackColor=colors.primary.copy(.17f),
            checkedBorderColor=colors.primary.copy(.38f),uncheckedTrackColor=colors.surface.copy(.38f),
            uncheckedThumbColor=colors.onSurfaceVariant.copy(.64f),uncheckedBorderColor=colors.onSurface.copy(.23f)))
}
