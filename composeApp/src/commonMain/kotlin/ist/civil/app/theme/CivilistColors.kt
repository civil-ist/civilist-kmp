package ist.civil.app.theme

import androidx.compose.ui.graphics.Color
import mobi.giza.compose.ui.theme.ColorFamily

// civil.ist's palette, from the standalone app's ui/theme/Color.kt unchanged: Giza's roles with the
// primary family re-seeded from #2563EB (docs/scripts/civilist-palette.py, docs/civilist-fork.md D9).

// ---------------------------------------------------------------------------
// Extended colour roles: the two pills
// ---------------------------------------------------------------------------
//
// The choice on CreateProfileScreen -- commit to the account, or wipe and leave -- is
// the Matrix pill choice, and the two colours carry that meaning rather than a place in
// the scheme. M3 calls this an extended colour: a brand colour promoted to a full role
// family (`color` / `onColor` / `colorContainer` / `onColorContainer`) so that contrast
// is a property of the family rather than something chosen per call site.
//
// They were `val BluePill = Color(0xFF5D8DD6)` and `val RedPill = Color(230, 32, 32, 191)`,
// paired at the call site with `Color.DarkGray` and `Color.White`. Both pairings were
// below the 4.5:1 floor -- 2.90:1 and, because RedPill carried alpha 0.749 and composited
// over the surface, 3.50:1 -- so this step could not leave the pixels alone. Any correct
// version of these two buttons is a visible change.
//
// **Derivation**, the same rule as the gold palette in the fixed-roles block: maximum
// in-gamut chroma at the source colour's Lab hue, sampled at M3's role tones. BluePill's
// hue is 277.0 and RedPill's is 36.3.
//
//     role              light          dark
//     color             tone 40        tone 80
//     onColor           tone 100       tone 20
//     colorContainer    tone 90        tone 30
//     onColorContainer  tone 10        tone 90
//
// A side effect worth having: at tone 40 the two pills are the same lightness, so they
// read as a matched pair. Before, a saturated red sat beside a soft periwinkle and the
// blue looked like the lesser option -- which is not what the screen is asking.
//
// No medium- or high-contrast variants. The whole surface is two buttons on one screen,
// and the light family's weakest pair is 6.44:1 -- clear of the 4.5:1 floor by more than
// the contrast schemes would need to add. Generating 32 more values for that would be
// out of proportion to what they cover.

internal val bluePillLight = ColorFamily(
    color = Color(0xFF0060AB),           // tone 40
    onColor = Color(0xFFFFFFFF),         // tone 100
    colorContainer = Color(0xFFD7E2FF),  // tone 90
    onColorContainer = Color(0xFF001C39) // tone 10
)

internal val bluePillDark = ColorFamily(
    color = Color(0xFFACC7FF),           // tone 80
    onColor = Color(0xFF00315C),         // tone 20
    colorContainer = Color(0xFF004882),  // tone 30
    onColorContainer = Color(0xFFD7E2FF) // tone 90
)

internal val redPillLight = ColorFamily(
    color = Color(0xFFC00012),
    onColor = Color(0xFFFFFFFF),
    colorContainer = Color(0xFFFFDAD3),
    onColorContainer = Color(0xFF390C00)
)

internal val redPillDark = ColorFamily(
    color = Color(0xFFFFB4A5),
    onColor = Color(0xFF690000),
    colorContainer = Color(0xFF93000B),
    onColorContainer = Color(0xFFFFDAD3)
)

// ---------------------------------------------------------------------------
// The six schemes
// ---------------------------------------------------------------------------
//
// The primary family -- primary, its container and their content, inversePrimary -- is
// civil.ist's blue, written by docs/scripts/civilist-palette.py: maximum in-gamut chroma at
// the brand's Lab hue, 292.8, at M3's role tones, with primaryLight the brand colour itself,
// #2563EB, so the light theme's filled buttons are the icon's blue (docs/civilist-fork.md,
// D9). Rerun the script rather than editing those values by hand.
//
// Everything else is Giza's. The neutrals, and tertiary, which is the black-and-grey family
// primary was before the fork; secondary is the gold.

internal val primaryLight = Color(0xFF2563EB)
internal val onPrimaryLight = Color(0xFFFFFFFF)
internal val primaryContainerLight = Color(0xFFE1E0FF)
internal val onPrimaryContainerLight = Color(0xFF001849)
internal val secondaryLight = Color(0xFF745B00)
internal val onSecondaryLight = Color(0xFFFFFFFF)
internal val secondaryContainerLight = Color(0xFFEFBF04)
internal val onSecondaryContainerLight = Color(0xFF644F00)
internal val tertiaryLight = Color(0xFF000000)
internal val onTertiaryLight = Color(0xFFFFFFFF)
internal val tertiaryContainerLight = Color(0xFF1B1B1B)
internal val onTertiaryContainerLight = Color(0xFF848484)
internal val errorLight = Color(0xFFBA1A1A)
internal val onErrorLight = Color(0xFFFFFFFF)
internal val errorContainerLight = Color(0xFFFFDAD6)
internal val onErrorContainerLight = Color(0xFF93000A)
internal val backgroundLight = Color(0xFFF9F9F9)
internal val onBackgroundLight = Color(0xFF1B1B1B)
internal val surfaceLight = Color(0xFFF9F9F9)
internal val onSurfaceLight = Color(0xFF1B1B1B)
internal val surfaceVariantLight = Color(0xFFEBE0E1)
internal val onSurfaceVariantLight = Color(0xFF4C4546)
internal val outlineLight = Color(0xFF7E7576)
internal val outlineVariantLight = Color(0xFFCFC4C5)
internal val scrimLight = Color(0xFF000000)
internal val inverseSurfaceLight = Color(0xFF303030)
internal val inverseOnSurfaceLight = Color(0xFFF1F1F1)
internal val inversePrimaryLight = Color(0xFFC1C1FF)
internal val surfaceDimLight = Color(0xFFDADADA)
internal val surfaceBrightLight = Color(0xFFF9F9F9)
internal val surfaceContainerLowestLight = Color(0xFFFFFFFF)
internal val surfaceContainerLowLight = Color(0xFFF3F3F3)
internal val surfaceContainerLight = Color(0xFFEEEEEE)
internal val surfaceContainerHighLight = Color(0xFFE8E8E8)
internal val surfaceContainerHighestLight = Color(0xFFE2E2E2)

internal val primaryLightMediumContrast = Color(0xFF003FA3)
internal val onPrimaryLightMediumContrast = Color(0xFFFFFFFF)
internal val primaryContainerLightMediumContrast = Color(0xFF0055D4)
internal val onPrimaryContainerLightMediumContrast = Color(0xFFFFFFFF)
internal val secondaryLightMediumContrast = Color(0xFF443400)
internal val onSecondaryLightMediumContrast = Color(0xFFFFFFFF)
internal val secondaryContainerLightMediumContrast = Color(0xFF866A00)
internal val onSecondaryContainerLightMediumContrast = Color(0xFFFFFFFF)
internal val tertiaryLightMediumContrast = Color(0xFF000000)
internal val onTertiaryLightMediumContrast = Color(0xFFFFFFFF)
internal val tertiaryContainerLightMediumContrast = Color(0xFF1B1B1B)
internal val onTertiaryContainerLightMediumContrast = Color(0xFFA7A7A7)
internal val errorLightMediumContrast = Color(0xFF740006)
internal val onErrorLightMediumContrast = Color(0xFFFFFFFF)
internal val errorContainerLightMediumContrast = Color(0xFFCF2C27)
internal val onErrorContainerLightMediumContrast = Color(0xFFFFFFFF)
internal val backgroundLightMediumContrast = Color(0xFFF9F9F9)
internal val onBackgroundLightMediumContrast = Color(0xFF1B1B1B)
internal val surfaceLightMediumContrast = Color(0xFFF9F9F9)
internal val onSurfaceLightMediumContrast = Color(0xFF111111)
internal val surfaceVariantLightMediumContrast = Color(0xFFEBE0E1)
internal val onSurfaceVariantLightMediumContrast = Color(0xFF3B3436)
internal val outlineLightMediumContrast = Color(0xFF585152)
internal val outlineVariantLightMediumContrast = Color(0xFF736B6C)
internal val scrimLightMediumContrast = Color(0xFF000000)
internal val inverseSurfaceLightMediumContrast = Color(0xFF303030)
internal val inverseOnSurfaceLightMediumContrast = Color(0xFFF1F1F1)
internal val inversePrimaryLightMediumContrast = Color(0xFFC1C1FF)
internal val surfaceDimLightMediumContrast = Color(0xFFC6C6C6)
internal val surfaceBrightLightMediumContrast = Color(0xFFF9F9F9)
internal val surfaceContainerLowestLightMediumContrast = Color(0xFFFFFFFF)
internal val surfaceContainerLowLightMediumContrast = Color(0xFFF3F3F3)
internal val surfaceContainerLightMediumContrast = Color(0xFFE8E8E8)
internal val surfaceContainerHighLightMediumContrast = Color(0xFFDDDDDD)
internal val surfaceContainerHighestLightMediumContrast = Color(0xFFD1D1D1)

internal val primaryLightHighContrast = Color(0xFF002B74)
internal val onPrimaryLightHighContrast = Color(0xFFFFFFFF)
internal val primaryContainerLightHighContrast = Color(0xFF003FA3)
internal val onPrimaryContainerLightHighContrast = Color(0xFFFFFFFF)
internal val secondaryLightHighContrast = Color(0xFF382A00)
internal val onSecondaryLightHighContrast = Color(0xFFFFFFFF)
internal val secondaryContainerLightHighContrast = Color(0xFF5A4700)
internal val onSecondaryContainerLightHighContrast = Color(0xFFFFFFFF)
internal val tertiaryLightHighContrast = Color(0xFF000000)
internal val onTertiaryLightHighContrast = Color(0xFFFFFFFF)
internal val tertiaryContainerLightHighContrast = Color(0xFF1B1B1B)
internal val onTertiaryContainerLightHighContrast = Color(0xFFD0D0D0)
internal val errorLightHighContrast = Color(0xFF600004)
internal val onErrorLightHighContrast = Color(0xFFFFFFFF)
internal val errorContainerLightHighContrast = Color(0xFF98000A)
internal val onErrorContainerLightHighContrast = Color(0xFFFFFFFF)
internal val backgroundLightHighContrast = Color(0xFFF9F9F9)
internal val onBackgroundLightHighContrast = Color(0xFF1B1B1B)
internal val surfaceLightHighContrast = Color(0xFFF9F9F9)
internal val onSurfaceLightHighContrast = Color(0xFF000000)
internal val surfaceVariantLightHighContrast = Color(0xFFEBE0E1)
internal val onSurfaceVariantLightHighContrast = Color(0xFF000000)
internal val outlineLightHighContrast = Color(0xFF312B2C)
internal val outlineVariantLightHighContrast = Color(0xFF4F4749)
internal val scrimLightHighContrast = Color(0xFF000000)
internal val inverseSurfaceLightHighContrast = Color(0xFF303030)
internal val inverseOnSurfaceLightHighContrast = Color(0xFFFFFFFF)
internal val inversePrimaryLightHighContrast = Color(0xFFC1C1FF)
internal val surfaceDimLightHighContrast = Color(0xFFB9B9B9)
internal val surfaceBrightLightHighContrast = Color(0xFFF9F9F9)
internal val surfaceContainerLowestLightHighContrast = Color(0xFFFFFFFF)
internal val surfaceContainerLowLightHighContrast = Color(0xFFF1F1F1)
internal val surfaceContainerLightHighContrast = Color(0xFFE2E2E2)
internal val surfaceContainerHighLightHighContrast = Color(0xFFD4D4D4)
internal val surfaceContainerHighestLightHighContrast = Color(0xFFC6C6C6)

internal val primaryDark = Color(0xFFC1C1FF)
internal val onPrimaryDark = Color(0xFF002B74)
internal val primaryContainerDark = Color(0xFF003FA3)
internal val onPrimaryContainerDark = Color(0xFFE1E0FF)
internal val secondaryDark = Color(0xFFFFDE82)
internal val onSecondaryDark = Color(0xFF3D2F00)
internal val secondaryContainerDark = Color(0xFFEFBF04)
internal val onSecondaryContainerDark = Color(0xFF644F00)
internal val tertiaryDark = Color(0xFFC6C6C6)
internal val onTertiaryDark = Color(0xFF303030)
internal val tertiaryContainerDark = Color(0xFF000000)
internal val onTertiaryContainerDark = Color(0xFF757575)
internal val errorDark = Color(0xFFFFB4AB)
internal val onErrorDark = Color(0xFF690005)
internal val errorContainerDark = Color(0xFF93000A)
internal val onErrorContainerDark = Color(0xFFFFDAD6)
internal val backgroundDark = Color(0xFF131313)
internal val onBackgroundDark = Color(0xFFE2E2E2)
internal val surfaceDark = Color(0xFF131313)
internal val onSurfaceDark = Color(0xFFE2E2E2)
internal val surfaceVariantDark = Color(0xFF4C4546)
internal val onSurfaceVariantDark = Color(0xFFCFC4C5)
internal val outlineDark = Color(0xFF988E90)
internal val outlineVariantDark = Color(0xFF4C4546)
internal val scrimDark = Color(0xFF000000)
internal val inverseSurfaceDark = Color(0xFFE2E2E2)
internal val inverseOnSurfaceDark = Color(0xFF303030)
internal val inversePrimaryDark = Color(0xFF0055D4)
internal val surfaceDimDark = Color(0xFF131313)
internal val surfaceBrightDark = Color(0xFF393939)
internal val surfaceContainerLowestDark = Color(0xFF0E0E0E)
internal val surfaceContainerLowDark = Color(0xFF1B1B1B)
internal val surfaceContainerDark = Color(0xFF1F1F1F)
internal val surfaceContainerHighDark = Color(0xFF2A2A2A)
internal val surfaceContainerHighestDark = Color(0xFF353535)

internal val primaryDarkMediumContrast = Color(0xFFD1D0FF)
internal val onPrimaryDarkMediumContrast = Color(0xFF001849)
internal val primaryContainerDarkMediumContrast = Color(0xFF7287FF)
internal val onPrimaryContainerDarkMediumContrast = Color(0xFF000000)
internal val secondaryDarkMediumContrast = Color(0xFFFFDE82)
internal val onSecondaryDarkMediumContrast = Color(0xFF342700)
internal val secondaryContainerDarkMediumContrast = Color(0xFFEFBF04)
internal val onSecondaryContainerDarkMediumContrast = Color(0xFF423300)
internal val tertiaryDarkMediumContrast = Color(0xFFDCDCDC)
internal val onTertiaryDarkMediumContrast = Color(0xFF262626)
internal val tertiaryContainerDarkMediumContrast = Color(0xFF919191)
internal val onTertiaryContainerDarkMediumContrast = Color(0xFF000000)
internal val errorDarkMediumContrast = Color(0xFFFFD2CC)
internal val onErrorDarkMediumContrast = Color(0xFF540003)
internal val errorContainerDarkMediumContrast = Color(0xFFFF5449)
internal val onErrorContainerDarkMediumContrast = Color(0xFF000000)
internal val backgroundDarkMediumContrast = Color(0xFF131313)
internal val onBackgroundDarkMediumContrast = Color(0xFFE2E2E2)
internal val surfaceDarkMediumContrast = Color(0xFF131313)
internal val onSurfaceDarkMediumContrast = Color(0xFFFFFFFF)
internal val surfaceVariantDarkMediumContrast = Color(0xFF4C4546)
internal val onSurfaceVariantDarkMediumContrast = Color(0xFFE5DADB)
internal val outlineDarkMediumContrast = Color(0xFFBAAFB1)
internal val outlineVariantDarkMediumContrast = Color(0xFF988E8F)
internal val scrimDarkMediumContrast = Color(0xFF000000)
internal val inverseSurfaceDarkMediumContrast = Color(0xFFE2E2E2)
internal val inverseOnSurfaceDarkMediumContrast = Color(0xFF2A2A2A)
internal val inversePrimaryDarkMediumContrast = Color(0xFF003FA3)
internal val surfaceDimDarkMediumContrast = Color(0xFF131313)
internal val surfaceBrightDarkMediumContrast = Color(0xFF444444)
internal val surfaceContainerLowestDarkMediumContrast = Color(0xFF070707)
internal val surfaceContainerLowDarkMediumContrast = Color(0xFF1D1D1D)
internal val surfaceContainerDarkMediumContrast = Color(0xFF282828)
internal val surfaceContainerHighDarkMediumContrast = Color(0xFF323232)
internal val surfaceContainerHighestDarkMediumContrast = Color(0xFF3E3E3E)

internal val primaryDarkHighContrast = Color(0xFFF0EFFF)
internal val onPrimaryDarkHighContrast = Color(0xFF000000)
internal val primaryContainerDarkHighContrast = Color(0xFFC1C1FF)
internal val onPrimaryContainerDarkHighContrast = Color(0xFF000000)
internal val secondaryDarkHighContrast = Color(0xFFFFEFCA)
internal val onSecondaryDarkHighContrast = Color(0xFF000000)
internal val secondaryContainerDarkHighContrast = Color(0xFFEFBF04)
internal val onSecondaryContainerDarkHighContrast = Color(0xFF140E00)
internal val tertiaryDarkHighContrast = Color(0xFFF0F0F0)
internal val onTertiaryDarkHighContrast = Color(0xFF000000)
internal val tertiaryContainerDarkHighContrast = Color(0xFFC2C2C2)
internal val onTertiaryContainerDarkHighContrast = Color(0xFF0B0B0B)
internal val errorDarkHighContrast = Color(0xFFFFECE9)
internal val onErrorDarkHighContrast = Color(0xFF000000)
internal val errorContainerDarkHighContrast = Color(0xFFFFAEA4)
internal val onErrorContainerDarkHighContrast = Color(0xFF220001)
internal val backgroundDarkHighContrast = Color(0xFF131313)
internal val onBackgroundDarkHighContrast = Color(0xFFE2E2E2)
internal val surfaceDarkHighContrast = Color(0xFF131313)
internal val onSurfaceDarkHighContrast = Color(0xFFFFFFFF)
internal val surfaceVariantDarkHighContrast = Color(0xFF4C4546)
internal val onSurfaceVariantDarkHighContrast = Color(0xFFFFFFFF)
internal val outlineDarkHighContrast = Color(0xFFF9EDEF)
internal val outlineVariantDarkHighContrast = Color(0xFFCBC0C1)
internal val scrimDarkHighContrast = Color(0xFF000000)
internal val inverseSurfaceDarkHighContrast = Color(0xFFE2E2E2)
internal val inverseOnSurfaceDarkHighContrast = Color(0xFF000000)
internal val inversePrimaryDarkHighContrast = Color(0xFF003FA3)
internal val surfaceDimDarkHighContrast = Color(0xFF131313)
internal val surfaceBrightDarkHighContrast = Color(0xFF505050)
internal val surfaceContainerLowestDarkHighContrast = Color(0xFF000000)
internal val surfaceContainerLowDarkHighContrast = Color(0xFF1F1F1F)
internal val surfaceContainerDarkHighContrast = Color(0xFF303030)
internal val surfaceContainerHighDarkHighContrast = Color(0xFF3B3B3B)
internal val surfaceContainerHighestDarkHighContrast = Color(0xFF474747)

// ---------------------------------------------------------------------------
// Fixed colour roles
// ---------------------------------------------------------------------------
//
// The twelve *Fixed* roles are theme-independent by definition: a container that
// stays light in both light and dark, with content that stays dark on it. That is
// why they carry no Light/Dark suffix here. M3 defines them by tone --
// `xFixed` = tone 90, `xFixedDim` = tone 80, `onXFixed` = tone 10,
// `onXFixedVariant` = tone 30 (ColorLightTokens.kt, material3 1.10.0-alpha05, whose
// light and dark token files carry identical values for all twelve).
//
// Before this block they were simply absent, so `lightColorScheme()` defaulted them
// to `PaletteTokens.Primary90` and friends -- #EADDFF, Material baseline lavender --
// in a monochrome app, in both themes.
//
// **How these were derived.** Tone is CIE L*, so a tone of a chroma-0 palette is
// exactly the sRGB grey at that L*. Inverting L* -> Y -> sRGB reproduces this
// palette's existing greys to the byte: tone 0 = #000000 (tertiaryLight), tone 10 =
// #1B1B1B (tertiaryContainerLight, onSurfaceLight), tone 20 = #303030 (onTertiaryDark),
// tone 80 = #C6C6C6 (tertiaryDark), tone 90 = #E2E2E2 (onSurfaceDark), tone 95 =
// #F1F1F1 (inverseOnSurfaceLight), tone 100 = #FFFFFF. So the neutral family below is
// computed, not chosen. (Until the civil.ist fork primary was this neutral family too.
// It is blue now, from the same derivation at the brand's hue -- see the six schemes.)
//
// The secondary palette is gold at Lab hue 87.5 degrees, and its dark half is
// maximum in-gamut chroma at that hue -- which regenerates onSecondaryDark (#3D2F00,
// tone 20) and secondaryLight (#745B00, tone 40) byte for byte. Tones 10 and 30 below
// come off the same ramp. Its tones 90 and 80 are not regenerated but reused: the
// palette already ships #FFDE82 at tone 90 (secondaryDark) and the brand gold #EFBF04
// at tone 80 (secondaryContainer, in both themes). Generating them instead would have
// produced #FFDF99 and #F1C100 -- a second, almost identical gold two units away from
// the one already on screen, which is worse than no gold at all.
//
// Sanity check on the derivation: the four ratios these families produce land within
// 0.1 of M3's own baseline fixed family (13.30/7.17/10.08/5.44 here against
// 13.32/7.23/10.08/5.47 for source #6750A4). Tone, not hue, sets the ratio.

internal val primaryFixed = Color(0xFFE1E0FF)              // blue tone 90
internal val primaryFixedDim = Color(0xFFC1C1FF)           // blue tone 80
internal val secondaryFixed = Color(0xFFFFDE82)            // gold tone 90, = secondaryDark
internal val secondaryFixedDim = Color(0xFFEFBF04)         // gold tone 80, = secondaryContainer
// The tertiary family is the neutral one, which primary was too until the civil.ist fork.
internal val tertiaryFixed = Color(0xFFE2E2E2)
internal val tertiaryFixedDim = Color(0xFFC6C6C6)

// Content on the fixed containers. The containers hold across the contrast setting --
// they are the brand-visible half -- and the content darkens, which is the same move
// Color.kt already makes for onSurface (#1B1B1B -> #111111 -> #000000) and
// onSurfaceVariant. Tones 10/30, then 5/20, then 0/10.
internal val onPrimaryFixed = Color(0xFF001849)            // blue tone 10
internal val onPrimaryFixedVariant = Color(0xFF003FA3)     // blue tone 30
internal val onSecondaryFixed = Color(0xFF241A00)          // gold tone 10
internal val onSecondaryFixedVariant = Color(0xFF584400)   // gold tone 30
internal val onTertiaryFixed = Color(0xFF1B1B1B)
internal val onTertiaryFixedVariant = Color(0xFF474747)

internal val onPrimaryFixedMediumContrast = Color(0xFF000D36)            // blue tone 5
internal val onPrimaryFixedVariantMediumContrast = Color(0xFF002B74)     // blue tone 20
internal val onSecondaryFixedMediumContrast = Color(0xFF171000)          // gold tone 5
internal val onSecondaryFixedVariantMediumContrast = Color(0xFF3D2F00)   // gold tone 20
internal val onTertiaryFixedMediumContrast = Color(0xFF111111)
internal val onTertiaryFixedVariantMediumContrast = Color(0xFF303030)

internal val onPrimaryFixedHighContrast = Color(0xFF000000)              // blue tone 0
internal val onPrimaryFixedVariantHighContrast = Color(0xFF001849)       // blue tone 10
internal val onSecondaryFixedHighContrast = Color(0xFF000000)            // gold tone 0 -- no
internal val onSecondaryFixedVariantHighContrast = Color(0xFF241A00)     // chroma survives L*=0
internal val onTertiaryFixedHighContrast = Color(0xFF000000)
internal val onTertiaryFixedVariantHighContrast = Color(0xFF1B1B1B)
