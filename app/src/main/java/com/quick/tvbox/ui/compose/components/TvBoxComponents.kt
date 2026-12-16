package com.quick.tvbox.ui.compose.components

import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.quick.tvbox.R
import com.quick.tvbox.ui.compose.image.TvBoxCoilLoader
import com.quick.tvbox.ui.compose.theme.LocalTvBoxPalette

/**
 * 兼顾电视遥控器（D-Pad 焦点缩放 + 高亮描边）与手机触屏（无粘滞点击 + 长按）的通用可聚焦容器。
 * 使用 graphicsLayer 执行 GPU 缩放，绝不触发父布局 Measure/Layout，保障低配电视盒子 60fps 流畅滚动。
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
    defaultBg: Color = Color(0x33FFFFFF),
    selectedBg: Color? = null,
    focusedBg: Color? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable BoxScope.(isFocused: Boolean) -> Unit
) {
    val palette = LocalTvBoxPalette.current
    var isFocused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (isFocused && enabled) focusScale else 1.0f,
        animationSpec = tween(durationMillis = 120),
        label = "tvFocusScale"
    )
    val interactionSource = remember { MutableInteractionSource() }

    val bg = when {
        !enabled -> Color(0x1AFFFFFF)
        isFocused -> focusedBg ?: palette.primary
        selected -> selectedBg ?: palette.primary50
        else -> defaultBg
    }
    val borderColor = when {
        isFocused && enabled -> Color.White
        selected -> palette.primary
        else -> Color(0x22FFFFFF)
    }
    val borderWidth = if (isFocused && enabled) focusBorderWidth else if (focusBorderWidth == 0.dp) 0.dp else 1.dp

    Box(
        modifier = modifier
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
            .border(borderWidth, borderColor, shape)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .focusable(enabled = enabled, interactionSource = interactionSource)
            .padding(contentPadding)
    ) {
        content(isFocused)
    }
}

@Composable
fun TvActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    compact: Boolean = false
) {
    val palette = LocalTvBoxPalette.current
    TvFocusableSurface(
        onClick = onClick,
        selected = selected,
        enabled = enabled,
        shape = RoundedCornerShape(if (compact) 8.dp else 10.dp),
        defaultBg = Color(0x2BFFFFFF),
        selectedBg = palette.primary80,
        focusedBg = palette.primary,
        contentPadding = PaddingValues(
            horizontal = if (compact) 12.dp else 16.dp,
            vertical = if (compact) 7.dp else 10.dp
        ),
        modifier = modifier
    ) { isFocused ->
        val contentColor = when {
            !enabled -> Color(0x66FFFFFF)
            isFocused -> palette.onPrimary
            else -> Color.White
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = text,
                    tint = contentColor,
                    modifier = Modifier.size(if (compact) 16.dp else 18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = text,
                color = contentColor,
                fontSize = if (compact) 13.sp else 14.sp,
                fontWeight = if (isFocused || selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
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
        focusScale = 1.06f,
        shape = RoundedCornerShape(16.dp),
        defaultBg = Color(0x22FFFFFF),
        selectedBg = palette.primary,
        focusedBg = palette.primary,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        modifier = modifier
    ) { isFocused ->
        val fg = if (isFocused || selected) palette.onPrimary else Color(0xDDFFFFFF)
        Text(
            text = text,
            color = fg,
            fontSize = 13.sp,
            fontWeight = if (selected || isFocused) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1
        )
    }
}

/**
 * 影视海报卡片（兼顾遥控器焦点放大、备注角标、站点来源角标、历史/收藏删除遮罩与 Coil 显存限流解码）
 */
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
    TvFocusableSurface(
        onClick = onClick,
        onLongClick = onLongClick,
        focusScale = 1.06f,
        shape = RoundedCornerShape(10.dp),
        defaultBg = Color(0xFF1B1E2B),
        focusedBg = Color(0xFF25293A),
        modifier = modifier
    ) { isFocused ->
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.72f)
                    .background(Color(0xFF141620))
            ) {
                Icon(
                    imageVector = Icons.Default.Movie,
                    contentDescription = null,
                    tint = Color(0x33FFFFFF),
                    modifier = Modifier.size(36.dp)
                )
                AsyncImage(
                    model = TvBoxCoilLoader.wrapModel(picUrl),
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )

                // 左上角数据源标签
                if (!sourceBadge.isNullOrBlank()) {
                    Text(
                        text = sourceBadge,
                        color = Color.White,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp)
                            .widthIn(max = 96.dp)
                            .background(palette.primary80, RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }

                // 右上角/底部更新备注或豆瓣评分
                if (!note.isNullOrBlank()) {
                    Text(
                        text = note,
                        color = Color.White,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, Color(0xD9000000))
                                )
                            )
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        textAlign = TextAlign.End
                    )
                }

                // 删除模式覆盖层
                if (deleteMode) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xAA000000))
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

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (isFocused) palette.primary else Color(0xFF1B1E2B))
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text(
                    text = title,
                    color = if (isFocused) palette.onPrimary else Color.White,
                    fontSize = 13.sp,
                    fontWeight = if (isFocused) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        color = if (isFocused) palette.onPrimary.copy(alpha = 0.85f) else Color(0x99FFFFFF),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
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
    content: @Composable () -> Unit
) {
    val config = LocalConfiguration.current
    val maxDialogWidth = (config.screenWidthDp - 24).coerceAtLeast(280).dp
    val maxDialogHeight = (config.screenHeightDp - 48).coerceAtLeast(260).dp
    val effectiveWidth = if (width > maxDialogWidth) maxDialogWidth else width

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .width(effectiveWidth)
                .heightIn(max = maxDialogHeight)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xF51A1D29))
                .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(16.dp))
                .padding(if (effectiveWidth < 420.dp) 14.dp else 20.dp)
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
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                TvActionButton(
                    text = "关闭",
                    icon = Icons.Default.Close,
                    compact = true,
                    onClick = onDismiss
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            content()
        }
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
