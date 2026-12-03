#version 300 es

// LinearRaw (PhotometricInterpretation 34892) is already demosaiced: every
// texel carries one R, G and B sample, so there is no CFA pattern, no hot pixel
// map and no demosaic pass. The samples still live in the camera-native colour
// space, so the colour matrices are used unchanged further down the pipeline.

#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
precision highp usampler2D;
#else
precision mediump float;
precision mediump usampler2D;
#endif

uniform usampler2D rawBuffer;
uniform int rawWidth;
uniform int rawHeight;

uniform sampler2D gainMap;

// One black and white level per sample channel, in R, G, B order.
uniform vec3 blackLevel;
uniform vec3 whiteLevel;
uniform vec3 neutralPoint;

out vec3 intermediate;

#include highlight

void main() {
    ivec2 xy = ivec2(gl_FragCoord.xy);

    vec3 raw = vec3(texelFetch(rawBuffer, xy, 0).rgb);
    // A legal range is at least one code value; the parser rejects anything
    // smaller, and the max() keeps a malformed file from producing inf.
    vec3 span = max(whiteLevel - blackLevel, vec3(1.0));
    vec3 sensor = clamp((raw - blackLevel) / span, 0.0, 1.0);

    vec2 xyInterp = vec2(float(xy.x) / float(rawWidth), float(xy.y) / float(rawHeight));
    vec4 gains = texture(gainMap, xyInterp);
    sensor *= gains.rgb;

    intermediate = convertSensorToIntermediate(sensor, neutralPoint, gains);
}
