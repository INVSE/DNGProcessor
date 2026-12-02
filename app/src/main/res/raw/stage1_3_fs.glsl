#version 300 es

#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif

uniform sampler2D rawBuffer;
uniform sampler2D greenBuffer;
uniform int rawWidth;
uniform int rawHeight;

// Sensor and picture variables
uniform sampler2D gainMap;
uniform int cfaPattern; // The Color Filter Arrangement pattern used
uniform vec4 neutralLevel; // Neutrallevel of sensor
uniform vec3 neutralPoint; // The camera neutral

// Transform
uniform mat3 sensorToXYZ; // Color transform from sensor to XYZ.

const int demosaicArray[16] = int[](
    0, 1, 2, 3,
    1, 0, 3, 2,
    2, 3, 0, 1,
    3, 2, 1, 0
);

// Out: linear sensor RGB after white balance and highlight extension.
out vec3 intermediate;

int cfaAt(ivec2 p) {
    int index = (p.x & 1) | ((p.y & 1) << 1) | (cfaPattern << 2);
    return demosaicArray[index];
}

ivec2 clampP(ivec2 p) {
    return clamp(p, ivec2(0), ivec2(rawWidth - 1, rawHeight - 1));
}

float rawAt(ivec2 p) {
    return texelFetch(rawBuffer, clampP(p), 0).x;
}

float greenAt(ivec2 p) {
    return texelFetch(greenBuffer, clampP(p), 0).x;
}

// Colour difference at a red or blue sample. At a green sample both terms are
// the same value, so this is only used on primary-colour neighbours.
float diffAt(ivec2 p) {
    return rawAt(p) - greenAt(p);
}

// Colour-difference demosaic on top of the Hamilton-Adams green plane. The red
// and blue channels are reconstructed as G + interpolated (R-G)/(B-G), which
// avoids the hue fringes of direct ratio interpolation on hard edges.
vec3 demosaic(ivec2 xy) {
    int color = cfaAt(xy);
    float g = greenAt(xy);
    float r;
    float b;

    if (color == 0) {
        // Red centred: blue comes from the four diagonal blue samples.
        r = rawAt(xy);
        b = g + 0.25 * (
            diffAt(xy + ivec2(-1, -1)) + diffAt(xy + ivec2(1, -1)) +
            diffAt(xy + ivec2(-1, 1)) + diffAt(xy + ivec2(1, 1)));
    } else if (color == 3) {
        // Blue centred: red comes from the four diagonal red samples.
        b = rawAt(xy);
        r = g + 0.25 * (
            diffAt(xy + ivec2(-1, -1)) + diffAt(xy + ivec2(1, -1)) +
            diffAt(xy + ivec2(-1, 1)) + diffAt(xy + ivec2(1, 1)));
    } else {
        // Green centred: one axis carries red, the other blue.
        float h = 0.5 * (diffAt(xy + ivec2(-1, 0)) + diffAt(xy + ivec2(1, 0)));
        float v = 0.5 * (diffAt(xy + ivec2(0, -1)) + diffAt(xy + ivec2(0, 1)));
        bool redHorizontal = cfaAt(xy + ivec2(-1, 0)) == 0
                || cfaAt(xy + ivec2(1, 0)) == 0;
        if (redHorizontal) {
            r = g + h;
            b = g + v;
        } else {
            r = g + v;
            b = g + h;
        }
    }

    return vec3(max(r, 0.0), g, max(b, 0.0));
}

vec3 convertSensorToIntermediate(ivec2 xy, vec3 sensor) {
    // Use gainmap to increase dynamic range.
    vec2 xyInterp = vec2(float(xy.x) / float(rawWidth), float(xy.y) / float(rawHeight));
    vec4 gains = texture(gainMap, xyInterp);
    vec3 neutralScaled = min(min(gains.x, gains.y), min(gains.z, gains.w)) * neutralPoint;

    // Reconstruct channels that saturated at the sensor: the sampled green
    // channel carries the highlight luminance, and the white-balance ratios
    // keep the result neutral instead of magenta/cyan.
    float clipThreshold = 0.995;
    bool rClipped = sensor.r >= neutralScaled.r * clipThreshold;
    bool gClipped = sensor.g >= neutralScaled.g * clipThreshold;
    bool bClipped = sensor.b >= neutralScaled.b * clipThreshold;
    if (rClipped && gClipped && bClipped) {
        sensor = neutralScaled;
    } else if (!gClipped) {
        float reference = sensor.g / max(neutralScaled.g, 1e-5);
        if (rClipped) {
            sensor.r = reference * neutralScaled.r;
        }
        if (bClipped) {
            sensor.b = reference * neutralScaled.b;
        }
    }

    vec3 npf = sensor / neutralScaled;
    sensor = min(sensor, neutralScaled);

    // When both red and blue channels are above white point, assume green is too
    // So extend dynamic range by scaling white point
    // Use a bias so only high green values become higher
    // In highlights, bias should be one
    float bias = npf.g * npf.g * npf.g;
    sensor *= mix(1.f, max(npf.r + npf.b, 2.f) * 0.5f, bias);

    return sensor;
}

void main() {
    ivec2 xy = ivec2(gl_FragCoord.xy);
    ivec2 xyClamped = clamp(xy, ivec2(1), ivec2(rawWidth, rawHeight) - 2);

    vec3 sensor = demosaic(xyClamped);
    intermediate = convertSensorToIntermediate(xy, sensor);
}
