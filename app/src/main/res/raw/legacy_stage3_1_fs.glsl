#version 300 es
#define PI 3.1415926535897932384626433832795f
#define hPI 1.57079632679489661923f
#define qPI 0.785398163397448309616f

#ifdef PIPE_ENH
precision highp float;
#else
precision mediump float;
#endif

uniform sampler2D intermediateBuffer;
uniform int intermediateWidth;
uniform int intermediateHeight;

uniform sampler2D blurred;

uniform int yOffset;

uniform int radiusDenoise;
uniform vec2 noiseProfile;
uniform bool lce;

#ifdef PIPE_ENH
// Enhanced NR. Compiled out of the v5 build entirely.
uniform float radiusDenoiseF; // enhanced: continuous radius, no int cast
uniform vec2 nrK;             // (kC, kY): soft-weight widths in sigma units, e.g. (1.75, 1.25)

// DNG NoiseProfile propagated to linear XYZ (see legacy/NoiseModel.java).
uniform mat3 nrSensorToXYZ;   // sensor RGB -> XYZ
uniform mat3 nrXYZtoSensor;   // XYZ -> sensor RGB
uniform vec3 nrNoiseA;        // per-channel S / neutral
uniform vec3 nrNoiseB;        // per-channel O / neutral^2
uniform int nrNoiseEnabled;
#endif // PIPE_ENH

// Sensor and picture variables
uniform vec4 toneMapCoeffs; // Coefficients for a polynomial tonemapping curve

// Transform
uniform mat3 XYZtoProPhoto; // Color transform from XYZ to a wide-gamut colorspace
uniform mat3 proPhotoToSRGB; // Color transform from wide-gamut colorspace to sRGB

// Linear-light channel mixer (Aerochrome, infrared). Row-major, uploaded with
// transpose=true. Identity and disabled by default.
uniform mat3 channelMix;
uniform int channelMixEnabled;

uniform vec3 sigma;

// Post processing
uniform float sharpenFactor;
uniform sampler2D saturation;
uniform float satLimit;
uniform sampler2D hist;
uniform float histFactor;
uniform int filmProfile; // 0 off, 1 Portra 400, 2 Velvia 50, 3 HP5 Plus

// Capture One-style three-way color balance (display-referred sRGB).
uniform int colorGradeEnabled;
uniform vec3 shadowTint;
uniform vec3 midTint;
uniform vec3 highTint;
uniform float shadowLift;
uniform float midLift;
uniform float highLift;

// Size
uniform ivec2 outOffset;
// 1,1 for the full-size export; cropSize / previewSize for the live preview.
uniform vec2 renderScale;

// Out
out vec4 color;

vec3[9] load3x3(ivec2 xy, int n) {
    vec3 outputArray[9];
    for (int i = 0; i < 9; i++) {
        outputArray[i] = texelFetch(intermediateBuffer, xy + n * ivec2((i % 3) - 1, (i / 3) - 1), 0).xyz;
    }
    return outputArray;
}

float[9] load3x3z(ivec2 xy) {
    float outputArray[9];
    for (int i = 0; i < 9; i++) {
        outputArray[i] = texelFetch(intermediateBuffer, xy + ivec2((i % 3) - 1, (i / 3) - 1), 0).z;
    }
    return outputArray;
}

float sigmoid(float val, float transfer) {
    if (val > transfer) {
        // This variable maps the cut off point in the linear curve to the sigmoid
        float a = log((1.f + transfer) / (1.f - transfer)) / transfer;

        // Transform val using the sigmoid curve
        val = 2.f / (1.f + exp(-a * val)) - 1.f;
    }
    return val;
}

#ifdef PIPE_ENH
const vec2 D50xy = vec2(0.345703f, 0.358539f);

#define NR_STOP2 7.5625f   // (2.75 sigma)^2: stop expanding when no direction is similar enough
#define NR_DESAT_T0 0.25f  // v5: 0.15
#define NR_DESAT_Z 0.12f   // enhanced: at most ~6% luma loss (v5: up to 33%)

// Like xyYtoXYZ(), but unclamped and with a neutral fallback instead of (0, Y, 0) green.
vec3 xyYtoXYZnr(vec3 xyY) {
    vec2 c = xyY.y > 1e-4f ? xyY.xy : D50xy;
    float Y = max(xyY.z, 0.f);
    float k = Y / c.y;
    return vec3(c.x * k, Y, (1.f - c.x - c.y) * k);
}

// Per-pixel noise sigma from the sensor NoiseProfile. Returns
// (sigma_x, sigma_y, sigma_Y): chromaticity sigmas for the xy thresholds and
// the luminance sigma for dY. Chromaticity noise is ill-conditioned at very
// low luminance; there the result saturates, which lets the filter average
// chroma freely while dY still protects real luminance edges.
vec3 nrNoiseSigma(vec3 XYZ) {
    vec3 sensor = clamp(nrXYZtoSensor * XYZ, 0.f, 1.f);
    vec3 varC = max(nrNoiseA * sensor + nrNoiseB, vec3(0.f));

    mat3 mt = transpose(nrSensorToXYZ);
    float vX = dot(mt[0] * mt[0], varC);
    float vY = dot(mt[1] * mt[1], varC);
    float vZ = dot(mt[2] * mt[2], varC);
    float covXY = dot(mt[0] * mt[1], varC);
    float covXZ = dot(mt[0] * mt[2], varC);
    float covYZ = dot(mt[1] * mt[2], varC);

    float sigY = sqrt(max(vY, 1e-10f));
    float S = XYZ.x + XYZ.y + XYZ.z;
    if (S <= 1e-6f || XYZ.y <= 1e-6f) {
        return vec3(0.5f, 0.5f, sigY);
    }

    float x = XYZ.x / S;
    float y = XYZ.y / S;
    float invS2 = 1.f / (S * S);
    float vx = invS2 * (
            (1.f - x) * (1.f - x) * vX + x * x * vY + x * x * vZ
            - 2.f * x * (1.f - x) * covXY
            - 2.f * x * (1.f - x) * covXZ
            + 2.f * x * x * covYZ);
    float vy = invS2 * (
            y * y * vX + (1.f - y) * (1.f - y) * vY + y * y * vZ
            - 2.f * y * (1.f - y) * covXY
            + 2.f * y * y * covXZ
            - 2.f * y * (1.f - y) * covYZ);

    return vec3(sqrt(clamp(vec2(vx, vy), 0.f, 0.25f)), sigY);
}

// Enhanced chroma NR: same directional ring search as v5, but
//  - soft Gaussian weights, separate widths for chroma (kC) and luma (kY),
//  - averaging in linear XYZ (not in xy), then back to chromaticity,
//  - fractional radius: the last ring fades in instead of an int cliff.
// Returns (x, y, weighted mean Y); Y itself is not modified here.
vec3 nrChroma(ivec2 xyPos, vec3 mid, vec3 sigmaLocal, float R) {
    vec3 sig = max(sigmaLocal, vec3(1e-5f));
    if (nrNoiseEnabled == 1) {
        sig = max(nrNoiseSigma(xyYtoXYZnr(mid)), vec3(1e-5f));
    }
    vec3 sumXYZ = xyYtoXYZnr(mid);
    float wsum = 1.f;

    float lastMinAngle = 0.f;
    float rMax = ceil(R);
    for (float radius = 1.f; radius <= rMax; radius += 1.f) {
        float ringW = clamp(R - (radius - 1.f), 0.f, 1.f);
        float expansion = radius * 2.f;
        float minAngle = lastMinAngle;
        float minD2 = NR_STOP2;

        // Four rays per ring: -90, -45, 0, +45 deg around the best direction so far
        for (int i = 0; i < 4; i++) {
            float realAngle = lastMinAngle + (-hPI + float(i) * qPI) / sqrt(radius);
            ivec2 c = xyPos + ivec2(
                int(round(expansion * cos(realAngle))),
                int(round(expansion * sin(realAngle)))
            );

            // Same bounds as v5 (last row excluded)
            if (c.x >= 0 && c.x < intermediateWidth && c.y >= 0 && c.y < intermediateHeight - 1) {
                vec3 n = texelFetch(intermediateBuffer, c, 0).xyz;
                float dC = length((mid.xy - n.xy) / sig.xy) / nrK.x;
                float dY = abs(mid.z - n.z) / sig.z / nrK.y;
                float d2 = dC * dC + dY * dY;
                if (d2 < minD2) {
                    minD2 = d2;
                    minAngle = realAngle;
                }
                // Hard 3-sigma cutoff: gaussian tails must not pull in far samples.
                if (d2 >= 9.f) {
                    continue;
                }
                float w = exp(-0.5f * d2) * ringW;
                sumXYZ += w * xyYtoXYZnr(n);
                wsum += w;
            }
        }
        if (minD2 >= NR_STOP2) {
            break;
        }
        lastMinAngle = minAngle;
    }

    float s = sumXYZ.x + sumXYZ.y + sumXYZ.z;
    vec2 xy = s > 1e-4f ? sumXYZ.xy / s : mid.xy;
    return vec3(xy, sumXYZ.y / wsum);
}
#endif // PIPE_ENH

vec3 processPatch(ivec2 xyPos) {
    vec3[9] impatch = load3x3(xyPos, 2);
    vec3 mid = impatch[4];

    // Take unfiltered xy and z as starting point.
    vec2 xy = mid.xy;
    float z = mid.z;

    // Calculate stddev for patch
#ifdef PIPE_ENH
    vec3 mean = vec3(0.f);
#else
    vec3 mean;
#endif
    for (int i = 0; i < 9; i++) {
        mean += impatch[i];
    }
    mean /= 9.f;
#ifdef PIPE_ENH
    vec3 sigmaLocal = vec3(0.f);
#else
    vec3 sigmaLocal;
#endif
    for (int i = 0; i < 9; i++) {
        vec3 diff = mean - impatch[i];
        sigmaLocal += diff * diff;
    }
    sigmaLocal = max(sqrt(sigmaLocal / 9.f), sigma);

    vec3 minxyz = impatch[0].xyz, maxxyz = minxyz;
    for (int i = 1; i < 9; i++) {
        minxyz = min(minxyz, impatch[i]);
        maxxyz = max(maxxyz, impatch[i]);
    }
    float distxy = distance(minxyz.xy, maxxyz.xy);
    float distz = distance(minxyz.z, maxxyz.z);

    /**
    CHROMA NOISE REDUCE
    **/

    //float Npx = pow(noiseProfile.x * z + noiseProfile.y, 2.f);

    // Thresholds
    float thExclude = 3.5f;
    float thStop = 3.75f;

    // Expand in a plus
    vec3 midDivSigma = mid / sigmaLocal;
    vec3 neighbour;
    vec3 sum = mid;
    int coord, bound, count, totalCount = 1, shiftFactor = 16;
    float dist;

    float lastMinAngle = 0.f;
#ifdef PIPE_ENH
    for (float radius = 1.f; radius <= 0.f; radius += 1.f) {
#else
    for (float radius = 1.f; radius <= float(radiusDenoise); radius += 1.f) {
#endif

        float expansion = radius * 2.f;
        float maxDist = 0.f;

        float minAngle = lastMinAngle;
        float minDist = thStop;

        // Four samples for every radius
        for (float angle = -hPI; angle < hPI; angle += qPI) {
            // Reduce angle as radius grows
            float realAngle = lastMinAngle + angle / pow(radius, 0.5f);
            ivec2 c = xyPos + ivec2(
                int(round(expansion * cos(realAngle))),
                int(round(expansion * sin(realAngle)))
            );

            // Don't go out of bounds
            if (c.x >= 0 && c.x < intermediateWidth && c.y >= 0 && c.y < intermediateHeight - 1) {
                neighbour = texelFetch(intermediateBuffer, c, 0).xyz;
                dist = distance(midDivSigma, neighbour / sigmaLocal);
                if (dist < minDist) {
                    minDist = dist;
                    minAngle = realAngle;
                }
                if (dist < thExclude) {
                    sum += neighbour;
                    totalCount++;
                }
            }
        }
        // No direction left to continue, stop averaging
        if (minDist >= thStop) {
            break;
        }
        // Keep track of the best angle
        lastMinAngle = minAngle;
    }

#ifdef PIPE_ENH
    float avgZ = sum.z / float(totalCount);
    if (radiusDenoiseF > 0.f) {
        vec3 r = nrChroma(xyPos, mid, sigmaLocal, radiusDenoiseF);
        xy = r.xy;
        avgZ = r.z;
    }
#else
    xy = sum.xy / float(totalCount);
    float avgZ = sum.z / float(totalCount);
#endif

    /**
    LUMA DENOISE AND SHARPEN
    **/
    float zDiff = 0.f;
    if (sharpenFactor > 0.f) {
        float[9] impz = load3x3z(xyPos);
        float lx = impz[0] - impz[2] + (impz[3] - impz[5]) * 2.f + impz[6] - impz[8];
        float ly = impz[0] - impz[6] + (impz[1] - impz[7]) * 2.f + impz[2] - impz[8];
        float l = sqrt(lx * lx + ly * ly);

        // Sum of difference with all pixels nearby
        float dz = mid.z * 13.f;
        for (int i = 0; i < 9; i++) {
            if (i % 2 == 0) {
                dz -= impz[i];
            } else {
                dz -= 2.f * impz[i];
            }
        }

        // Use this difference to boost pixel sharpness
        zDiff += min(sqrt(l) * 3.f, 1.f) * sharpenFactor * dz;
    } else if (sharpenFactor < 0.f) {
        zDiff += sharpenFactor * (z - avgZ);
    }

    if (lce) {
        // Local contrast enhancement
        float zBlurred = texelFetch(blurred, xyPos, 0).x;
        float zBlurDiff = z - zBlurred;
        zDiff += zBlurDiff * max(0.f, 0.35f + min(0.f, sharpenFactor));
    }

    // Histogram equalization
    float zFactor = texture(hist, vec2(z * 0.5f, 0.5f)).x;
    float zFactorDiff = z * zFactor - z;
    zDiff += zFactorDiff * pow(z, 0.5f) * histFactor;

    // Apply sharpening and local contrast increase after hist eq
    z += zDiff;

    /**
    DENOISE BY DESATURATION
    **/
#ifdef PIPE_ENH
    if (radiusDenoiseF > 0.f) {
        // Enhanced: later onset, at most half-way to D50, small luma loss
        float s = 0.5f * clamp((distxy - NR_DESAT_T0) * 1.75f, 0.f, 1.f);
        xy = mix(xy, D50xy, s);
        z *= 1.f - NR_DESAT_Z * s;
    }
#else
    if (radiusDenoise > 0) {
        // Grayshift xy based on noise level
        float shiftFactor = clamp((distxy - 0.15f) * 1.75f, 0.f, 1.f);

        // Shift towards D50 white
        xy = mix(xy, vec2(0.345703f, 0.358539f), shiftFactor);

        // Reduce z by at most a third
        z *= clamp(1.1f - shiftFactor, 0.67f, 1.f);
    }
#endif

    return vec3(xy, sigmoid(z, 0.25f));
}

vec3 xyYtoXYZ(vec3 xyY) {
    vec3 result = vec3(0.f, xyY.z, 0.f);
    if (xyY.y > 0.f) {
        result.x = xyY.x * xyY.z / xyY.y;
        result.z = (1.f - xyY.x - xyY.y) * xyY.z / xyY.y;
    }
    return clamp(result, 0.f, 1.f);
}

vec3 tonemap(vec3 rgb) {
    vec3 sorted = rgb;

    float tmp;
    int permutation = 0;

    // Sort the RGB channels by value
    if (sorted.z < sorted.y) {
        tmp = sorted.z;
        sorted.z = sorted.y;
        sorted.y = tmp;
        permutation |= 1;
    }
    if (sorted.y < sorted.x) {
        tmp = sorted.y;
        sorted.y = sorted.x;
        sorted.x = tmp;
        permutation |= 2;
    }
    if (sorted.z < sorted.y) {
        tmp = sorted.z;
        sorted.z = sorted.y;
        sorted.y = tmp;
        permutation |= 4;
    }

    vec2 minmax;
    minmax.x = sorted.x;
    minmax.y = sorted.z;

    // Apply tonemapping curve to min, max RGB channel values
    minmax = pow(minmax, vec2(3.f)) * toneMapCoeffs.x +
        pow(minmax, vec2(2.f)) * toneMapCoeffs.y +
        minmax * toneMapCoeffs.z +
        toneMapCoeffs.w;

    // Rescale middle value
    float newMid;
    if (sorted.z == sorted.x) {
        newMid = minmax.y;
    } else {
        float yprog = (sorted.y - sorted.x) / (sorted.z - sorted.x);
        newMid = minmax.x + (minmax.y - minmax.x) * yprog;
    }

    vec3 finalRGB;
    switch (permutation) {
        case 0: // b >= g >= r
            finalRGB.r = minmax.x;
            finalRGB.g = newMid;
            finalRGB.b = minmax.y;
            break;
        case 1: // g >= b >= r
            finalRGB.r = minmax.x;
            finalRGB.b = newMid;
            finalRGB.g = minmax.y;
            break;
        case 2: // b >= r >= g
            finalRGB.g = minmax.x;
            finalRGB.r = newMid;
            finalRGB.b = minmax.y;
            break;
        case 3: // g >= r >= b
            finalRGB.b = minmax.x;
            finalRGB.r = newMid;
            finalRGB.g = minmax.y;
            break;
        case 6: // r >= b >= g
            finalRGB.g = minmax.x;
            finalRGB.b = newMid;
            finalRGB.r = minmax.y;
            break;
        case 7: // r >= g >= b
            finalRGB.b = minmax.x;
            finalRGB.g = newMid;
            finalRGB.r = minmax.y;
            break;
    }
    return finalRGB;
}

// Source: https://lolengine.net/blog/2013/07/27/rgb-to-hsv-in-glsl
// All components are in the range [0…1], including hue.
vec3 rgb2hsv(vec3 c) {
    vec4 K = vec4(0.f, -1.f / 3.f, 2.f / 3.f, -1.f);
    vec4 p = mix(vec4(c.bg, K.wz), vec4(c.gb, K.xy), step(c.b, c.g));
    vec4 q = mix(vec4(p.xyw, c.r), vec4(c.r, p.yzx), step(p.x, c.r));

    float d = q.x - min(q.w, q.y);
    float e = 1.0e-10;
    return vec3(abs(q.z + (q.w - q.y) / (6.f * d + e)), d / (q.x + e), q.x);
}

// All components are in the range [0…1], including hue.
vec3 hsv2rgb(vec3 c) {
    vec4 K = vec4(1.f, 2.f / 3.f, 1.f / 3.f, 3.f);
    vec3 p = abs(fract(c.xxx + K.xyz) * 6.f - K.www);
    return c.z * mix(K.xxx, clamp(p - K.xxx, 0.f, 1.f), c.y);
}

vec3 saturate(vec3 rgb) {
    float maxv = max(max(rgb.r, rgb.g), rgb.b);
    float minv = min(min(rgb.r, rgb.g), rgb.b);
    if (maxv > minv) {
        vec3 hsv = rgb2hsv(rgb);
        // Assume saturation map is either constant or has 8+1 values, where the last wraps around
        float f = texture(saturation, vec2(hsv.x * (16.f / 18.f) + (1.f / 18.f), 0.5f)).x;
        hsv.y = sigmoid(hsv.y * f, satLimit);
        rgb = hsv2rgb(hsv);
    }
    return rgb;
}

// Apply gamma correction using sRGB gamma curve
float gammaEncode(float x) {
    return x <= 0.0031308f
        ? x * 12.92f
        : 1.055f * pow(x, 0.4166667f) - 0.055f;
}

// Apply gamma correction to each color channel in RGB pixel
vec3 gammaCorrectPixel(vec3 rgb) {
    vec3 ret;
    ret.r = gammaEncode(rgb.r);
    ret.g = gammaEncode(rgb.g);
    ret.b = gammaEncode(rgb.b);
    return ret;
}

vec3 colorGrade(vec3 c) {
    float l = dot(c, vec3(0.2126f, 0.7152f, 0.0722f));
    float wS = 1.f - smoothstep(0.f, 0.5f, l);
    float wH = smoothstep(0.5f, 1.f, l);
    float wM = max(0.f, 1.f - wS - wH);

    c += vec3(shadowLift * wS + midLift * wM + highLift * wH);
    c *= mix(vec3(1.f), shadowTint, wS);
    c *= mix(vec3(1.f), midTint, wM);
    c *= mix(vec3(1.f), highTint, wH);
    return clamp(c, 0.f, 1.f);
}

#include film

void main() {
    ivec2 xy;
    if (renderScale.x == 1.f && renderScale.y == 1.f) {
        // Keep the export on the exact integer path used before previews existed.
        xy = ivec2(gl_FragCoord.xy) + outOffset;
        xy.y += yOffset;
    } else {
        vec2 frag = gl_FragCoord.xy + vec2(0.f, float(yOffset));
        xy = ivec2(frag * renderScale) + outOffset;
    }

    // Sharpen and denoise value
    vec3 intermediate = processPatch(xy);

    // Convert to XYZ space
    vec3 XYZ = xyYtoXYZ(intermediate);

    // Convert to ProPhoto space
    vec3 proPhoto = clamp(XYZtoProPhoto * XYZ, 0.f, 1.f);

    // Convert to sRGB space
    vec3 sRGB = clamp(proPhotoToSRGB * proPhoto, 0.f, 1.f);

    // Optional channel mix, before saturation: this is where a film-like
    // spectral response (Aerochrome, IR) is applied.
    if (channelMixEnabled == 1) {
        sRGB = clamp(channelMix * sRGB, 0.f, 1.f);
    }

    // Add saturation
    sRGB = saturate(sRGB);

    // Apply tonemap after gamma correction, then the optional film-stock look.
    vec3 encoded = tonemap(gammaCorrectPixel(sRGB));
    encoded = filmEmulate(encoded, filmProfile, xy);
    if (colorGradeEnabled == 1) {
        encoded = colorGrade(encoded);
    }
    color = vec4(encoded, 1.f);
}
