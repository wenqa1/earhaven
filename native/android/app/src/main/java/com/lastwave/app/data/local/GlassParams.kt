package com.lastwave.app.data.local

import kotlinx.serialization.Serializable

private object GlassRecipe {
    const val BLUR_DP = 12f
    const val REFRACTION_HEIGHT = 0.1667f
    const val REFRACTION_AMOUNT = 0.5f
    const val SATURATION = 1.1f
    const val BRIGHTNESS = 0.05f
    const val SCRIM_ALPHA = 0.33f
    const val PRESS_BLUR_DP = 2f
}

internal object HeaderGlassRecipe {
    const val BLUR_DP = 24f
    const val SATURATION = 1.6f
    const val BRIGHTNESS_LIGHT = 0.04f
    const val TINT_DARK = 0.30f
    const val TINT_LIGHT = 0.46f
    const val LENS_HEIGHT_DP = 14f
    const val LENS_AMOUNT_DP = 28f
}

@Serializable
data class GlassParams(
    val blurDp: Float = GlassRecipe.BLUR_DP,
    val refractionHeight: Float = GlassRecipe.REFRACTION_HEIGHT,
    val refractionAmount: Float = GlassRecipe.REFRACTION_AMOUNT,
    val chromaticAberration: Boolean = false,
    val depthEffect: Boolean = false,
    val saturation: Float = GlassRecipe.SATURATION,
    val brightness: Float = GlassRecipe.BRIGHTNESS,
    val contrast: Float = 1f,
    val scrimAlpha: Float = GlassRecipe.SCRIM_ALPHA,
    val scrimDarkAlpha: Float? = null,
    val highlightWidthDp: Float = 0.5f,
    val highlightAlpha: Float = 1f,
    val highlightAngleDeg: Float = 45f,
    val shadowRadiusDp: Float = 24f,
    val shadowAlpha: Float = 0.10f,
    val innerShadowRadiusDp: Float = 0f,
    val innerShadowAlpha: Float = 0f,
    val pressBlurDp: Float = GlassRecipe.PRESS_BLUR_DP,
    val pressScale: Float = 1.12f,
    val pressGlowAlpha: Float = 0.18f,
) {
    /** Keeps restored and user-edited values within the renderer's supported ranges. */
    fun normalized(): GlassParams = copy(
        blurDp = blurDp.inRange(0f, 40f, defaultGlassParams.blurDp),
        refractionHeight = refractionHeight.inRange(0f, 0.5f, defaultGlassParams.refractionHeight),
        refractionAmount = refractionAmount.inRange(0f, 1f, defaultGlassParams.refractionAmount),
        saturation = saturation.inRange(0.5f, 2f, defaultGlassParams.saturation),
        brightness = brightness.inRange(-0.5f, 0.5f, defaultGlassParams.brightness),
        contrast = contrast.inRange(0.5f, 2f, defaultGlassParams.contrast),
        scrimAlpha = scrimAlpha.inRange(0f, 0.8f, defaultGlassParams.scrimAlpha),
        scrimDarkAlpha = scrimDarkAlpha?.takeIf { it.isFinite() }?.coerceIn(0f, 0.8f),
        highlightWidthDp = highlightWidthDp.inRange(0f, 3f, defaultGlassParams.highlightWidthDp),
        highlightAlpha = highlightAlpha.inRange(0f, 1f, defaultGlassParams.highlightAlpha),
        highlightAngleDeg = highlightAngleDeg.inRange(0f, 360f, defaultGlassParams.highlightAngleDeg),
        shadowRadiusDp = shadowRadiusDp.inRange(0f, 48f, defaultGlassParams.shadowRadiusDp),
        shadowAlpha = shadowAlpha.inRange(0f, 0.5f, defaultGlassParams.shadowAlpha),
        innerShadowRadiusDp = innerShadowRadiusDp.inRange(0f, 24f, defaultGlassParams.innerShadowRadiusDp),
        innerShadowAlpha = innerShadowAlpha.inRange(0f, 0.5f, defaultGlassParams.innerShadowAlpha),
        pressBlurDp = pressBlurDp.inRange(0f, 8f, defaultGlassParams.pressBlurDp),
        pressScale = pressScale.inRange(1f, 1.3f, defaultGlassParams.pressScale),
        pressGlowAlpha = pressGlowAlpha.inRange(0f, 0.5f, defaultGlassParams.pressGlowAlpha),
    )
}

private val defaultGlassParams = GlassParams()

private fun Float.inRange(min: Float, max: Float, fallback: Float): Float =
    if (isFinite()) coerceIn(min, max) else fallback

enum class GlassPreset(val params: GlassParams) {
    CLEAR(
        GlassParams(
            blurDp = 0f,
            refractionHeight = 0.08f,
            refractionAmount = 0.04f,
            brightness = 0f,
            scrimAlpha = 0.02f,
            highlightWidthDp = 1f,
            shadowRadiusDp = 8f,
            shadowAlpha = 0.14f,
        ),
    ),
    BALANCED(
        GlassParams(
            blurDp = 4f,
            refractionHeight = 0.10f,
            refractionAmount = 0.10f,
            saturation = 1.25f,
            brightness = 0.02f,
            scrimAlpha = 0.10f,
            highlightWidthDp = 1f,
            shadowRadiusDp = 16f,
            shadowAlpha = 0.12f,
            innerShadowRadiusDp = 6f,
            innerShadowAlpha = 0.08f,
        ),
    ),
    FROSTED(GlassParams()),
    CUSTOM(GlassParams()),
    HEADER(
        GlassParams(
            blurDp = HeaderGlassRecipe.BLUR_DP,
            refractionHeight = 1f / 3f,
            refractionAmount = 0.5f,
            saturation = HeaderGlassRecipe.SATURATION,
            brightness = HeaderGlassRecipe.BRIGHTNESS_LIGHT,
            scrimAlpha = HeaderGlassRecipe.TINT_LIGHT,
            scrimDarkAlpha = HeaderGlassRecipe.TINT_DARK,
            highlightWidthDp = 1f,
        ),
    ),
}
