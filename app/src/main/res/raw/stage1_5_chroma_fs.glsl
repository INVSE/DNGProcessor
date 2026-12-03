#version 300 es

#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif

uniform sampler2D rgbBuffer;
uniform int bufWidth;
uniform int bufHeight;

uniform mat3 sensorToXYZ;

out vec3 intermediate;

#include xyztoxyy

float median9(float values[9]) {
    for (int i = 1; i < 9; i++) {
        float key = values[i];
        int j = i - 1;
        while (j >= 0 && values[j] > key) {
            values[j + 1] = values[j];
            j--;
        }
        values[j + 1] = key;
    }
    return values[4];
}

void main() {
    ivec2 xy = ivec2(gl_FragCoord.xy);
    ivec2 maxxy = ivec2(bufWidth - 1, bufHeight - 1);

    // 5x5 bilateral patch. The green channel drives the range weight: it is the
    // least noisy channel and keeps edges intact while flat noise is averaged.
    float rr[25];
    float gg[25];
    float bb[25];
    int i = 0;
    for (int dy = -2; dy <= 2; dy++) {
        for (int dx = -2; dx <= 2; dx++) {
            vec3 c = texelFetch(rgbBuffer, clamp(xy + ivec2(dx, dy), ivec2(0), maxxy), 0).xyz;
            rr[i] = c.r;
            gg[i] = c.g;
            bb[i] = c.b;
            i++;
        }
    }

    float gCenter = gg[12];
    float sigma = 0.020 + 0.045 * (1.0 - clamp(gCenter * 4.0, 0.0, 1.0));
    float sigma2 = 2.0 * sigma * sigma;
    const float spatial2 = 2.0 * 1.8 * 1.8;

    float weightSum = 0.0;
    float rSum = 0.0;
    float gSum = 0.0;
    float bSum = 0.0;
    i = 0;
    for (int dy = -2; dy <= 2; dy++) {
        for (int dx = -2; dx <= 2; dx++) {
            float dg = gg[i] - gCenter;
            float w = exp(-float(dx * dx + dy * dy) / spatial2)
                    * exp(-(dg * dg) / sigma2);
            rSum += w * rr[i];
            gSum += w * gg[i];
            bSum += w * bb[i];
            weightSum += w;
            i++;
        }
    }

    vec3 average = vec3(rSum, gSum, bSum) / weightSum;

    // Luma edges keep the original green and only median-clean the chroma, so
    // real detail and colour edges are not blurred.
    float grad = max(max(abs(gg[7] - gCenter), abs(gg[17] - gCenter)),
                     max(abs(gg[11] - gCenter), abs(gg[13] - gCenter)));
    // Noise itself creates small green gradients; only a real edge should
    // switch off the luma averaging.
    float edge = smoothstep(0.020, 0.080, grad);

    float rg9[9] = float[](
        rr[6] - gg[6], rr[7] - gg[7], rr[8] - gg[8],
        rr[11] - gg[11], rr[12] - gg[12], rr[13] - gg[13],
        rr[16] - gg[16], rr[17] - gg[17], rr[18] - gg[18]
    );
    float bg9[9] = float[](
        bb[6] - gg[6], bb[7] - gg[7], bb[8] - gg[8],
        bb[11] - gg[11], bb[12] - gg[12], bb[13] - gg[13],
        bb[16] - gg[16], bb[17] - gg[17], bb[18] - gg[18]
    );

    vec3 edgePixel = vec3(
        gCenter + median9(rg9),
        gCenter,
        gCenter + median9(bg9)
    );

    // Flat areas get the full bilateral average; edges keep the median chroma.
    vec3 sensor = mix(average, edgePixel, edge);
    sensor = max(sensor, 0.0);

    intermediate = XYZtoxyY(sensorToXYZ * sensor);
}
