package com.github.avbox.osc.ui.player

import android.content.res.Configuration
import android.content.res.Resources
import android.util.TypedValue
import androidx.annotation.DimenRes
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import com.github.avbox.osc.R
import com.github.avbox.osc.player.state.ParamsChoice
import com.github.avbox.osc.player.state.PlayerActions
import com.github.avbox.osc.player.state.PlayerUiState
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.player.gesture.VideoGestureHandler
import com.github.avbox.osc.player.gesture.VideoGestureSession
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@Composable
fun PlayerOverlay(
    state: PlayerUiState,
    actions: PlayerActions,
    decodeChoice: ParamsChoice,
    gestureHandler: VideoGestureHandler,
    gestureSession: (width: Int, height: Int, screenWidth: Int, downY: Float) -> VideoGestureSession,
    onTapPending: () -> Unit,
) {
    val screenWidthPx = LocalContext.current.resources.displayMetrics.widthPixels
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .videoGestureLayer(
                handler = gestureHandler,
                sessionProvider = { size, downY ->
                    val sizeW = size.width
                    val sizeH = size.height
                    if (state.overlayPanelOpen || sizeW <= 0 || sizeH <= 0) {
                        null
                    } else {
                        gestureSession(sizeW, sizeH, screenWidthPx, downY)
                    }
                },
                onTapPending = onTapPending,
            ),
    ) {
        val iconBox = playerIconBox(maxWidth - playerEdgePadding() * 2)
        PlayerTipLayer(state)
        PlayerSlideVisibility(
            visible = state.topLeftVisible || (state.topRightVisible && !state.previewMode),
            fromTop = true,
        ) {
            PlayerTopBar(state, actions)
        }
        PlayerSlideVisibility(
            visible = state.controlsVisible,
            fromTop = false,
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            PlayerBottomBar(state, actions)
        }
        PlayerSlideHint(state)
        PlayerSeekHint(state)
        PlayerFadeVisibility(
            visible = state.loadingVisible && !state.tipVisible,
            enterMs = PLAYER_OSD_IN_MS,
            exitMs = if (state.tipVisible) 0 else PLAYER_OSD_OUT_MS,
        ) {
            PlayerLoadingLayer(state)
        }
        PlayerNetSpeedCenter(state)
        PlayerSideButtons(state, actions, iconBox)
        PlayerFadeVisibility(
            visible = state.infoOsdVisible,
            enterMs = PLAYER_OSD_IN_MS,
            exitMs = PLAYER_OSD_OUT_MS,
        ) {
            PlayerInfoOsd(state, actions, maxWidth)
        }
        PlayerSpeedBoostHint(state)

        state.selectDialog?.let { dialogState ->
            PlayerSelectDialog(
                dialogState = dialogState,
                onDismiss = state::dismissSelectDialog,
            )
        }

        state.paramsSheet?.let { sheet ->
            PlayerParamsSheet(
                sheet = sheet,
                decodeChoice = decodeChoice,
                tab = state.paramsTab,
                onTabSelected = state::selectParamsTab,
                osdVisible = state.infoOsdVisible,
                onToggleOsd = actions::onInfoOsdClicked,
                slideFromEnd = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE,
                onDismiss = state::dismissParamsSheet,
            )
        }

        state.danmuSettingSheet?.let { sheet ->
            DanmuSettingSheet(sheet) { state.dismissDanmuSettingSheet() }
        }
        // 弹幕搜索面板挂载已移除（fix8）
        state.subtitleSheet?.let { sheet ->
            SubtitleSheet(sheet) { state.dismissSubtitleSheet() }
        }
        state.subtitleSearchSheet?.let { sheet ->
            SubtitleSearchSheet(sheet) { state.dismissSubtitleSearchSheet() }
        }
        // 后台「非会员免费试看时间 / 提示自动关闭时间 / 试看结束跳转界面」
        TrialWatchGate(state, actions)
        // 后台「播放界面右上角logo地址」：常驻播放页，不受顶栏控制层显隐影响；
        // 位置由 ui_app_banner_pos 按横竖屏决定，没填地址时 PlayerCornerLogo 直接不组合。
        PlayerCornerLogo(
            modifier = Modifier
                .align(bannerAlignment(LocalConfiguration.current.orientation ==
                    Configuration.ORIENTATION_LANDSCAPE))
                .padding(12.dp),
        )
    }

    LaunchedEffect(state.seekHintVisible, state.seekHintText) {
        if (state.seekHintVisible) {
            delay(1000)
            actions.hideSeekHint()
        }
    }
    LaunchedEffect(state.slideHintVisible, state.slideHintText) {
        if (state.slideHintVisible) {
            delay(1000)
            actions.hideSlideHint()
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            runCatching { actions.refreshSystemInfo() }
                .onFailure { AppLog.e("echo-osd-refresh-failed: $it") }
            delay(1000)
        }
    }
}

private const val PLAYER_DESIGN_WIDTH = 1280f
private val PLAYER_DIM_MAX_DP = 96.dp
private const val PLAYER_TEXT_MAX_SP = 24f
// 面板绝对上限：AutoSize 会把 screenWidthDp/screenHeightDp 改写成设计基准
// 1280/720，按它算比例会得到 1126dp 宽的面板并溢出视频区域。钳到固定 dp，
// 横竖屏、任意 density 下面板都不会撑破播放器边界。
private val PANEL_MAX_WIDTH_DP = 640.dp
private val PANEL_MAX_HEIGHT_DP = 480.dp

@Composable
private fun playerMmScale(): Float {
    val container = LocalWindowInfo.current.containerSize
    val longEdgePx = if (container.width > 0 && container.height > 0) {
        maxOf(container.width, container.height).toFloat()
    } else {
        val conf = LocalConfiguration.current
        maxOf(conf.screenWidthDp, conf.screenHeightDp) * LocalDensity.current.density
    }
    return if (longEdgePx > 0f) longEdgePx / PLAYER_DESIGN_WIDTH else 1f
}

private fun rawMm(resources: Resources, @DimenRes id: Int): Float? {
    val tv = TypedValue()
    try {
        resources.getValue(id, tv, true)
    } catch (e: Resources.NotFoundException) {
        return null
    }
    if (tv.type != TypedValue.TYPE_DIMENSION) return null
    // 本项目 vs_*/ts_* 全以 mm 声明。部分 aapt/API 组合会把 mm 规范化成 PX，
    // 旧实现只认 COMPLEX_UNIT_MM 于是返回 null，令 playerDim 退到 getDimension
    // （物理毫米按 xdpi 换算成 700~1500px），再被「短边」钳成整屏宽圆环；
    // 短边横竖屏取值不同，正是白环在两个朝向间跷跷板反复的根因。
    // 这里把任意 dimension 单位都折算回毫米设计数值，保证输出与朝向无关。
    val v = TypedValue.complexToFloat(tv.data)
    val xdpi = resources.displayMetrics.xdpi.takeIf { it > 0f } ?: 160f
    return when (tv.data and TypedValue.COMPLEX_UNIT_MASK) {
        TypedValue.COMPLEX_UNIT_PX -> v / (xdpi / 25.4f)
        TypedValue.COMPLEX_UNIT_DIP -> v * 25.4f / 160f
        TypedValue.COMPLEX_UNIT_SP -> v * 25.4f / 160f
        TypedValue.COMPLEX_UNIT_PT -> v * 25.4f / 72f
        TypedValue.COMPLEX_UNIT_IN -> v * 25.4f
        else -> v  // COMPLEX_UNIT_MM 及其它：complexToFloat 已是毫米设计数值
    }
}

@Composable
internal fun playerDim(@DimenRes id: Int): Dp {
    val res = LocalContext.current.resources
    val raw = rawMm(res, id)
    // 设计坐标一律走「毫米数值 × 长边/1280」线性缩放；绝不调用 getDimension，
    // 后者把 mm 按物理 xdpi 换算成 700~1500px，正是整屏宽白环的来源。
    // rawMm 已对任意单位归一化，理论上不会为 null；万一为 null 退回保守小值，
    // 也绝不再引入与设备 xdpi 相关的巨大尺寸。
    if (raw == null) return 24.dp
    val designPx = raw * playerMmScale()
    val pxInt = if (designPx == 0f) 0 else designPx.roundToInt().coerceAtLeast(1)
    val dp = with(LocalDensity.current) { pxInt.toFloat().toDp() }
    // 绝对上限：AutoSize 会把 LocalConfiguration.screenWidthDp 改写成设计基准
    // 1280dp，再拿它当「短边」等于没有钳制。改用与设备、朝向完全无关的硬上限，
    // 任何单一圆形/按钮尺寸都不会被撑到整屏宽。
    return minOf(dp, PLAYER_DIM_MAX_DP)
}

@Composable
internal fun playerTextSize(@DimenRes id: Int): TextUnit {
    val res = LocalContext.current.resources
    val raw = rawMm(res, id)
    if (raw == null) return with(LocalDensity.current) { 14f.toSp() }
    val designPx = raw * playerMmScale()
    val safePx = if (designPx.isFinite()) designPx.coerceAtLeast(0f) else 0f
    val sp = with(LocalDensity.current) { safePx.toSp() }
    return if (sp.value > PLAYER_TEXT_MAX_SP) PLAYER_TEXT_MAX_SP.sp else sp
}

@Composable
internal fun playerEdgePadding(): Dp =
    if (LocalConfiguration.current.screenWidthDp >= 600) 48.dp else 16.dp

/** 面板宽度：屏幕宽度比例 + 绝对上限，绕过 mm 缩放且不受 AutoSize 污染。 */
@Composable
internal fun playerPanelWidth(fraction: Float = 0.88f): Dp =
    minOf((LocalConfiguration.current.screenWidthDp * fraction).dp, PANEL_MAX_WIDTH_DP)

/** 面板高度：屏幕高度比例 + 绝对上限，横竖屏都稳定。 */
@Composable
internal fun playerPanelHeight(fraction: Float = 0.72f): Dp =
    minOf((LocalConfiguration.current.screenHeightDp * fraction).dp, PANEL_MAX_HEIGHT_DP)

@Composable
internal fun PlayerMenuButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    textColor: Color = Color.White,
    @DimenRes textSizeId: Int = R.dimen.ts_20,
) {
    var pressed by remember { mutableStateOf(false) }
    val buttonModifier = modifier
        .pointerInput(onClick, onLongClick) {
            detectTapGestures(
                onPress = {
                    pressed = true
                    tryAwaitRelease()
                    pressed = false
                },
                onTap = { onClick() },
                onLongPress = onLongClick?.let { cb -> { cb() } },
            )
        }
        .background(
            if (pressed) Color.White.copy(alpha = 0.16f) else Color.Transparent,
            RoundedCornerShape(playerDim(R.dimen.vs_5)),
        )
        .padding(horizontal = playerDim(R.dimen.vs_10), vertical = playerDim(R.dimen.vs_5))
    Text(
        text = text,
        color = textColor,
        fontSize = playerTextSize(textSizeId),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        fontWeight = if (pressed) FontWeight.Bold else FontWeight.Medium,
        modifier = buttonModifier,
    )
}

internal const val ICON_TO_BOX_RATIO = 0.55f

private const val PILL_MAX_ICONS = 8

@Composable
internal fun playerIconBox(availableWidth: Dp): Dp {
    val gap = playerDim(R.dimen.vs_8)
    return minOf(
        playerDim(R.dimen.vs_70),
        (availableWidth - gap * (PILL_MAX_ICONS + 1)) / PILL_MAX_ICONS,
    ).coerceAtLeast(1.dp)
}
