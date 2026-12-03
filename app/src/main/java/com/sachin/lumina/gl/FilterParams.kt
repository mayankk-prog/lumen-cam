package com.sachin.lumina.gl

data class Rgb(val r: Float = 0f, val g: Float = 0f, val b: Float = 0f)

/** Everything the GPU shader needs to grade one frame / one photo. */
data class FilterParams(
    val exposure: Float = 0f,       // EV stops
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val vibrance: Float = 0f,
    val temperature: Float = 0f,    // -1 cool .. +1 warm
    val tint: Float = 0f,           // -1 green .. +1 magenta
    val shadows: Float = 0f,        // + lifts shadows
    val highlights: Float = 0f,     // - recovers highlights
    val fade: Float = 0f,           // lifted blacks (matte)
    val clarity: Float = 0f,        // local contrast, negative = soften
    val sharpen: Float = 0.25f,
    val personTone: Float = 0f,     // person-aware processing: faces/people get brighter, skin gets gently smoothed (needs a person mask)
    val filmic: Float = 0f,         // S-curve tone response: punchy midtones, rich blacks, soft highlight roll-off (the "camera" look)
    val colorBoost: Float = 0f,     // selective colour: richer skies and greens, skin untouched
    val texture: Float = 0f,        // mid-frequency detail boost (photos): the "crisp" look of flagship phones
    val localTone: Float = 0f,      // local tone mapping: opens dark areas, calms bright ones, keeps texture (photos)
    val denoise: Float = 0f,
    val vignette: Float = 0f,
    val grain: Float = 0f,
    val mono: Float = 0f,           // 0..1 black & white
    val blackPoint: Float = 0f,
    val whitePoint: Float = 1f,
    val shadowTint: Rgb = Rgb(),
    val highlightTint: Rgb = Rgb(),
) {
    companion object {
        private fun l(a: Float, b: Float, t: Float) = a + (b - a) * t
        private fun l(a: Rgb, b: Rgb, t: Float) = Rgb(l(a.r, b.r, t), l(a.g, b.g, t), l(a.b, b.b, t))

        fun lerp(a: FilterParams, b: FilterParams, t: Float) = FilterParams(
            exposure = l(a.exposure, b.exposure, t),
            contrast = l(a.contrast, b.contrast, t),
            saturation = l(a.saturation, b.saturation, t),
            vibrance = l(a.vibrance, b.vibrance, t),
            temperature = l(a.temperature, b.temperature, t),
            tint = l(a.tint, b.tint, t),
            shadows = l(a.shadows, b.shadows, t),
            highlights = l(a.highlights, b.highlights, t),
            fade = l(a.fade, b.fade, t),
            clarity = l(a.clarity, b.clarity, t),
            sharpen = l(a.sharpen, b.sharpen, t),
            filmic = l(a.filmic, b.filmic, t),
            colorBoost = l(a.colorBoost, b.colorBoost, t),
            texture = l(a.texture, b.texture, t),
            localTone = l(a.localTone, b.localTone, t),
            denoise = l(a.denoise, b.denoise, t),
            vignette = l(a.vignette, b.vignette, t),
            grain = l(a.grain, b.grain, t),
            mono = l(a.mono, b.mono, t),
            blackPoint = l(a.blackPoint, b.blackPoint, t),
            whitePoint = l(a.whitePoint, b.whitePoint, t),
            shadowTint = l(a.shadowTint, b.shadowTint, t),
            highlightTint = l(a.highlightTint, b.highlightTint, t),
        )
    }
}

/** User sliders in the Tune panel, applied on top of the chosen look. */
data class Tweaks(
    val brightness: Float = 0f,   // -1..1 EV
    val contrast: Float = 1f,     // 0.6..1.4
    val saturation: Float = 1f,   // 0..2
    val warmth: Float = 0f,       // -1..1
    val sharpness: Float = 0f,    // 0..1 extra
    val vignette: Float = 0f,     // 0..1 extra
    val grain: Float = 0f,        // 0..1 extra
    val blur: Float = 0.7f,       // portrait background blur 0..1
)
