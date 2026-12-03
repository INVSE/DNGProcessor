#version 300 es

#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif

uniform sampler2D rawBuffer;
uniform int rawWidth;
uniform int rawHeight;

// Sensor and picture variables
uniform int cfaPattern; // The Color Filter Arrangement pattern used

// Out
out float intermediate;

const int demosaicArray[16] = int[](
    0, 1, 2, 3,
    1, 0, 3, 2,
    2, 3, 0, 1,
    3, 2, 1, 0
);

int cfaAt(ivec2 p) {
    int index = (p.x & 1) | ((p.y & 1) << 1) | (cfaPattern << 2);
    // 0 = red, 1/2 = green, 3 = blue, for the four Bayer layouts.
    return demosaicArray[index];
}

float fetch(ivec2 p) {
    return texelFetch(rawBuffer, clamp(p, ivec2(0), ivec2(rawWidth - 1, rawHeight - 1)), 0).x;
}

void main() {
    ivec2 xy = ivec2(gl_FragCoord.xy);
    ivec2 c = ivec2(clamp(xy.x, 2, rawWidth - 3), clamp(xy.y, 2, rawHeight - 3));

    int color = cfaAt(c);
    if (color == 1 || color == 2) {
        intermediate = fetch(c);
        return;
    }

    // Hamilton-Adams: interpolate the missing green along the direction with
    // the smaller gradient, using the same-colour samples two pixels away.
    float p = fetch(c);
    float l = fetch(c + ivec2(-1, 0));
    float r = fetch(c + ivec2(1, 0));
    float t = fetch(c + ivec2(0, -1));
    float b = fetch(c + ivec2(0, 1));
    float ll = fetch(c + ivec2(-2, 0));
    float rr = fetch(c + ivec2(2, 0));
    float tt = fetch(c + ivec2(0, -2));
    float bb = fetch(c + ivec2(0, 2));

    float dH = abs(l - r) + abs(2.0 * p - ll - rr);
    float dV = abs(t - b) + abs(2.0 * p - tt - bb);

    float gH = 0.5 * (l + r) + 0.25 * (2.0 * p - ll - rr);
    float gV = 0.5 * (t + b) + 0.25 * (2.0 * p - tt - bb);

    float g;
    if (dH < dV) {
        g = gH;
    } else if (dV < dH) {
        g = gV;
    } else {
        g = 0.5 * (gH + gV);
    }
    intermediate = max(g, 0.0);
}
