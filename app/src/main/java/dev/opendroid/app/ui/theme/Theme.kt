package dev.opendroid.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.sp

/**
 * OpenCode v2 ("OC-2") design tokens, ported from upstream:
 *  - `packages/desktop/apps/desktop/assets/theme.json` (copied to assets/theme.json)
 *    resolved in `packages/desktop/crates/opencode-ui/src/palette.rs`
 *  - `packages/ui/src/styles/theme.css` for the released Electron/Solid desktop.
 *
 * Numbers in comments are the upstream token names (grey/blue/... ramps).
 * Radius: CLI-tight — row 4dp, panel 6dp, sheet 8dp (theme.json `numbers`
 * xs2/sm4/md6/lg8/xl10, pulled one step tighter for the square-ish TUI feel).
 */
object Oc {
    // Primitive ramps (theme.json "palette")
    val Grey50 = Color(0xFFFFFFFF)
    val Grey100 = Color(0xFFFAFAFA)
    val Grey200 = Color(0xFFF2F2F2)
    val Grey300 = Color(0xFFEEEEEE)
    val Grey400 = Color(0xFFDBDBDB)
    val Grey500 = Color(0xFFAEAEAE)
    val Grey600 = Color(0xFF808080)
    val Grey700 = Color(0xFF5C5C5C)
    val Grey800 = Color(0xFF3A3A3A)
    val Grey900 = Color(0xFF2E2E2E)
    val Grey1000 = Color(0xFF242424)
    val Grey1100 = Color(0xFF161616)
    val Grey1200 = Color(0xFF080808)

    val Blue300 = Color(0xFFC3D4FD)
    val Blue400 = Color(0xFFA2BCFF)
    val Blue500 = Color(0xFF7698FD)
    val Blue600 = Color(0xFF3B5CF6)
    val Blue800 = Color(0xFF3250DF)

    val Green500 = Color(0xFF6BD586)
    val Green800 = Color(0xFF198B43)
    val Yellow300 = Color(0xFFF7E5B5)
    val Yellow500 = Color(0xFFF2CF76)
    val Yellow800 = Color(0xFFCB9F34)
    val Red500 = Color(0xFFF17471)
    val Red800 = Color(0xFFB82D35)
    val Pink400 = Color(0xFFF799C6)
    val Pink800 = Color(0xFFC83D8B)
    val Purple400 = Color(0xFF9E99F7)
    val Purple700 = Color(0xFF623BE2)

    /** Upstream brand surface: lime in light, peach in dark (theme.css). */
    val BrandLight = Color(0xFFDCDE8D)
    val BrandDark = Color(0xFFFAB283)
}

/** Semantic extras that Material 3 colour schemes have no slot for. */
data class OcPalette(
    val bgBase: Color,
    val bgDeep: Color,
    val layer1: Color,
    val layer2: Color,
    val layer3: Color,
    val textBase: Color,
    val textMuted: Color,
    val textFaint: Color,
    val accent: Color,
    val border: Color,
    /** Stronger 1dp panel edge (composer box, docked strips). Additive. */
    val borderStrong: Color = Color(0x38FFFFFF),
    /** Dimmed accent wash for assistant bars/tints. Additive. */
    val accentDim: Color = Color(0x3D7698FD),
    val success: Color,
    val warning: Color,
    val danger: Color,
    val info: Color,
    val brand: Color,
    val codeBg: Color,
    val diffAddBg: Color,
    val diffAddText: Color,
    val diffDelBg: Color,
    val diffDelText: Color,
    val agentBuild: Color,
    val agentPlan: Color,
    val agentExplore: Color,
    val agentGeneral: Color,
)

val DarkPalette = OcPalette(
    bgBase = Oc.Grey1100,          // background-bg-base (dark)
    bgDeep = Oc.Grey1200,          // background-bg-deep
    layer1 = Oc.Grey1000,          // background-bg-layer-01
    layer2 = Oc.Grey900,           // background-bg-layer-02
    layer3 = Oc.Grey800,           // background-bg-layer-03
    textBase = Oc.Grey100,         // text-text-base
    textMuted = Oc.Grey500,        // text-text-muted
    textFaint = Oc.Grey600,        // text-text-faint
    accent = Oc.Blue400,           // text-text-accent (dark)
    border = Color(0x2EFFFFFF),    // border-border-base: alpha-light-18 over bg-base (CLI-visible 1dp edge)
    borderStrong = Color(0x47FFFFFF), // alpha-light-28: composer/dock edge
    accentDim = Color(0x3D7698FD), // Blue500 at 24%: assistant bar / tint
    success = Oc.Green500,         // state-fg-success
    warning = Oc.Yellow500,        // state-fg-warning
    danger = Oc.Red500,            // state-fg-danger
    info = Oc.Blue500,             // state-fg-info
    brand = Oc.BrandDark,
    codeBg = Color(0xFF151515),    // background-stronger
    diffAddBg = Color(0xFF1A2919),
    diffAddText = Color(0xFF9BCD97),
    diffDelBg = Color(0xFF42120B),
    diffDelText = Color(0xFFFC533A),
    agentBuild = Oc.Blue300,       // agent-build-solid (dark)
    agentPlan = Oc.Pink400,        // agent-plan-solid
    agentExplore = Oc.Yellow300,   // agent-explore-solid
    agentGeneral = Oc.Purple400,
)

val LightPalette = OcPalette(
    bgBase = Oc.Grey50,
    bgDeep = Oc.Grey100,
    layer1 = Oc.Grey100,
    layer2 = Oc.Grey200,
    layer3 = Oc.Grey300,
    textBase = Oc.Grey1100,
    textMuted = Oc.Grey700,
    textFaint = Oc.Grey600,
    accent = Oc.Blue600,
    border = Color(0x24000000),    // border-border-base: alpha-dark-14
    borderStrong = Color(0x40000000), // alpha-dark-25: composer/dock edge
    accentDim = Color(0x1A3B5CF6), // Blue600 at 10%
    success = Oc.Green800,
    warning = Oc.Yellow800,
    danger = Oc.Red800,
    info = Color(0xFF3250DF), // blue-800: state-fg-info (light)
    brand = Oc.BrandLight,
    codeBg = Color(0xFFFCFCFC),
    diffAddBg = Color(0xFFE3FAE1),
    diffAddText = Color(0xFF3A8437),
    diffDelBg = Color(0xFFFFEEFEB),
    diffDelText = Color(0xFFED4831),
    agentBuild = Oc.Blue800,
    agentPlan = Oc.Pink800,
    agentExplore = Color(0xFFAC8833), // yellow-900
    agentGeneral = Oc.Purple700,
)

val LocalOcPalette = staticCompositionLocalOf { DarkPalette }

/** CLI-tight radii: xs 2, sm 3, md 4, lg 6, xl 8 (one step under upstream). */
private val OcShapes = Shapes(
    extraSmall = RoundedCornerShape(2.dp),
    small = RoundedCornerShape(3.dp),
    medium = RoundedCornerShape(4.dp),   // radius-row: tool cards, chips
    large = RoundedCornerShape(6.dp),    // radius-panel: sheets, composer
    extraLarge = RoundedCornerShape(8.dp), // sheets/dialogs, still square-ish
)

/**
 * Upstream type scale: sans 14px base / 13 small / 16 large / 20 x-large,
 * line-heights 130–200%, weights 440/530/670. Android touch targets want the
 * body a touch larger, so body is 15sp while labels stay at upstream sizes.
 * System sans stands in for Inter (upstream bundles Inter.ttf).
 */
private val OcTypography = Typography(
    headlineSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.W600, fontSize = 20.sp, lineHeight = 26.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.W600, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.W600, fontSize = 14.sp, lineHeight = 19.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 19.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.W500, fontSize = 14.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.W500, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.W500, fontSize = 11.sp, lineHeight = 14.sp),
)

val MonoStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Normal,
    fontSize = 13.sp,
    lineHeight = 19.sp,
)

/** CLI micro-label: 11sp mono for role/agent/tool/permission labels and composer footer. */
val MicroMonoStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Normal,
    fontSize = 11.sp,
    lineHeight = 14.sp,
    letterSpacing = 0.3.sp,
)

val MutedItalicStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontStyle = FontStyle.Italic,
    fontSize = 13.sp,
    lineHeight = 19.sp,
)

enum class AppThemeMode { System, Light, Dark }

@Composable
fun OpenCodeTheme(
    mode: AppThemeMode = AppThemeMode.System,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        AppThemeMode.System -> isSystemInDarkTheme()
        AppThemeMode.Light -> false
        AppThemeMode.Dark -> true
    }
    val palette = if (dark) DarkPalette else LightPalette
    val scheme = if (dark) {
        darkColorScheme(
            primary = Oc.Blue600,              // background-bg-accent
            onPrimary = Color.White,
            primaryContainer = Oc.Grey800,
            onPrimaryContainer = Oc.Grey100,
            secondary = Oc.Grey400,
            onSecondary = Oc.Grey1100,
            tertiary = Oc.BrandDark,
            onTertiary = Oc.Grey1100,
            background = palette.bgBase,
            onBackground = palette.textBase,
            surface = palette.layer1,
            onSurface = palette.textBase,
            surfaceVariant = palette.layer2,
            onSurfaceVariant = palette.textMuted,
            surfaceDim = palette.bgBase,
            surfaceBright = palette.layer2,
            surfaceContainerLowest = palette.bgDeep,
            surfaceContainerLow = palette.bgBase,
            surfaceContainer = palette.layer1,
            surfaceContainerHigh = palette.layer2,
            surfaceContainerHighest = palette.layer3,
            outline = palette.borderStrong,
            outlineVariant = palette.border,
            error = palette.danger,
            onError = Color.White,
            scrim = Color(0x99000000),
        )
    } else {
        lightColorScheme(
            primary = Oc.Blue600,
            onPrimary = Color.White,
            primaryContainer = Color(0xFFECF3FF), // --surface-interactive-base
            onPrimaryContainer = Oc.Blue800,
            secondary = Oc.Grey600,
            onSecondary = Color.White,
            tertiary = Oc.BrandLight,
            onTertiary = Oc.Grey1100,
            background = palette.bgBase,
            onBackground = palette.textBase,
            surface = palette.layer1,
            onSurface = palette.textBase,
            surfaceVariant = palette.layer2,
            onSurfaceVariant = palette.textMuted,
            surfaceDim = palette.layer1,
            surfaceBright = Color(0xFFFFFFFF),
            surfaceContainerLowest = palette.bgBase,
            surfaceContainerLow = palette.layer1,
            surfaceContainer = palette.layer1,
            surfaceContainerHigh = palette.layer2,
            surfaceContainerHighest = palette.layer3,
            outline = palette.borderStrong,
            outlineVariant = palette.border,
            error = palette.danger,
            onError = Color.White,
            scrim = Color(0x66000000),
        )
    }
    CompositionLocalProvider(LocalOcPalette provides palette) {
        MaterialTheme(colorScheme = scheme, typography = OcTypography, shapes = OcShapes, content = content)
    }
}
