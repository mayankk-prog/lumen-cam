package com.sachin.lumina.gl

object Shaders {

    const val VERTEX = """#version 300 es
layout(location = 0) in vec2 aPos;
uniform mat4 uTexMatrix;
out vec2 vUv;
out vec2 vPos;
void main() {
    gl_Position = vec4(aPos, 0.0, 1.0);
    vec2 t = aPos * 0.5 + 0.5;
    vUv = (uTexMatrix * vec4(t, 0.0, 1.0)).xy;
    vPos = aPos;
}
"""

    private const val FRAGMENT_BODY = """
precision highp float;
precision highp int;
in vec2 vUv;
in vec2 vPos;
out vec4 outColor;

#ifdef OES
uniform samplerExternalOES uTex;
#else
uniform sampler2D uTex;
uniform sampler2D uMask;
uniform float uPortrait;
uniform float uBlurRadius;
uniform float uBlurLod;
uniform float uLocal;
uniform float uLocalLod;
uniform float uPersonTone;
uniform float uTexture;
uniform float uTextureLod;
#endif

uniform vec2 uTexel;
uniform float uDetail;
uniform float uTime;
uniform float uExposure;
uniform float uContrast;
uniform float uSaturation;
uniform float uVibrance;
uniform float uTemp;
uniform float uTint;
uniform float uShadows;
uniform float uHighlights;
uniform float uFade;
uniform float uClarity;
uniform float uSharpen;
uniform float uDenoise;
uniform float uColorBoost;
uniform float uFilmic;
uniform float uVignette;
uniform float uGrain;
uniform float uMono;
uniform float uBlack;
uniform float uWhite;
uniform vec3 uShadowTint;
uniform vec3 uHighlightTint;

vec3 S(vec2 uv) { return texture(uTex, uv).rgb; }

float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

float hash(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

#ifndef OES
vec3 bgBlur(vec2 uv) {
    vec3 acc = vec3(0.0);
    float tot = 0.0;
    for (int i = 0; i < 40; i++) {
        float fi = float(i);
        float r = sqrt((fi + 0.5) / 40.0);
        float a = fi * 2.39996323;
        vec2 uv2 = uv + vec2(cos(a), sin(a)) * r * uBlurRadius * uTexel;
        float m = texture(uMask, uv2).r;
        float w = 1.0 - smoothstep(0.35, 0.8, m);
        acc += textureLod(uTex, uv2, uBlurLod).rgb * w;
        tot += w;
    }
    vec3 base = textureLod(uTex, uv, uBlurLod).rgb;
    return (acc + base * 0.05) / (tot + 0.05);
}

// Joint-bilateral refinement: the person mask is low-res, so near its edge we pull each pixel's mask value
// from neighbours that look similar in the photo. Hair and shoulders end up cut out cleanly.
float refineMask(vec2 uv) {
    float m0 = texture(uMask, uv).r;
    if (m0 < 0.03 || m0 > 0.97) return m0;
    vec3 c0 = S(uv);
    float acc = m0;
    float tw = 1.0;
    for (int r = 1; r <= 3; r++) {
        for (int k = 0; k < 6; k++) {
            float a = float(k) * 1.0472 + float(r) * 0.5;
            vec2 off = vec2(cos(a), sin(a)) * float(r) * 9.0 * uDetail * uTexel;
            vec3 d = S(uv + off) - c0;
            float w = exp(-dot(d, d) / 0.012);
            acc += texture(uMask, uv + off).r * w;
            tw += w;
        }
    }
    return acc / tw;
}
#endif

void main() {
    vec3 c0 = S(vUv);
    vec3 c = c0;
    vec2 o = uTexel * uDetail;

    // ---- edge-preserving denoise (photos only): average neighbours that look like the centre ----
    if (uDenoise > 0.001) {
        // noise shows most in dark areas, so denoise harder there
        float dk = uDenoise * (1.0 + 0.8 * (1.0 - smoothstep(0.0, 0.35, luma(c0))));
        vec2 o0 = o * 1.5;
        vec3 acc = c0;
        float tw = 1.0;
        for (int i = 0; i < 8; i++) {
            float a = float(i) * 0.785398;
            vec3 n = S(vUv + vec2(cos(a), sin(a)) * o0);
            vec3 d = n - c0;
            float wgt = exp(-dot(d, d) / (0.004 + 0.02 * dk));
            acc += n * wgt;
            tw += wgt;
        }
#ifndef OES
        // high-ISO shots: a second, wider ring catches the larger blotchy noise a single ring misses
        if (uDenoise > 0.15) {
            vec2 o1 = o * 3.2;
            for (int i = 0; i < 8; i++) {
                float a = float(i) * 0.785398 + 0.39;
                vec3 n = S(vUv + vec2(cos(a), sin(a)) * o1);
                vec3 d = n - c0;
                float wgt = 0.7 * exp(-dot(d, d) / (0.003 + 0.012 * dk));
                acc += n * wgt;
                tw += wgt;
            }
        }
#endif
        c = mix(c0, acc / tw, min(dk, 1.0));
    }

#ifndef OES
    // ---- chroma denoise: colour noise is the ugliest kind, so smooth colour (not brightness) over a wider area ----
    if (uDenoise > 0.001) {
        float lc0 = luma(c);
        vec3 lw = textureLod(uTex, vUv, 2.0).rgb;
        float llw = luma(lw);
        float keep = exp(-abs(lc0 - llw) * 12.0);   // don't bleed colour across real edges
        c = lc0 + mix(c - lc0, lw - llw, clamp(uDenoise * 2.5 * (1.0 + 0.6 * (1.0 - smoothstep(0.0, 0.3, lc0))), 0.0, 1.0) * 0.8 * keep);
    }
#endif

    // ---- detail: sharpen (with coring so noise isn't boosted) + clarity (local contrast) ----
    vec3 avg = (S(vUv + vec2(o.x, 0.0)) + S(vUv - vec2(o.x, 0.0)) +
                S(vUv + vec2(0.0, o.y)) + S(vUv - vec2(0.0, o.y))) * 0.25;
    vec3 hp = c0 - avg;
    float core = 0.03 * clamp(uDenoise * 3.0, 0.0, 1.0);
    hp *= smoothstep(core * 0.5, core * 2.0 + 0.0001, length(hp));
    c += hp * uSharpen * 1.6;
    if (abs(uClarity) > 0.001) {
        vec2 o2 = o * 6.0;
        vec3 m = (S(vUv + vec2(o2.x, 0.0)) + S(vUv - vec2(o2.x, 0.0)) +
                  S(vUv + vec2(0.0, o2.y)) + S(vUv - vec2(0.0, o2.y))) * 0.25;
        c += (c - m) * uClarity;
    }
    c = max(c, vec3(0.0));

#ifndef OES
    // ---- portrait: blur everything the person-mask says is background ----
    if (uPortrait > 0.5) {
        float fg = smoothstep(0.3, 0.7, refineMask(vUv));
        if (fg < 0.98) {
            c = mix(bgBlur(vUv), c, fg);
        }
    }
#endif

#ifndef OES
    // ---- texture: boost mid-scale detail (skin pores aside, this is foliage, fabric, stone), with coring so noise is not boosted ----
    if (uTexture > 0.001) {
        vec3 tb = textureLod(uTex, vUv, uTextureLod).rgb;
        vec3 td = c0 - tb;
        float strength = smoothstep(0.004, 0.035, length(td)) * (1.0 - smoothstep(0.12, 0.3, length(td)));
        c += td * uTexture * 1.1 * strength;
    }
    c = max(c, vec3(0.0));

    // ---- local tone mapping: gain comes from a heavily blurred copy, so dark areas open up and bright ones calm down
    // without flattening fine texture (the gain is smooth, the detail stays on top of it) ----
    if (uLocal > 0.001) {
        float lbk = luma(textureLod(uTex, vUv, uLocalLod).rgb);
        float gain = pow(clamp(0.40 / max(lbk, 0.03), 0.55, 2.6), uLocal * 0.55);
        c *= gain;
    }
#endif

#ifndef OES
    // ---- person-aware tone: people are what the eye goes to, so lift them a little and soften skin (pores, blotches) ----
    if (uPersonTone > 0.001) {
        float pm = smoothstep(0.35, 0.75, refineMask(vUv));
        if (pm > 0.01) {
            c *= 1.0 + 0.16 * uPersonTone * pm;
            float skinH = step(c.g, c.r) * step(c.b, c.g) * smoothstep(0.04, 0.12, c.r - c.b);
            vec3 sm = textureLod(uTex, vUv, 1.5).rgb;
            c = mix(c, sm, pm * skinH * 0.4 * uPersonTone);
        }
    }
#endif

    // ---- linear-light grading: exposure, white balance, levels, shadows/highlights, soft shoulder ----
    vec3 lin = pow(max(c, vec3(0.0)), vec3(2.2));
    lin *= exp2(uExposure);
    lin *= vec3(1.0 + 0.2 * uTemp, 1.0 - 0.15 * uTint, 1.0 - 0.2 * uTemp);
    float lb = pow(uBlack, 2.2);
    float lw2 = pow(uWhite, 2.2);
    lin = (lin - vec3(lb)) / max(lw2 - lb, 0.02);
    lin = max(lin, vec3(0.0));
    float ll = dot(lin, vec3(0.2126, 0.7152, 0.0722));
    float sh = 1.0 - smoothstep(0.0, 0.3, ll);
    float hi = smoothstep(0.35, 1.2, ll);
    lin *= 1.0 + uShadows * sh * 1.0 + uHighlights * hi * 0.6;
    // soft shoulder: values pushed above white roll off smoothly instead of clipping flat
    vec3 over = max(lin - 0.9, vec3(0.0));
    lin = min(lin, vec3(0.9)) + 0.1 * (vec3(1.0) - exp(-over / 0.1));
    c = pow(clamp(lin, 0.0, 1.0), vec3(1.0 / 2.2));

    // ---- contrast, then colour (skin tones are protected from over-saturation) ----
    c = (c - 0.45) * uContrast + 0.45;
    c = clamp(c, 0.0, 1.0);
    c = mix(c, c * c * (3.0 - 2.0 * c), uFilmic);
    float skin = step(c.g, c.r) * step(c.b, c.g) * smoothstep(0.05, 0.15, c.r - c.b) * (1.0 - smoothstep(0.35, 0.55, c.r - c.b));
    float l2 = luma(c);
    float satK = mix(uSaturation, 1.0 + (uSaturation - 1.0) * 0.4, skin);
    c = mix(vec3(l2), c, satK);
    float mx = max(c.r, max(c.g, c.b));
    float mn = min(c.r, min(c.g, c.b));
    c = mix(vec3(luma(c)), c, 1.0 + uVibrance * (1.0 - (mx - mn)) * (1.0 - 0.7 * skin));

    // ---- selective colour: deeper, richer skies and foliage (skin has r>g>b so it never matches) ----
    if (uColorBoost > 0.001) {
        float l4 = luma(c);
        float sky = smoothstep(0.02, 0.12, c.b - max(c.r, c.g * 0.92)) * smoothstep(0.3, 0.5, l4);
        float grn = smoothstep(0.03, 0.12, c.g - max(c.r, c.b));
        float kk = 1.0 + uColorBoost * (0.22 * sky + 0.15 * grn);
        c = mix(vec3(l4), c, kk);
        c *= 1.0 - uColorBoost * 0.05 * sky;
    }

    // ---- split toning, fade, mono ----
    float l3 = luma(c);
    c += uShadowTint * (1.0 - smoothstep(0.0, 0.6, l3)) + uHighlightTint * smoothstep(0.4, 1.0, l3);
    c = uFade + c * (1.0 - uFade);
    c = mix(c, vec3(luma(c)), uMono);

    // ---- vignette + film grain ----
    float r = length(vPos) * 0.7071;
    c *= 1.0 - uVignette * smoothstep(0.35, 1.05, r);
    float g = hash(floor(gl_FragCoord.xy / uDetail) + uTime) - 0.5;
    c += g * uGrain * (1.0 - 0.5 * luma(c));

    c += (hash(gl_FragCoord.xy * 1.37) - 0.5) / 255.0;
    outColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
"""

    fun fragment(oes: Boolean): String =
        "#version 300 es\n" +
            (if (oes) "#define OES\n#extension GL_OES_EGL_image_external_essl3 : require\n" else "") +
            FRAGMENT_BODY
}
