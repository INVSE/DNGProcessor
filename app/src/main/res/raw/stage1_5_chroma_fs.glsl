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

// LinearRaw already carries three sensor-RGB samples per pixel. This stage
// only converts that texture to xyY for the rest of the pipeline, matching the
// output of the Bayer intermediate stage.
void main() {
    ivec2 xy = ivec2(gl_FragCoord.xy);
    vec3 sensor = texelFetch(rgbBuffer, xy, 0).xyz;
    intermediate = XYZtoxyY(sensorToXYZ * max(sensor, 0.0));
}
