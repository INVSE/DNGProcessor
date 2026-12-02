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
    // Insertion sort; the array is a local copy, so nine elements is cheap.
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

    float rg[9];
    float bg[9];
    float gv[9];
    int i = 0;
    for (int dy = -1; dy <= 1; dy++) {
        for (int dx = -1; dx <= 1; dx++) {
            vec3 c = texelFetch(rgbBuffer, clamp(xy + ivec2(dx, dy), ivec2(0), maxxy), 0).xyz;
            rg[i] = c.r - c.g;
            bg[i] = c.b - c.g;
            gv[i] = c.g;
            i++;
        }
    }

    vec3 center = texelFetch(rgbBuffer, clamp(xy, ivec2(0), maxxy), 0).xyz;
    float g = center.g;
    float grad = max(max(abs(gv[3] - g), abs(gv[5] - g)),
                     max(abs(gv[1] - g), abs(gv[7] - g)));
    // Keep flat colour untouched; suppress false colour only where a real
    // luma edge can produce isolated chroma outliers.
    float k = clamp(grad * 50.0, 0.0, 1.0);
    float r = g + mix(center.r - g, median9(rg), k);
    float b = g + mix(center.b - g, median9(bg), k);
    vec3 sensor = vec3(max(r, 0.0), g, max(b, 0.0));

    intermediate = XYZtoxyY(sensorToXYZ * sensor);
}
