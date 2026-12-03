/*
 * Shared highlight reconstruction for the linear sensor RGB intermediate.
 * Both the Bayer path (stage1_3_fs) and the LinearRaw path
 * (stage1_1_linearraw_fs) must produce exactly the same intermediate texture.
 *
 * This file is pulled in with "#include highlight". ShaderLoader flattens an
 * imported file onto a single line, so it must not contain line comments: the
 * first one would comment out the rest of the included code. Block comments
 * survive the flattening and are preferred here. Parameters are named with an
 * "In" suffix so they cannot collide with the uniforms of the same purpose.
 */
vec3 convertSensorToIntermediate(vec3 sensorIn, vec3 neutralPointIn, vec4 gainsIn) {
    vec3 sensor = sensorIn;
    /* Use the gain map to increase dynamic range. */
    vec3 neutralScaled = min(min(gainsIn.x, gainsIn.y), min(gainsIn.z, gainsIn.w)) * neutralPointIn;
    float clipThreshold = 0.995;
    bool rClipped = sensor.r >= neutralScaled.r * clipThreshold;
    bool gClipped = sensor.g >= neutralScaled.g * clipThreshold;
    bool bClipped = sensor.b >= neutralScaled.b * clipThreshold;
    if (rClipped && gClipped && bClipped) {
        sensor = neutralScaled;
    } else if (!gClipped) {
        /* Reconstruct channels that saturated at the sensor: the sampled green
           channel carries the highlight luminance, and the white-balance ratios
           keep the result neutral instead of magenta/cyan. */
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
    /* When both red and blue channels are above the white point, assume green
       is too: extend the dynamic range by scaling the white point. The bias
       makes only high green values grow, and is one in the highlights. */
    float bias = npf.g * npf.g * npf.g;
    sensor *= mix(1.f, max(npf.r + npf.b, 2.f) * 0.5f, bias);
    return sensor;
}
