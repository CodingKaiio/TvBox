package com.quick.tvbox.ui.compose.theme

import android.os.Environment
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.BuildConfig
import com.quick.tvbox.R
import com.quick.tvbox.api.ApiConfig
import com.quick.tvbox.event.AppEvent
import com.quick.tvbox.event.AppEventBus
import com.quick.tvbox.ui.compose.image.TvBoxCoilLoader
import com.quick.tvbox.util.HawkConfig
import java.io.File
import kotlin.math.min

@Immutable
data class TvBoxThemePalette(
    val index: Int,
    val name: String,
    val primary: Color,
    val primary80: Color,
    val primary50: Color,
    val primary30: Color,
    val darkSurface: Color,
    val onPrimary: Color
)

val TvBoxPalettes: List<TvBoxThemePalette> = listOf(
    // 0: 奈飞 Netfx
    TvBoxThemePalette(
        index = 0,
        name = "奈飞红",
        primary = Color(0xFFD81F26),
        primary80 = Color(0xCCD81F26),
        primary50 = Color(0x80D81F26),
        primary30 = Color(0x4DD81F26),
        darkSurface = Color(0xB38C1418),
        onPrimary = Color.White
    ),
    // 1: 哆啦 Dorae
    TvBoxThemePalette(
        index = 1,
        name = "哆啦蓝",
        primary = Color(0xFF18A2E7),
        primary80 = Color(0xCC18A2E7),
        primary50 = Color(0x8018A2E7),
        primary30 = Color(0x4D18A2E7),
        darkSurface = Color(0xB3106D9C),
        onPrimary = Color.White
    ),
    // 2: 百事 Pepsi
    TvBoxThemePalette(
        index = 2,
        name = "百事蓝",
        primary = Color(0xFF1A6FD1),
        primary80 = Color(0xCC004B93),
        primary50 = Color(0x80004B93),
        primary30 = Color(0x4D004B93),
        darkSurface = Color(0xB3002547),
        onPrimary = Color.White
    ),
    // 3: 鸣人 Naruto
    TvBoxThemePalette(
        index = 3,
        name = "鸣人橙",
        primary = Color(0xFFFF7439),
        primary80 = Color(0xCCFF7439),
        primary50 = Color(0x80FF7439),
        primary30 = Color(0x4DFF7439),
        darkSurface = Color(0xB3B35127),
        onPrimary = Color.White
    ),
    // 4: 小黄 Minion
    TvBoxThemePalette(
        index = 4,
        name = "小黄人",
        primary = Color(0xFFFFD55E),
        primary80 = Color(0xCCFFD55E),
        primary50 = Color(0x80FFD55E),
        primary30 = Color(0x4DFFD55E),
        darkSurface = Color(0xB3B39542),
        onPrimary = Color(0xFF1A1A1A)
    ),
    // 5: 八神 Yagami
    TvBoxThemePalette(
        index = 5,
        name = "八神紫红",
        primary = Color(0xFFFF2F70),
        primary80 = Color(0xCCFF2F70),
        primary50 = Color(0x80FF2F70),
        primary30 = Color(0x4DFF2F70),
        darkSurface = Color(0xB3B3204E),
        onPrimary = Color.White
    ),
    // 6: 樱花 Sakura
    TvBoxThemePalette(
        index = 6,
        name = "樱花粉",
        primary = Color(0xFFFD9BDB),
        primary80 = Color(0xCCFD9BDB),
        primary50 = Color(0x80FD9BDB),
        primary30 = Color(0x4DFD9BDB),
        darkSurface = Color(0xB3B06B98),
        onPrimary = Color(0xFF1A1A1A)
    )
)

val LocalTvBoxPalette = staticCompositionLocalOf { TvBoxPalettes[0] }
val LocalIsMobile = staticCompositionLocalOf { BuildConfig.IS_MOBILE }
val LocalLowMemoryMode = compositionLocalOf { false }
internal val LocalSetLowMemoryMode = staticCompositionLocalOf<(Boolean) -> Unit> { {} }

@Composable
fun TvBoxTheme(
    content: @Composable () -> Unit
) {
    var themeIdx by remember {
        mutableIntStateOf(Hawk.get(HawkConfig.THEME_SELECT, 0).coerceIn(0, TvBoxPalettes.lastIndex))
    }
    var wallpaperTick by remember { mutableLongStateOf(0L) }
    var lowMemoryMode by remember {
        mutableStateOf(!BuildConfig.IS_MOBILE && Hawk.get(HawkConfig.TV_LOW_MEMORY_MODE, false))
    }

    LaunchedEffect(Unit) {
        AppEventBus.events.collect { event ->
            when (event) {
                is AppEvent.ThemeChanged -> {
                    themeIdx = event.themeIndex.coerceIn(0, TvBoxPalettes.lastIndex)
                }
                is AppEvent.WallpaperChanged -> {
                    wallpaperTick = event.timestamp
                }
                else -> {}
            }
        }
    }

    val palette = TvBoxPalettes[themeIdx]

    val customFontFamily = remember {
        try {
            val fontFile = File(Environment.getExternalStorageDirectory(), "tvbox.ttf")
            if (fontFile.exists() && fontFile.canRead()) {
                FontFamily(Font(fontFile))
            } else {
                FontFamily.Default
            }
        } catch (_: Throwable) {
            FontFamily.Default
        }
    }

    val typography = remember(customFontFamily) {
        Typography(
            headlineLarge = TextStyle(fontFamily = customFontFamily, fontSize = 28.sp, fontWeight = FontWeight.Bold),
            headlineMedium = TextStyle(fontFamily = customFontFamily, fontSize = 22.sp, fontWeight = FontWeight.Bold),
            titleLarge = TextStyle(fontFamily = customFontFamily, fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
            titleMedium = TextStyle(fontFamily = customFontFamily, fontSize = 16.sp, fontWeight = FontWeight.Medium),
            bodyLarge = TextStyle(fontFamily = customFontFamily, fontSize = 15.sp),
            bodyMedium = TextStyle(fontFamily = customFontFamily, fontSize = 14.sp),
            labelMedium = TextStyle(fontFamily = customFontFamily, fontSize = 12.sp)
        )
    }

    val colorScheme = remember(palette) {
        darkColorScheme(
            primary = palette.primary,
            onPrimary = palette.onPrimary,
            primaryContainer = palette.darkSurface,
            onPrimaryContainer = Color.White,
            secondary = palette.primary80,
            background = Color(0xFF10121A),
            surface = Color(0xFF1A1D29),
            surfaceVariant = Color(0xFF262A3B),
            onBackground = Color.White,
            onSurface = Color.White,
            onSurfaceVariant = Color(0xCCFFFFFF)
        )
    }

    // 自适应 1280x720 基准缩放（替代 AndroidAutoSize，同时兼顾 720P/1080P/4K 电视与手机横屏）
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val baseDensity = LocalDensity.current
        val widthPx = constraints.maxWidth.toFloat()
        val heightPx = constraints.maxHeight.toFloat()
        val adaptiveDensity = remember(widthPx, heightPx, baseDensity.density, baseDensity.fontScale) {
            if (BuildConfig.IS_MOBILE) {
                // 手机竖屏版使用设备原生触屏像素密度，保证 48dp 标准触控热区与清晰排版
                Density(
                    density = baseDensity.density,
                    fontScale = baseDensity.fontScale.coerceIn(0.9f, 1.12f)
                )
            } else if (widthPx > 0f && heightPx > 0f) {
                val targetDensity = min(widthPx / 960f, heightPx / 540f).coerceIn(1.0f, 4.5f)
                Density(density = targetDensity, fontScale = 1.0f)
            } else {
                baseDensity
            }
        }

        CompositionLocalProvider(
            LocalDensity provides adaptiveDensity,
            LocalTvBoxPalette provides palette,
            LocalIsMobile provides BuildConfig.IS_MOBILE,
            LocalLowMemoryMode provides lowMemoryMode,
            LocalSetLowMemoryMode provides { lowMemoryMode = !BuildConfig.IS_MOBILE && it }
        ) {
            MaterialTheme(
                colorScheme = colorScheme,
                typography = typography
            ) {
                // 只移除壁纸层，切换时保持导航、当前设置项和遥控器焦点的组合位置。
                Box(Modifier.fillMaxSize().background(Color(0xFF0F1118))) {
                    if (!lowMemoryMode) TvBoxWallpaper(wallpaperTick)
                    content()
                }
            }
        }
    }
}

@Composable
private fun TvBoxWallpaper(wallpaperTick: Long) {
    val context = LocalContext.current
    val localWpFile = remember(wallpaperTick) {
        File(context.filesDir, "wp").takeIf { it.exists() && it.length() > 0 }
    }
    val remoteWp = remember(wallpaperTick) {
        ApiConfig.get().wallpaper.orEmpty().trim()
    }

    Box(Modifier.fillMaxSize()) {
        if (localWpFile != null) {
            AsyncImage(
                model = localWpFile,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else if (remoteWp.isNotEmpty()) {
            AsyncImage(
                model = TvBoxCoilLoader.wrapModel(remoteWp),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                error = painterResource(id = R.drawable.app_bg),
                placeholder = painterResource(id = R.drawable.app_bg),
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Image(
                painter = painterResource(id = R.drawable.app_bg),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        // 半透明暗色渐变遮罩，保证任何壁纸下海报、焦点框与文字均清晰可读
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xB80D0F17),
                            Color(0xCC0D0F17),
                            Color(0xE00D0F17)
                        )
                    )
                )
        )
    }
}
