package com.herocamera.app.camera

/**
 * iPhone-style Photographic Styles, expressed as shader parameters rather than 16 separate
 * shader programs. One fragment shader reads these uniforms and mixes graded vs. original by
 * the user intensity (0–100%), so switching styles live at 30 fps costs one uniform update —
 * exactly what a Mali-G52 (Galaxy M13) needs.
 *
 * The same parameter set drives the CPU stills pipeline (ColorMatrix + LUT) for captured
 * photos, so what you preview is (approximately) what you save.
 */
data class StyleParams(
    val saturation: Float = 1.0f,
    val contrast: Float = 1.0f,
    val brightness: Float = 0.0f,
    val exposure: Float = 0.0f,          // stops-ish lift applied before gamma
    val temperature: Float = 0.0f,       // -1 cool .. +1 warm
    val tint: Float = 0.0f,              // -1 green .. +1 magenta
    val gamma: Float = 1.0f,
    val shadowLift: Float = 0.0f,        // baked-in lift for the static style
    val highlightRecovery: Float = 0.0f,
    val monoMix: Float = 0.0f,           // 0 colour .. 1 monochrome
    val sepiaMix: Float = 0.0f,
    val fade: Float = 0.0f,              // lifted blacks / faded film base
    val vignette: Float = 0.0f,          // 0..1
    val grain: Float = 0.0f,             // 0..0.08 amplitude
    val warmGlow: Float = 0.0f           // golden highlight bloom colour bleed
)

enum class PhotographicStyle(
    val label: String,
    val description: String,
    val params: StyleParams
) {
    STANDARD("Standard", "Natural colour", StyleParams()),
    VIVID("Vivid", "Punchy saturation, bright highlights",
        StyleParams(saturation = 1.45f, contrast = 1.12f, exposure = 0.12f, highlightRecovery = 0.15f)),
    VIVID_WARM("Vivid Warm", "Vivid with golden warmth",
        StyleParams(saturation = 1.4f, contrast = 1.1f, temperature = 0.55f, exposure = 0.1f, warmGlow = 0.35f)),
    VIVID_COOL("Vivid Cool", "Vivid with crisp cool air",
        StyleParams(saturation = 1.35f, contrast = 1.12f, temperature = -0.5f, exposure = 0.08f)),
    RICH_CONTRAST("Rich Contrast", "Deep blacks, dramatic mood",
        StyleParams(saturation = 1.18f, contrast = 1.45f, brightness = -0.06f, shadowLift = 0f, highlightRecovery = 0.25f)),
    VIBRANT("Vibrant", "Lively colour, gentle on skin",
        StyleParams(saturation = 1.28f, contrast = 1.06f, exposure = 0.06f)),
    WARM_GOLDEN("Warm Golden", "Sun-kissed golden hour",
        StyleParams(saturation = 1.22f, contrast = 1.05f, temperature = 0.8f, warmGlow = 0.7f, exposure = 0.08f)),
    COOL_CRISP("Cool Crisp", "Clean blue clarity",
        StyleParams(saturation = 1.15f, contrast = 1.15f, temperature = -0.75f)),
    DRAMATIC("Dramatic", "Bold contrast and colour",
        StyleParams(saturation = 1.3f, contrast = 1.35f, brightness = -0.03f, vignette = 0.35f)),
    DRAMATIC_WARM("Dramatic Warm", "Bold and golden",
        StyleParams(saturation = 1.28f, contrast = 1.32f, temperature = 0.6f, vignette = 0.3f, warmGlow = 0.3f)),
    DRAMATIC_COOL("Dramatic Cool", "Bold and icy",
        StyleParams(saturation = 1.2f, contrast = 1.35f, temperature = -0.65f, vignette = 0.35f)),
    MONO("Mono", "Classic black & white",
        StyleParams(monoMix = 1f, contrast = 1.12f, saturation = 1f)),
    SILVERTONE("Silvertone", "Soft silver monochrome",
        StyleParams(monoMix = 1f, contrast = 0.92f, brightness = 0.04f, fade = 0.12f, tint = 0.25f)),
    NOIR("Noir", "Hard-edged film noir",
        StyleParams(monoMix = 1f, contrast = 1.55f, brightness = -0.08f, vignette = 0.55f, grain = 0.03f)),
    CINEMATIC("Cinematic Film", "Teal shadows, warm highlights",
        StyleParams(saturation = 1.1f, contrast = 1.18f, temperature = 0.25f, tint = -0.35f, fade = 0.08f, vignette = 0.25f, grain = 0.012f)),
    VINTAGE("Vintage", "Faded film, warm grain",
        StyleParams(saturation = 0.92f, contrast = 0.95f, temperature = 0.45f, sepiaMix = 0.45f, fade = 0.18f, vignette = 0.4f, grain = 0.035f))
}
