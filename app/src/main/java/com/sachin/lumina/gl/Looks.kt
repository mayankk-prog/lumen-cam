package com.sachin.lumina.gl

class Look(val name: String, val swatch: Int, val params: FilterParams)

object Looks {
    private fun c(hex: Long) = hex.toInt()

    val all: List<Look> = listOf(
        Look("Original", c(0xFF9AA0A6), FilterParams()),

        // DSLR: neutral colour, strong tone-mapping, filmic S-curve, crisp texture, a hint of lens vignette
        Look("DSLR", c(0xFF4DB6AC), FilterParams(
            contrast = 1.05f, saturation = 1.04f, vibrance = 0.14f, filmic = 0.35f,
            shadows = 0.2f, highlights = -0.24f, clarity = 0.25f, sharpen = 0.45f, vignette = 0.12f)),

        Look("Natural Pro", c(0xFF6FBF73), FilterParams(
            contrast = 1.06f, saturation = 1.06f, vibrance = 0.15f,
            shadows = 0.18f, highlights = -0.18f, clarity = 0.2f, sharpen = 0.35f)),

        Look("Vivid", c(0xFFFF5C8A), FilterParams(
            contrast = 1.1f, saturation = 1.28f, vibrance = 0.25f,
            shadows = 0.1f, clarity = 0.18f, sharpen = 0.4f)),

        Look("HDR Pop", c(0xFFFFB300), FilterParams(
            contrast = 1.14f, saturation = 1.25f, vibrance = 0.2f,
            shadows = 0.45f, highlights = -0.38f, clarity = 0.5f, sharpen = 0.5f)),

        Look("Film Gold", c(0xFFE8B36A), FilterParams(
            temperature = 0.14f, tint = 0.03f, contrast = 1.06f, saturation = 0.95f,
            fade = 0.04f, grain = 0.05f, vignette = 0.2f,
            shadowTint = Rgb(0.00f, 0.012f, 0.02f), highlightTint = Rgb(0.035f, 0.018f, 0f))),

        Look("Cinema", c(0xFF2A9D8F), FilterParams(
            contrast = 1.14f, saturation = 1.05f, vignette = 0.3f, highlights = -0.1f,
            shadowTint = Rgb(-0.02f, 0.02f, 0.045f), highlightTint = Rgb(0.055f, 0.025f, -0.03f))),

        Look("Moody", c(0xFF3D5A80), FilterParams(
            exposure = -0.15f, contrast = 1.2f, saturation = 0.8f, fade = 0.03f,
            vignette = 0.45f, shadows = -0.05f,
            shadowTint = Rgb(-0.01f, 0.012f, 0.035f))),

        Look("Golden Hour", c(0xFFFF9E40), FilterParams(
            exposure = 0.1f, temperature = 0.3f, saturation = 1.15f, contrast = 1.05f,
            highlightTint = Rgb(0.04f, 0.02f, -0.02f), vignette = 0.15f)),

        Look("Cool Chrome", c(0xFF5BA8E0), FilterParams(
            temperature = -0.2f, contrast = 1.12f, saturation = 0.9f, clarity = 0.2f,
            shadowTint = Rgb(-0.01f, 0.0f, 0.02f))),

        Look("Pastel", c(0xFFF4A6C8), FilterParams(
            exposure = 0.2f, contrast = 0.9f, saturation = 0.8f, fade = 0.06f,
            highlightTint = Rgb(0.03f, 0.0f, 0.02f))),

        Look("Matte", c(0xFFB8A99A), FilterParams(
            contrast = 0.92f, saturation = 0.85f, fade = 0.1f, sharpen = 0.2f)),

        Look("Vintage 70s", c(0xFFC9803E), FilterParams(
            temperature = 0.2f, tint = 0.1f, saturation = 0.8f, fade = 0.1f,
            grain = 0.1f, vignette = 0.4f,
            shadowTint = Rgb(0.03f, 0.01f, -0.02f))),

        Look("Soft Portrait", c(0xFFF2B5A0), FilterParams(
            temperature = 0.06f, contrast = 0.98f, saturation = 1.02f,
            clarity = -0.18f, sharpen = 0.1f, shadows = 0.1f)),

        Look("Noir", c(0xFF222222), FilterParams(
            mono = 1f, contrast = 1.3f, grain = 0.08f, vignette = 0.35f, blackPoint = 0.02f,
            clarity = 0.25f)),
    )
}

object Pipeline {
    /** look + intensity + user tweaks + optional HDR boost -> final shader parameters. */
    fun compose(look: Look, intensity: Float, tw: Tweaks, hdr: Boolean): FilterParams {
        var p = FilterParams.lerp(FilterParams(), look.params, intensity.coerceIn(0f, 1f))
        // every look gets some local tone mapping (even Original, lightly) - it is what makes a phone photo look "flagship"
        val tex = when (look.name) { "Original" -> 0.1f; "DSLR" -> 0.45f; "Soft Portrait" -> 0f; "Noir" -> 0.55f; "HDR Pop" -> 0.5f; else -> 0.35f }
        val cbst = when (look.name) { "Original", "Noir" -> 0f; "DSLR" -> 0.5f; "Matte", "Pastel", "Soft Portrait", "Vintage 70s" -> 0.3f; else -> 0.7f }
        p = p.copy(colorBoost = cbst, texture = tex, localTone = if (look.name == "Original") 0.2f else if (look.name == "DSLR") 0.55f else if (look.name == "Moody" || look.name == "Noir") 0.25f else 0.5f)
        if (hdr) {
            p = p.copy(
                shadows = p.shadows + 0.35f,
                highlights = p.highlights - 0.3f,
                clarity = p.clarity + 0.2f,
                vibrance = p.vibrance + 0.1f,
                localTone = p.localTone + 0.2f,
            )
        }
        return p.copy(
            exposure = p.exposure + tw.brightness,
            contrast = p.contrast * tw.contrast,
            saturation = p.saturation * tw.saturation,
            temperature = p.temperature + tw.warmth * 0.5f,
            sharpen = p.sharpen + tw.sharpness,
            vignette = (p.vignette + tw.vignette).coerceIn(0f, 1f),
            grain = p.grain + tw.grain * 0.15f,
        )
    }
}
