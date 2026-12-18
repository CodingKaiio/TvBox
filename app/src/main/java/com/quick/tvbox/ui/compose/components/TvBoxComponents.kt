package com.quick.tvbox.ui.compose.components

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import coil3.compose.AsyncImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.quick.tvbox.ui.compose.image.TvBoxCoilLoader
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.ui.compose.theme.LocalTvBoxPalette

private val RATING_NOTE_REGEX = Regex("^\\d(\\.\\d)?分?$")

/**
 * 兼顾电视遥控器（D-Pad 焦点悬浮置顶放大 + 极光高亮白框）与手机触屏（无粘滞点击 + 长按）的通用可聚焦容器。
 * 使用 graphicsLayer + zIndex 执行 GPU 缩放，焦点态卡片自动悬浮于相邻元素之上且绝不触发父布局重排。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvFocusableSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    focusScale: Float = 1.05f,
    focusBorderWidth: Dp = 2.dp,
    shape: Shape = RoundedCornerShape(10.dp),
    defaultBg: Color = Color(0x26FFFFFF),
    selectedBg: Color? = null,
    focusedBg: Color? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable BoxScope.(isFocused: Boolean) -> Unit
) {
    val palette = LocalTvBoxPalette.current
    var isFocused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (isFocused && enabled) focusScale else 1.0f,
        animationSpec = tween(durationMillis = 130),
        label = "tvFocusScale"
    )
    val interactionSource = remember { MutableInteractionSource() }

    val bg = when {
        !enabled -> Color(0x14FFFFFF)
        isFocused -> focusedBg ?: palette.primary
        selected -> selectedBg ?: palette.primary30
        else -> defaultBg
    }
    val borderColor = when {
        isFocused && enabled -> Color.White
        selected -> palette.primary
        else -> Color(0x1AFFFFFF)
    }
    val borderWidth = when {
        isFocused && enabled -> focusBorderWidth
        focusBorderWidth == 0.dp -> 0.dp
        selected -> 1.2.dp
        else -> 0.8.dp
    }

    Box(
        modifier = modifier
            .zIndex(if (isFocused) 1f else 0f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .onFocusChanged { state ->
                isFocused = state.isFocused
            }
            .onKeyEvent { keyEvent ->
                if (enabled && onLongClick != null && keyEvent.type == KeyEventType.KeyDown &&
                    keyEvent.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_MENU
                ) {
                    onLongClick()
                    true
                } else {
                    false
                }
            }
            .clip(shape)
            .background(bg, shape)
            .then(if (borderWidth > 0.dp) Modifier.border(borderWidth, borderColor, shape) else Modifier)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = if (LocalIsMobile.current) LocalIndication.current else null,
                enabled = enabled,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(contentPadding)
    ) {
        content(isFocused)
    }
}

/**
 * 极光/腾讯视频风格通用操作按钮：
 * - isPrimaryHero = true 时呈现详情页主视觉焦点大按钮（如「全屏播放 / 立即播放」）；
 * - 普通按钮采用半透明磨砂胶囊造型，获焦时平滑放大并亮起主题色与高对比白边。
 */
@Composable
fun TvActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    compact: Boolean = false,
    isPrimaryHero: Boolean = false
) {
    val palette = LocalTvBoxPalette.current
    val shape = when {
        isPrimaryHero -> RoundedCornerShape(22.dp)
        compact -> RoundedCornerShape(18.dp)
        else -> RoundedCornerShape(20.dp)
    }
    val hPad = when {
        compact && LocalIsMobile.current -> 10.dp
        isPrimaryHero -> 22.dp
        compact -> 14.dp
        else -> 18.dp
    }
    val vPad = when {
        isPrimaryHero -> 10.dp
        compact -> 7.dp
        else -> 9.dp
    }
    TvFocusableSurface(
        onClick = onClick,
        selected = selected || isPrimaryHero,
        enabled = enabled,
        focusScale = if (isPrimaryHero) 1.07f else 1.05f,
        focusBorderWidth = 2.dp,
        shape = shape,
        defaultBg = if (isPrimaryHero) palette.primary else Color(0x24FFFFFF),
        selectedBg = if (isPrimaryHero) palette.primary else palette.primary50,
        focusedBg = palette.primary,
        contentPadding = PaddingValues(horizontal = hPad, vertical = vPad),
        modifier = modifier
    ) { isFocused ->
        val contentColor = when {
            !enabled -> Color(0x66FFFFFF)
            isFocused || isPrimaryHero -> palette.onPrimary
            else -> Color.White
        }
        Row(
            modifier = Modifier.align(Alignment.Center),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(if (isPrimaryHero) 19.dp else if (compact) 15.dp else 17.dp)
                )
                Spacer(modifier = Modifier.width(if (compact) 5.dp else 6.dp))
            }
            Text(
                text = text,
                color = contentColor,
                fontSize = if (isPrimaryHero) 15.sp else if (compact) 13.sp else 14.sp,
                fontWeight = if (isPrimaryHero || isFocused || selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * 云视听极光 / 腾讯视频 TV 顶部大字频道导航标签（如：精选、电视剧、电影、综艺、动漫）：
 * - 未获焦时无厚重底框，采用大字号 + 底部发光主题色短横条指示当前频道；
 * - 遥控器获焦时高亮胶囊背景 + 微放大，3 米客厅视距一目了然。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvChannelTab(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    hasDropdownHint: Boolean = false
) {
    val palette = LocalTvBoxPalette.current
    val isMobile = LocalIsMobile.current
    var isFocused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.08f else 1.0f,
        animationSpec = tween(durationMillis = 130),
        label = "channelTabScale"
    )
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .zIndex(if (isFocused) 1f else 0f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .onFocusChanged { isFocused = it.isFocused }
            .clip(RoundedCornerShape(20.dp))
            .background(
                when {
                    isFocused -> palette.primary
                    else -> Color.Transparent
                },
                RoundedCornerShape(20.dp)
            )
            .then(
                if (isFocused) Modifier.border(2.dp, Color.White, RoundedCornerShape(20.dp))
                else Modifier
            )
            .combinedClickable(
                interactionSource = interactionSource,
                indication = if (isMobile) LocalIndication.current else null,
                onClick = onClick
            )
            .padding(
                horizontal = if (isMobile) 12.dp else 16.dp,
                vertical = if (isMobile) 5.dp else 6.dp
            )
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val labelText = if (hasDropdownHint && selected) "$text ▾" else text
            Text(
                text = labelText,
                color = when {
                    isFocused -> palette.onPrimary
                    selected -> Color.White
                    else -> Color(0xB3FFFFFF)
                },
                fontSize = when {
                    isMobile -> if (selected) 16.sp else 14.sp
                    selected || isFocused -> 18.sp
                    else -> 16.sp
                },
                fontWeight = if (selected || isFocused) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1
            )
            Spacer(modifier = Modifier.height(3.dp))
            Box(
                modifier = Modifier
                    .width(if (selected && !isFocused) 20.dp else 0.dp)
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (selected && !isFocused) palette.primary else Color.Transparent)
            )
        }
    }
}

@Composable
fun TvFilterChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalTvBoxPalette.current
    TvFocusableSurface(
        onClick = onClick,
        selected = selected,
        focusScale = 1.05f,
        shape = RoundedCornerShape(16.dp),
        defaultBg = Color(0x1FFFFFFF),
        selectedBg = palette.primary30,
        focusedBg = palette.primary,
        contentPadding = PaddingValues(horizontal = if (LocalIsMobile.current) 10.dp else 14.dp, vertical = 6.dp),
        modifier = modifier
    ) { isFocused ->
        val fg = when {
            isFocused -> palette.onPrimary
            selected -> Color.White
            else -> Color(0xCCFFFFFF)
        }
        Text(
            text = text,
            color = fg,
            fontSize = 13.sp,
            fontWeight = if (selected || isFocused) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.Center)
        )
    }
}

/**
 * 极光 TV / 腾讯视频风格影视海报卡片：
 * - 海报本体采用圆角 12dp + 获焦高光白框描边，底部片名独立左对齐展示（不再整块染红，清晰耐看）；
 * - 自动识别豆瓣评分（如 8.9）在右上角渲染腾讯视频同款琥珀金斜体评分角标，普通更新集数（如 更新至18集）在右下角渐变阴影内清晰展示。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaPosterCard(
    title: String,
    picUrl: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    note: String? = null,
    sourceBadge: String? = null,
    subtitle: String? = null,
    deleteMode: Boolean = false,
    onLongClick: (() -> Unit)? = null
) {
    val palette = LocalTvBoxPalette.current
    val isMobile = LocalIsMobile.current
    var isFocused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.06f else 1.0f,
        animationSpec = tween(durationMillis = 135),
        label = "posterFocusScale"
    )
    val interactionSource = remember { MutableInteractionSource() }
    val cleanNote = note?.trim().orEmpty()
    val isRatingScore = remember(cleanNote) {
        cleanNote.isNotEmpty() && RATING_NOTE_REGEX.matches(cleanNote)
    }

    Column(
        modifier = modifier
            .zIndex(if (isFocused) 1f else 0f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .onFocusChanged { isFocused = it.isFocused }
            .onKeyEvent { keyEvent ->
                if (onLongClick != null && keyEvent.type == KeyEventType.KeyDown &&
                    keyEvent.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_MENU
                ) {
                    onLongClick()
                    true
                } else {
                    false
                }
            }
            .combinedClickable(
                interactionSource = interactionSource,
                indication = if (isMobile) LocalIndication.current else null,
                onClick = onClick,
                onLongClick = onLongClick
            )
    ) {
        val posterShape = RoundedCornerShape(if (isMobile) 9.dp else 11.dp)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.715f)
                .clip(posterShape)
                .background(Color(0xFF171A26), posterShape)
                .then(
                    if (isFocused) {
                        Modifier.border(2.5.dp, Color.White, posterShape)
                    } else {
                        Modifier.border(0.8.dp, Color(0x1FFFFFFF), posterShape)
                    }
                )
        ) {
            Icon(
                imageVector = Icons.Default.Movie,
                contentDescription = null,
                tint = Color(0x28FFFFFF),
                modifier = Modifier.size(34.dp)
            )
            AsyncImage(
                model = TvBoxCoilLoader.wrapModel(picUrl),
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )

            // 左上角站点来源胶囊角标
            if (!sourceBadge.isNullOrBlank()) {
                Text(
                    text = sourceBadge,
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 6.dp, top = 6.dp, end = if (isRatingScore) 48.dp else 6.dp)
                        .widthIn(max = 98.dp)
                        .background(palette.primary.copy(alpha = 0.88f), RoundedCornerShape(5.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }

            // 右上角：琥珀金评分角标（如 8.9）
            if (isRatingScore) {
                Text(
                    text = cleanNote,
                    color = Color(0xFFFFCA28),
                    fontSize = if (isMobile) 11.sp else 12.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontStyle = FontStyle.Italic,
                    maxLines = 1,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .background(Color(0xBF0E1018), RoundedCornerShape(5.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            } else if (cleanNote.isNotEmpty()) {
                // 底部渐变阴影 + 右下角更新集数/画质备注（如 更新至24集 / HD）
                Box(
                    contentAlignment = Alignment.BottomEnd,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(34.dp)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color(0xE6080A10))
                            )
                        )
                        .padding(horizontal = 7.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = cleanNote,
                        color = Color(0xF2FFFFFF),
                        fontSize = if (isMobile) 10.5.sp else 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.End
                    )
                }
            }

            // 删除模式半透明遮罩
            if (deleteMode) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xB3000000))
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "删除",
                        tint = Color(0xFFFF5252),
                        modifier = Modifier.size(36.dp)
                    )
                }
            }
        }

        // 海报下方片名与副标题（参考云视听极光与腾讯视频：左对齐、留白通透、获焦提亮不糊底）
        Spacer(modifier = Modifier.height(if (isMobile) 5.dp else 7.dp))
        Text(
            text = title,
            color = if (isFocused) Color.White else Color(0xEBFFFFFF),
            fontSize = if (isMobile) 13.sp else 14.sp,
            fontWeight = if (isFocused) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp)
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = if (isFocused) Color(0xCCFFFFFF) else Color(0x8CFFFFFF),
                fontSize = if (isMobile) 11.sp else 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp)
            )
        }
    }
}

/**
 * 双模通用弹窗容器（同时兼容电视遥控器返回键/焦点与手机触屏点击关闭）
 */
@Composable
fun TvAdaptiveDialog(
    title: String,
    onDismiss: () -> Unit,
    width: Dp = 540.dp,
    dismissLabel: String = "关闭",
    playerPanel: Boolean = false,
    content: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val immersive = playerPanel && LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = !immersive)
    ) {
        // 使用弹窗实际可用空间（含 TV 自定义密度、分屏、软键盘），而不是系统屏幕 dp。
        CompositionLocalProvider(LocalDensity provides density) {
            if (playerPanel) {
                // 选集时保留正常亮度的视频；窗口仍负责拦截外部点击、返回和 TV 焦点。
                val window = (LocalView.current.parent as? DialogWindowProvider)?.window
                SideEffect {
                    window?.setDimAmount(0f)
                    if (immersive && window != null) {
                        WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
                    }
                }
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val bottom = maxHeight > maxWidth
                    val panelWidth = if (bottom) maxWidth else minOf(width, (maxWidth * .46f).coerceAtLeast(276.dp), maxWidth)
                    val panelHeight = if (bottom) maxOf(maxHeight * .5f, maxHeight - maxWidth * 9 / 16) else maxHeight
                    val outside = if (bottom) Modifier.fillMaxWidth().height(maxHeight - panelHeight)
                        else Modifier.fillMaxHeight().width(maxWidth - panelWidth)
                    Box(outside.pointerInput(onDismiss) { detectTapGestures { onDismiss() } })
                    val shape = if (bottom) RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
                        else RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp)
                    DialogPanel(title, onDismiss, panelWidth, dismissLabel, content,
                        Modifier.align(Alignment.BottomEnd).height(panelHeight).background(Color(0xFF161924), shape))
                }
            } else {
                BoxWithConstraints(modifier = Modifier.padding(12.dp)) {
                    DialogPanel(title, onDismiss, minOf(width, maxWidth), dismissLabel, content)
                }
            }
        }
    }
}

@Composable
private fun DialogPanel(
    title: String, onDismiss: () -> Unit, effectiveWidth: Dp, dismissLabel: String, content: @Composable () -> Unit,
    panel: Modifier? = null
) {
    val shape = RoundedCornerShape(18.dp)
    val container = panel ?: Modifier.clip(shape).background(Color(0xF7161924)).border(1.dp, Color(0x2EFFFFFF), shape)
    Column(
        modifier = container
            .width(effectiveWidth)
            .padding(if (panel != null) 12.dp else if (effectiveWidth < 420.dp) 15.dp else 22.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = title,
                color = Color.White,
                fontSize = if (effectiveWidth < 420.dp) 16.sp else 18.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            )
            TvActionButton(
                text = dismissLabel,
                icon = Icons.Default.Close,
                compact = true,
                onClick = onDismiss
            )
        }
        Spacer(modifier = Modifier.height(if (panel != null) 6.dp else 14.dp))
        content()
    }
}

/**
 * 纯 Compose ZXing 二维码图片组件（用于远程推送、设置页扫码、搜索页扫码输入）
 */
@Composable
fun QrCodeImage(
    content: String,
    modifier: Modifier = Modifier,
    sizePx: Int = 320
) {
    val qrBitmap: ImageBitmap? = remember(content, sizePx) {
        if (content.isBlank()) null
        else try {
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.MARGIN to 1
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val pixels = IntArray(sizePx * sizePx)
            for (y in 0 until sizePx) {
                val offset = y * sizePx
                for (x in 0 until sizePx) {
                    pixels[offset + x] = if (matrix.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                }
            }
            Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565).apply {
                setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
            }.asImageBitmap()
        } catch (_: Throwable) {
            null
        }
    }

    if (qrBitmap != null) {
        Image(
            bitmap = qrBitmap,
            contentDescription = content,
            modifier = modifier
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White)
                .padding(6.dp)
        )
    }
}
