#version 300 es

precision mediump float;

uniform sampler2D rawBuffer;
uniform sampler2D greenBalance;
uniform int rawWidth;
uniform int rawHeight;

// Sensor and picture variables
uniform int cfaPattern; // The Color Filter Arrangement pattern used
uniform int greenBalanceEnabled;

// Out
out float intermediate;

bool isGreen(int x, int y) {
    // GRBG and GBRG put both greens on the same parity relation; RGGB and
    // BGGR put them on opposite parity. The values match CFAPattern.
    if (cfaPattern == 1 || cfaPattern == 2) {
        return ((x & 1) == (y & 1));
    }
    return ((x & 1) != (y & 1));
}

bool isFirstGreen(int x, int y) {
    if (cfaPattern == 1 || cfaPattern == 2) {
        return (x & 1) == 0 && (y & 1) == 0;
    }
    return (x & 1) == 1 && (y & 1) == 0;
}

float[25] load5x5(int x, int y) {
    float outputArray[25];
    float ratio = 1.f;
    if (greenBalanceEnabled == 1) {
        vec2 uv = (vec2(float(x), float(y)) + 0.5f)
                / vec2(float(rawWidth), float(rawHeight));
        ratio = texture(greenBalance, uv).x;
    }
    for (int i = 0; i < 25; i++) {
        int sx = x + (i % 5) - 2;
        int sy = y + (i / 5) - 2;
        float value = texelFetch(rawBuffer, ivec2(sx, sy), 0).x;
        if (greenBalanceEnabled == 1 && isGreen(sx, sy)) {
            value *= isFirstGreen(sx, sy) ? inversesqrt(ratio) : sqrt(ratio);
        }
        outputArray[i] = value;
    }
    return outputArray;
}

int ind(int x, int y) {
    int dim = 5;
    return x + dim / 2 + (y + dim / 2) * dim;
}

float demosaicG(int x, int y, float[25] inputArray) {
    int index = (x & 1) | ((y & 1) << 1);
    index |= (cfaPattern << 2);
    float p = inputArray[ind(0, 0)];
    switch (index) {
        // RGR
        case 1:     //  R[G] G B
        case 4:     // [G]R  B G
        case 11:    //  G B  R[G]
        case 14:    //  B G [G]R
        // BGB
        case 2:     //  R G [G]B
        case 7:     //  G R  B[G]
        case 8:     // [G]B  R G
        case 13:    //  B[G] G R
            return p;
    }

    float dxp = p * 2.f - inputArray[ind(-2, 0)] - inputArray[ind(2, 0)];
    float dx = abs(inputArray[ind(-1, 0)] - inputArray[ind(1, 0)]) + abs(dxp);
    float gx = (inputArray[ind(-1, 0)] + inputArray[ind(1, 0)]) * 0.5f + dxp * 0.25f;

    float dyp = p * 2.f - inputArray[ind(0, -2)] - inputArray[ind(0, 2)];
    float dy = abs(inputArray[ind(0, -1)] - inputArray[ind(0, 1)]) + abs(dyp);
    float gy = (inputArray[ind(0, -1)] + inputArray[ind(0, 1)]) * 0.5f + dyp * 0.25f;

    float w = 0.13f;
    if (dx < dy) {
        w = 0.5f;
    } else if (dx > dy) {
        w = 1.f - w;
    }

    return max(mix(gx, gy, w), 0.f);
}

void main() {
    ivec2 xy = ivec2(gl_FragCoord.xy);
    int x = clamp(xy.x, 2, rawWidth - 3);
    int y = clamp(xy.y, 2, rawHeight - 3);

    float[25] inoutPatch = load5x5(x, y);
    intermediate = demosaicG(x, y, inoutPatch);
}
