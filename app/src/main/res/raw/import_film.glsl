/*
 * Film emulation profiles applied to display-referred sRGB after gamma encoding.
 * These are original approximations of classic film stocks, not measured LUTs.
 * This file is included by both the StagePipeline tone map and the legacy v5
 * output shader, so it must stay self-contained: no uniforms or helper functions
 * from the including shader may be referenced here.
 * ShaderLoader flattens an imported file onto one line, so this file must not
 * contain line comments: use block comments only.
 *
 * Profile ids are shared with Preferences.FilmProfile:
 *   0 off, 1 Portra 400, 2 Velvia 50, 3 HP5 Plus.
 */
float filmLuma(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

/* Stable integer hash used for film grain. */
uint filmHash(uint x) {
    x += (x << 10u);
    x ^= (x >> 6u);
    x += (x << 3u);
    x ^= (x >> 11u);
    x += (x << 15u);
    return x;
}

/* Per-pixel grain in [0,1]. Coordinates are image pixels, so the pattern is
 * continuous across tiles and render blocks and identical in both renderers. */
float filmGrain(ivec2 xy) {
    uint h = filmHash(uint(xy.x) * 1973u ^ uint(xy.y) * 9277u);
    return float(h & 0xffffu) / 65535.0;
}

/* Blend toward a smoothstep S-curve; amount 0 leaves the image untouched. */
vec3 filmContrast(vec3 c, float amount) {
    vec3 x = clamp(c, 0.0, 1.0);
    vec3 s = x * x * (3.0 - 2.0 * x);
    return mix(x, s, amount);
}

/* Kodak Portra 400: soft shoulder, lifted toe, warm highlights, muted colour. */
vec3 filmPortra(vec3 c) {
    vec3 x = clamp(c, 0.0, 1.0);
    x = pow(x, vec3(0.94));
    x = x * 0.96 + 0.018;
    x = filmContrast(x, 0.10);

    float y = filmLuma(x);
    x += vec3(0.022, 0.009, -0.008) * smoothstep(0.35, 1.0, y);
    x += vec3(-0.007, 0.002, 0.011) * (1.0 - smoothstep(0.0, 0.40, y));

    x = mix(vec3(filmLuma(x)), x, 0.90);
    return clamp(x, 0.0, 1.0);
}

/* Fuji Velvia 50: strong contrast, dense shadows, saturated primary colours. */
vec3 filmVelvia(vec3 c) {
    vec3 x = clamp(c, 0.0, 1.0);
    x = filmContrast(x, 0.30);
    x = pow(x, vec3(1.02));

    x = mix(vec3(filmLuma(x)), x, 1.30);
    x.r = min(x.r * 1.03, 1.0);
    x.b = min(x.b * 1.02, 1.0);

    x += vec3(0.0, 0.002, 0.014) * (1.0 - smoothstep(0.0, 0.35, filmLuma(x)));
    return clamp(x, 0.0, 1.0);
}

/* Ilford HP5 Plus: panchromatic black and white with fine grain. */
vec3 filmHP5(vec3 c, ivec2 xy) {
    float y = dot(clamp(c, 0.0, 1.0), vec3(0.36, 0.50, 0.14));
    y = y * 0.97 + 0.020;
    y = filmContrast(vec3(y), 0.32).r;

    float grain = (filmGrain(xy) - 0.5) * 0.030;
    y += grain * (1.0 - abs(y * 2.0 - 1.0));
    return clamp(vec3(y), 0.0, 1.0);
}

vec3 filmEmulate(vec3 c, int profile, ivec2 xy) {
    if (profile == 1) {
        return filmPortra(c);
    }
    if (profile == 2) {
        return filmVelvia(c);
    }
    if (profile == 3) {
        return filmHP5(c, xy);
    }
    return c;
}
