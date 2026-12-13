package com.persona.android.shader

import android.content.Context
import android.graphics.Color as AndroidColor
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.util.Log
import android.view.TextureView
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.persona.android.model.PrismState
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.exp

private const val TAG = "LuminaGL"

// Every harmonic frequency multiplier on u_phase / u_wavePhase in both shaders is a multiple of 0.01,
// so wrapping modulo 200*PI (100 full 2*PI cycles) is an exact period for every sin/cos term while
// keeping float uniforms bounded forever (no fp32/mediump precision drift after hours of uptime).
private const val PHASE_WRAP = 200.0 * PI

// u_rot is multiplied by 0.65 inside LUMINA_ORB_FRAG, so wrapping at 2*PI / 0.65 is seam-free.
private const val ROT_WRAP = (2.0 * PI) / 0.65

/**
 * Shared 5-state optical physics matching /app/static/scripts/lumina.js STATE_META.
 */
private data class OpticalTarget(
    val speed: Float,
    val waveSpeed: Float,
    val intensity: Float,
    val dispersion: Float
)

private fun opticalTargetFor(state: PrismState): OpticalTarget = when (state) {
    PrismState.IDLE -> OpticalTarget(0.44f, 0.65f, 1.12f, 1.05f)
    PrismState.THINKING -> OpticalTarget(0.86f, 1.55f, 1.24f, 1.26f)
    PrismState.TOOL -> OpticalTarget(1.05f, 1.95f, 1.30f, 1.36f)
    PrismState.STREAMING -> OpticalTarget(1.42f, 2.85f, 1.36f, 1.48f)
    PrismState.LEARNING -> OpticalTarget(0.64f, 1.15f, 1.18f, 1.18f)
}

private const val FULLSCREEN_VERT = """
precision highp float;
attribute vec2 a_pos;
void main() {
  gl_Position = vec4(a_pos, 0.0, 1.0);
}
"""

/**
 * Exact GLSL ES 1.00 port of Lumina's Vitrium Opus bottom-anchored fluted-glass prism
 * from /app/static/scripts/lumina-shaders.js (u_mobile = 1.0).
 * Uses GL_FRAGMENT_PRECISION_HIGH guard so GPUs without fragment highp still compile cleanly.
 * Runs natively on OpenGL ES 2.0 inside a TextureView so Compose layers/drawers/sheets
 * composite seamlessly over it with zero z-order glitches on Android 8–15.
 */
private const val LUMINA_PRISM_FRAG = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform vec2  u_res;
uniform float u_phase;
uniform float u_wavePhase;
uniform float u_intensity;
uniform float u_dispersion;
uniform vec4  u_w1;         // idle, thinking, tool, generating
uniform float u_wLearn;     // learning
uniform float u_opacity;    // view-tuned opacity (home=0.94, chat=0.50, active=0.76)
uniform vec3  u_bg;         // background color (OLED #000000 or Lumina dark #111116)

float hash21(vec2 p) {
  p = fract(p * vec2(234.34, 435.345));
  p += dot(p, p + 34.23);
  return fract(p.x * p.y);
}

float sq(float x) { return x * x; }

vec3 lightSculpture(vec2 uv, float ph, float wph) {
  vec2 p = uv * 2.0 - 1.0;
  float ar = u_res.x / max(1.0, u_res.y);
  p.x *= ar;

  vec2 drift = vec2(sin(ph * 0.78) * 0.14 + cos(ph * 0.43) * 0.06,
                    cos(ph * 0.56) * 0.17 + sin(ph * 0.37) * 0.06);
  vec2 anchor = vec2(drift.x * 0.85, -0.58 + drift.y * 0.36);
  vec2 c = p - anchor;

  float ang = atan(c.y, abs(c.x) < 1e-5 ? 1e-5 : c.x);
  float r = length(c * vec2(0.76, 1.18));

  float warp = 0.105 * sin(ang * 2.0 + ph * 1.15) + 0.055 * cos(ang * 3.0 - ph * 0.82);
  float ring = 1.0 - smoothstep(0.018, 0.35, abs(r - (0.50 + warp)));

  float ca = cos(ph * 0.28), sa = sin(ph * 0.28);
  vec2 rc = vec2(c.x * ca - c.y * sa, c.x * sa + c.y * ca);
  float voidCut = smoothstep(-0.20, 0.24, rc.x * 0.68 + abs(rc.y + 0.06) * 0.62 - 0.05);
  float form = ring * (0.15 + 0.85 * voidCut);

  float activeEnergy = u_w1.y + u_w1.z + u_w1.w + u_wLearn * 0.7;
  float streamWave = 0.5 + 0.5 * sin(uv.x * 7.5 - wph * 2.1 + p.y * 2.2);
  float beamCoord = c.y * 1.35 + 0.10 * sin(uv.x * 4.2 - ph * 0.9);
  float beam = exp(-sq(beamCoord * 2.0)) * (0.30 + 0.70 * streamWave);
  form += beam * (0.16 + 0.36 * activeEnergy);

  vec3 cCobalt  = vec3(0.03, 0.26, 1.00);
  vec3 cCyan    = vec3(0.06, 0.90, 1.00);
  vec3 cViolet  = vec3(0.58, 0.16, 1.00);
  vec3 cMagenta = vec3(0.98, 0.14, 0.58);
  vec3 cVermil  = vec3(1.00, 0.26, 0.05);
  vec3 cAmber   = vec3(1.00, 0.64, 0.08);
  vec3 cEmerald = vec3(0.06, 0.94, 0.58);
  vec3 cWhite   = vec3(1.00, 0.98, 0.96);

  float gradY = clamp(uv.x * 1.10 + 0.22 * sin(ang + ph * 0.75), 0.0, 1.0);
  float warmTips = smoothstep(0.18, 0.74, abs(c.x) - c.y * 0.22 + 0.10 * sin(ph * 0.6));

  vec3 palIdle = mix(cCobalt, cCyan, smoothstep(0.16, 0.66, gradY));
  palIdle = mix(palIdle, cViolet, smoothstep(0.02, 0.56, c.y + 0.20 * sin(uv.x * 3.6 - ph * 0.85)) * 0.76);
  palIdle = mix(palIdle, cVermil, warmTips * 0.94);
  palIdle = mix(palIdle, cAmber, smoothstep(0.48, 0.90, abs(c.x)) * 0.58);
  palIdle = mix(palIdle, cWhite, smoothstep(0.84, 1.06, ring) * 0.60);

  vec3 palThink = mix(cViolet, cCobalt, smoothstep(0.10, 0.72, uv.x));
  palThink = mix(palThink, cCyan, smoothstep(0.30, 0.86, 0.5 + 0.5 * sin(uv.x * 5.2 - wph * 1.5)));
  palThink = mix(palThink, cMagenta, smoothstep(0.24, 0.84, abs(c.y) + 0.22 * cos(uv.x * 4.2 + wph * 1.1)));
  palThink = mix(palThink, cWhite, smoothstep(0.88, 1.14, form) * 0.52);

  vec3 palTool = mix(cVermil, cAmber, smoothstep(0.12, 0.78, 0.5 + 0.5 * cos(uv.x * 5.0 - wph * 1.6)));
  palTool = mix(palTool, cMagenta, smoothstep(0.28, 0.84, c.y + 0.20 * sin(wph * 1.2)) * 0.66);
  palTool = mix(palTool, cCyan, smoothstep(0.42, 0.92, 0.5 + 0.5 * sin(uv.x * 4.5 + wph * 1.4)) * 0.70);
  palTool = mix(palTool, cWhite, smoothstep(0.90, 1.18, form) * 0.48);

  vec3 palGen = mix(cCobalt, cCyan, smoothstep(0.05, 0.55, streamWave));
  palGen = mix(palGen, cEmerald, smoothstep(0.32, 0.86, 0.5 + 0.5 * sin(uv.x * 5.6 - wph * 1.9)));
  palGen = mix(palGen, cMagenta, smoothstep(0.36, 0.90, 0.5 + 0.5 * cos(uv.x * 6.2 - wph * 1.6)) * 0.82);
  palGen = mix(palGen, cAmber, warmTips * 0.62);
  palGen = mix(palGen, cWhite, smoothstep(0.88, 1.16, form) * 0.54);

  vec3 palLearn = mix(cEmerald, cCyan, smoothstep(0.15, 0.75, gradY));
  palLearn = mix(palLearn, cViolet, smoothstep(0.20, 0.80, c.y + 0.15 * sin(ph)) * 0.68);
  palLearn = mix(palLearn, cAmber, smoothstep(0.42, 0.90, abs(c.x)) * 0.60);

  vec3 pal =
    palIdle  * u_w1.x +
    palThink * u_w1.y +
    palTool  * u_w1.z +
    palGen   * u_w1.w +
    palLearn * u_wLearn;

  float edgeBar = exp(-sq((uv.y - 0.03) * 16.0)) * (0.45 + 0.55 * sin(uv.x * 3.6 - wph * 0.9));
  pal += mix(cVermil, cCyan, 0.5 + 0.5 * sin(uv.x * 2.6 - ph * 0.8)) * edgeBar * 0.55;

  vec3 outCol = pal * (form * 1.32 * u_intensity + edgeBar * 0.24);
  return outCol / (1.0 + outCol * 0.38);
}

void main() {
  vec2 uv = gl_FragCoord.xy / max(u_res, vec2(1.0));

  float botFade = 1.0 - smoothstep(0.16, 0.68, uv.y);
  float sideSoft = 0.78 + 0.22 * smoothstep(0.0, 0.14, uv.x) * (1.0 - smoothstep(0.86, 1.0, uv.x));
  float glassEnvelope = botFade * sideSoft;

  float ribPx = clamp(u_res.x / 22.0, 18.0, 64.0);
  float cellU = fract(gl_FragCoord.x / ribPx);
  float u = cellU * 2.0 - 1.0;

  float nx = clamp(u, -0.985, 0.985);
  float nz = sqrt(max(0.015, 1.0 - nx * nx));

  float dispStrength = 0.036 * u_dispersion;
  float dx = (nx / (nz + 0.34)) * dispStrength;
  float dy = (nx * nx - 0.5) * 0.016 * u_dispersion;

  vec3 sR = lightSculpture(vec2(uv.x - dx * 1.38, uv.y + dy * 1.12), u_phase, u_wavePhase);
  vec3 sG = lightSculpture(vec2(uv.x - dx * 1.00, uv.y + dy * 1.00), u_phase, u_wavePhase);
  vec3 sB = lightSculpture(vec2(uv.x - dx * 0.62, uv.y + dy * 0.88), u_phase, u_wavePhase);
  vec3 col = vec3(sR.r, sG.g, sB.b);

  float seam = smoothstep(0.0, 0.095, cellU) * (1.0 - smoothstep(0.905, 1.0, cellU));
  col *= (0.08 + 0.92 * seam);
  col *= (0.70 + 0.30 * nz);

  float spec = exp(-sq((cellU - 0.83) * 19.0)) * (0.08 + 0.28 * length(col));
  float darkGroove = exp(-sq((cellU - 0.03) * 34.0));
  col += vec3(0.92, 0.96, 1.0) * spec;
  col *= (1.0 - 0.78 * darkGroove);

  float emptyGlassRim = exp(-sq((cellU - 0.84) * 24.0)) * 0.038 * botFade;
  col += vec3(0.75, 0.86, 1.0) * emptyGlassRim;

  float luma = max(col.r, max(col.g, col.b));
  float grainSeed = mod(floor(u_phase * 24.0), 4096.0);
  float grain = (hash21(gl_FragCoord.xy + grainSeed) - 0.5) * 0.045 * smoothstep(0.02, 0.28, luma);
  col = max(col + grain, 0.0);

  col *= glassEnvelope * u_opacity;
  float alpha = clamp(max(luma * 1.25, emptyGlassRim * 3.0) * glassEnvelope * u_opacity, 0.0, 1.0);
  vec3 outRgb = clamp(u_bg * (1.0 - alpha * 0.45) + col, 0.0, 1.0);
  gl_FragColor = vec4(outRgb, 1.0);
}
"""

/**
 * Exact GLSL ES 1.00 port of Persona's live Chromatic Meniscus Orb logo shader
 * from /app/static/scripts/lumina-shaders.js (5-state Cauchy 7-band radial dispersion
 * with pitch-black hollow core, pinch flares, and organic undulating meniscus).
 */
private const val LUMINA_ORB_FRAG = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif

uniform vec2  u_res;
uniform float u_phase;
uniform float u_wavePhase;
uniform float u_pulse;
uniform float u_rot;
uniform vec4  u_w1;
uniform float u_wLearn;

float sq(float x) { return x * x; }

float safeAtan(float y, float x) {
  return atan(y, abs(x) < 1e-5 ? 1e-5 : x);
}

vec3 luminaSpectrumIdle(float s) {
  vec3 cRuby   = vec3(0.76, 0.03, 0.03);
  vec3 cVermil = vec3(1.00, 0.24, 0.04);
  vec3 cAmber  = vec3(1.00, 0.68, 0.06);
  vec3 cGold   = vec3(0.96, 0.94, 0.14);
  vec3 cGreen  = vec3(0.14, 0.96, 0.42);
  vec3 cCyan   = vec3(0.05, 0.90, 1.00);
  vec3 cCobalt = vec3(0.04, 0.26, 1.00);
  vec3 cViolet = vec3(0.42, 0.10, 0.96);
  vec3 c = mix(cRuby, cVermil, smoothstep(0.00, 0.12, s));
  c = mix(c, cAmber,  smoothstep(0.10, 0.24, s));
  c = mix(c, cGold,   smoothstep(0.22, 0.34, s));
  c = mix(c, cGreen,  smoothstep(0.32, 0.46, s));
  c = mix(c, cCyan,   smoothstep(0.44, 0.62, s));
  c = mix(c, cCobalt, smoothstep(0.60, 0.82, s));
  c = mix(c, cViolet, smoothstep(0.80, 1.00, s));
  return c;
}

vec3 luminaSpectrumThink(float s, float ang, float wph) {
  vec3 cMagenta = vec3(0.98, 0.12, 0.62);
  vec3 cViolet  = vec3(0.58, 0.14, 1.00);
  vec3 cCyan    = vec3(0.06, 0.92, 1.00);
  vec3 cCobalt  = vec3(0.04, 0.24, 1.00);
  vec3 cDeepV   = vec3(0.30, 0.06, 0.88);
  float lobe = 0.5 + 0.5 * sin(2.0 * ang - wph * 1.45);
  vec3 inner = mix(cViolet, cMagenta, 0.35 + 0.65 * lobe);
  vec3 mid   = mix(cCyan, vec3(0.58, 0.96, 1.00), 0.35 * (1.0 - lobe));
  vec3 c = mix(inner, mid, smoothstep(0.10, 0.44, s));
  c = mix(c, cCobalt, smoothstep(0.46, 0.78, s));
  c = mix(c, cDeepV,  smoothstep(0.76, 1.00, s));
  return c;
}

vec3 luminaSpectrumTool(float s, float ang, float wph) {
  vec3 cCrimson = vec3(0.92, 0.06, 0.02);
  vec3 cVermil  = vec3(1.00, 0.26, 0.04);
  vec3 cAmber   = vec3(1.00, 0.64, 0.06);
  vec3 cGold    = vec3(1.00, 0.92, 0.32);
  vec3 cMagenta = vec3(0.98, 0.14, 0.56);
  vec3 cCyan    = vec3(0.06, 0.94, 1.00);
  float counterArc = smoothstep(0.25, 0.92, 0.5 + 0.5 * sin(ang * 2.0 + wph * 1.8));
  vec3 c = mix(cCrimson, cVermil, smoothstep(0.00, 0.16, s));
  c = mix(c, cAmber,   smoothstep(0.14, 0.34, s));
  c = mix(c, cGold,    smoothstep(0.30, 0.48, s));
  c = mix(c, mix(cVermil, cMagenta, 0.68), smoothstep(0.48, 0.72, s));
  vec3 outer = mix(cMagenta * 0.75, cCyan, 0.28 + 0.72 * counterArc);
  c = mix(c, outer, smoothstep(0.68, 0.96, s));
  return c;
}

vec3 luminaSpectrumStream(float s, float ang, float wph) {
  vec3 cAmber   = vec3(1.00, 0.62, 0.08);
  vec3 cMagenta = vec3(1.00, 0.14, 0.58);
  vec3 cCyan    = vec3(0.05, 0.92, 1.00);
  vec3 cEmerald = vec3(0.06, 0.98, 0.56);
  vec3 cCobalt  = vec3(0.06, 0.28, 1.00);
  float comet = 0.5 + 0.5 * cos(ang - wph * 2.55);
  float wake  = 0.5 + 0.5 * sin(ang * 2.0 - wph * 3.10 + s * 2.6);
  vec3 inner = mix(cMagenta, cAmber, 0.52 * wake);
  inner = mix(inner, cEmerald, 0.65 * comet);
  vec3 mid   = mix(cMagenta, cCyan, 0.35 + 0.65 * comet);
  vec3 outer = mix(cCobalt, cMagenta, 0.45 + 0.55 * (1.0 - comet));
  vec3 c = mix(inner, mid, smoothstep(0.06, 0.42, s));
  c = mix(c, outer, smoothstep(0.46, 0.88, s));
  return c;
}

vec3 luminaSpectrumLearn(float s, float ang, float wph) {
  vec3 cEmerald = vec3(0.04, 0.96, 0.54);
  vec3 cTeal    = vec3(0.04, 0.82, 0.78);
  vec3 cCyan    = vec3(0.08, 0.68, 0.96);
  vec3 cViolet  = vec3(0.56, 0.20, 1.00);
  vec3 cGold    = vec3(1.00, 0.78, 0.16);
  float shimmer = 0.5 + 0.5 * sin(ang * 2.0 + wph * 0.75);
  vec3 c = mix(cEmerald, cTeal, smoothstep(0.00, 0.34, s));
  c = mix(c, cCyan,   smoothstep(0.32, 0.60, s));
  c = mix(c, cViolet, smoothstep(0.58, 0.92, s));
  c = mix(c, cGold,   smoothstep(0.08, 0.26, s) * (1.0 - smoothstep(0.28, 0.48, s)) * shimmer * 0.58);
  return c;
}

vec3 evalLuminaPalette(float s, float ang, float wph, vec4 sw, float wLearn) {
  return luminaSpectrumIdle(s)               * sw.x
       + luminaSpectrumThink(s, ang, wph)    * sw.y
       + luminaSpectrumTool(s, ang, wph)     * sw.z
       + luminaSpectrumStream(s, ang, wph)   * sw.w
       + luminaSpectrumLearn(s, ang, wph)    * wLearn;
}

vec3 evalLuminaRimTint(vec4 sw, float wLearn) {
  return vec3(0.30, 0.42, 0.76) * sw.x
       + vec3(0.58, 0.34, 1.00) * sw.y
       + vec3(1.00, 0.52, 0.24) * sw.z
       + vec3(0.18, 0.92, 0.96) * sw.w
       + vec3(0.18, 0.92, 0.68) * wLearn;
}

vec3 evalLuminaHotTint(vec4 sw, float wLearn) {
  return vec3(1.00, 0.95, 0.86) * sw.x
       + vec3(0.84, 0.82, 1.00) * sw.y
       + vec3(1.00, 0.84, 0.52) * sw.z
       + vec3(0.76, 1.00, 0.96) * sw.w
       + vec3(0.78, 1.00, 0.88) * wLearn;
}

vec4 evalMeniscus(float ang, float ph, float wph, vec4 sw, float wLearn) {
  float i1 = 1.0 * ang - 0.50 * ph + 0.35;
  float i2 = 2.0 * ang + 0.76 * ph - 1.15;
  float i3 = 3.0 * ang - 1.08 * wph + 1.40;
  float i4 = 4.0 * ang + 1.42 * wph - 2.10;
  float i5 = 5.0 * ang - 1.85 * wph + 0.65;
  float wIdle  = 0.030 * sin(i1) + 0.028 * sin(i2) + 0.019 * sin(i3) + 0.0095 * sin(i4) + 0.0042 * sin(i5);
  float dwIdle = 0.030 * cos(i1) + 0.056 * cos(i2) + 0.057 * cos(i3) + 0.0380 * cos(i4) + 0.0210 * cos(i5);
  float fanIdle = 0.50 * sin(ang - 0.42 * ph + 2.15) + 0.34 * sin(2.0 * ang + 0.68 * ph + 0.75) + 0.16 * sin(3.0 * ang - 0.94 * wph - 0.60);
  float swIdle = 0.50 + 0.30 * sin(2.0 * ang - 0.82 * ph + 1.05) + 0.20 * sin(3.0 * ang + 1.18 * wph - 0.75);

  float th2 = 2.0 * ang - 1.65 * wph + 0.40;
  float th3 = 3.0 * ang + 1.15 * wph - 0.80;
  float th4 = 4.0 * ang - 2.10 * ph + 1.30;
  float wThink  = 0.060 * sin(th2) + 0.022 * sin(th3) + 0.012 * sin(th4);
  float dwThink = 0.120 * cos(th2) + 0.066 * cos(th3) + 0.048 * cos(th4);
  float fanThink = 0.70 * sin(2.0 * ang - 1.65 * wph + 1.6) + 0.30 * cos(3.0 * ang + 1.15 * wph);
  float swThink = 0.16 + 0.84 * pow(max(0.5 + 0.5 * cos(2.0 * ang - 1.65 * wph), 0.0001), 2.2);

  float beat = pow(max(0.5 + 0.5 * sin(wph * 2.4), 0.0001), 3.0);
  float tl3 = 3.0 * ang - 1.95 * wph;
  float tl6 = 6.0 * ang - 3.90 * wph + 0.55;
  float wTool  = 0.032 * sin(tl3) + 0.012 * sin(tl6) + 0.024 * (beat - 0.30);
  float dwTool = 0.096 * cos(tl3) + 0.072 * cos(tl6);
  float fanTool = -0.35 + 0.65 * cos(3.0 * ang - 1.95 * wph);
  float swTool = 0.14 + 0.86 * pow(max(0.5 + 0.5 * sin(3.0 * ang - 1.95 * wph), 0.0001), 3.4);

  float st1 = 1.0 * ang - 2.55 * wph;
  float st2 = 2.0 * ang - 3.30 * wph + 1.10;
  float st4 = 4.0 * ang - 4.80 * wph - 0.70;
  float st6 = 6.0 * ang - 6.10 * wph + 0.40;
  float wStrm  = 0.046 * sin(st1) + 0.036 * sin(st2) + 0.022 * sin(st4) + 0.011 * sin(st6);
  float dwStrm = 0.046 * cos(st1) + 0.072 * cos(st2) + 0.088 * cos(st4) + 0.066 * cos(st6);
  float fanStrm = 0.65 * sin(2.0 * ang - 3.30 * wph + 1.2) + 0.35 * cos(1.0 * ang - 2.55 * wph);
  float swStrm = 0.20 + 0.55 * pow(max(0.5 + 0.5 * cos(ang - 2.55 * wph), 0.0001), 1.8)
               + 0.30 * pow(max(0.5 + 0.5 * sin(3.0 * ang - 4.10 * wph), 0.0001), 2.0);

  float breath = sin(ph * 1.15);
  float ln2 = 2.0 * ang + 0.40 * ph;
  float wLearnV  = 0.030 * breath + 0.010 * sin(ln2);
  float dwLearnV = 0.020 * cos(ln2);
  float fanLearn = 0.55 * breath + 0.25 * cos(2.0 * ang + 0.40 * ph);
  float swLearn  = 0.56 + 0.28 * (0.5 + 0.5 * breath) + 0.14 * sin(2.0 * ang + 0.40 * ph);

  float w   = wIdle * sw.x + wThink * sw.y + wTool * sw.z + wStrm * sw.w + wLearnV * wLearn;
  float dw  = dwIdle * sw.x + dwThink * sw.y + dwTool * sw.z + dwStrm * sw.w + dwLearnV * wLearn;
  float fan = fanIdle * sw.x + fanThink * sw.y + fanTool * sw.z + fanStrm * sw.w + fanLearn * wLearn;
  float swl = swIdle * sw.x + swThink * sw.y + swTool * sw.z + swStrm * sw.w + swLearn * wLearn;
  return vec4(w, dw, fan, clamp(swl, 0.0, 1.0));
}

void main() {
  float minDim = max(min(u_res.x, u_res.y), 1.0);
  vec2 p = (gl_FragCoord.xy - 0.5 * u_res) / (0.465 * minDim);
  float r = length(p);
  float ang = safeAtan(p.y, p.x) + u_rot * 0.65;

  vec4 swRaw = max(u_w1, vec4(0.0));
  float wLRaw = max(u_wLearn, 0.0);
  float swSum = swRaw.x + swRaw.y + swRaw.z + swRaw.w + wLRaw;
  vec4 sw = swSum > 1e-4 ? (swRaw / swSum) : vec4(1.0, 0.0, 0.0, 0.0);
  float wLearn = swSum > 1e-4 ? (wLRaw / swSum) : 0.0;

  float smallBoost = 1.0 - smoothstep(20.0, 96.0, minDim);
  float edgeAA = max(0.0055, 1.55 / minDim);
  float orbAlpha = 1.0 - smoothstep(1.0 - edgeAA, 1.0 + edgeAA, r);
  if (orbAlpha <= 0.0005) {
    gl_FragColor = vec4(0.0);
    return;
  }

  vec4 mWave = evalMeniscus(ang, u_phase, u_wavePhase, sw, wLearn);
  float wOff  = mWave.x;
  float dw    = mWave.y;
  float fan   = mWave.z;
  float swell = mWave.w;

  float pClamped = clamp(u_pulse, 0.0, 1.0);
  float pTravel = (1.0 - pClamped) * 10.5;
  float pulseWave = pClamped * (
      0.022 * sin(3.0 * ang - pTravel - u_phase * 3.0)
    + 0.013 * cos(5.0 * ang + pTravel * 1.3 + u_wavePhase * 2.0)
  );
  float pulseSurge = pClamped * (0.55 + 0.45 * sin(2.0 * ang - pTravel * 1.4));

  float baseR0 = 0.772 - 0.010 * sw.y + 0.026 * sw.z - 0.018 * sw.w - 0.014 * wLearn - 0.068 * smallBoost;
  float r0 = clamp(baseR0 + wOff + pulseWave, 0.62, 0.878);

  float rWall = 0.974;
  float room = max(0.066, rWall - r0);
  float pinch = clamp((0.212 - room) / 0.115, 0.0, 1.0);
  float slopeFocus = clamp(abs(dw) * 3.6, 0.0, 1.0);

  float dispSpan = room * (0.85 + 0.15 * fan + 0.08 * sw.y - 0.14 * sw.z + 0.14 * sw.w + 0.06 * wLearn + 0.08 * smallBoost + 0.14 * pClamped);
  float wallContain = 1.0 - smoothstep(0.942, 0.985, r);

  float thinkOrb  = sw.y * pow(max(0.5 + 0.5 * cos(2.0 * ang - u_wavePhase * 1.55), 0.0001), 4.0);
  float toolSpark = sw.z * pow(max(0.5 + 0.5 * sin(3.0 * ang - u_wavePhase * 1.85), 0.0001), 6.0);
  float streamJet = sw.w * pow(max(0.5 + 0.5 * cos(ang - u_wavePhase * 2.35), 0.0001), 3.0);
  float learnGlow = wLearn * (0.5 + 0.5 * sin(u_phase * 1.15 - r * 7.0));

  float arcMod = mix(0.58, 1.34, smoothstep(0.08, 0.92, swell));
  float causticEnergy = arcMod * (0.86 + 0.64 * pinch + 0.40 * slopeFocus
                      + 0.46 * thinkOrb + 0.55 * toolSpark + 0.48 * streamJet + 0.24 * learnGlow + 0.58 * pulseSurge)
                      + 0.30 * smallBoost;

  vec3 lin = vec3(0.0);
  for (int i = 0; i < 7; i++) {
    float u = float(i) / 6.0;
    float uCauchy = 0.80 * u + 0.20 * sq(u);
    float foldSpeed = mix(1.3, 2.2, sw.w);
    float foldShift = (0.011 + 0.008 * sw.w + 0.005 * sw.y) * u * sin(2.0 * ang - foldSpeed * u_wavePhase + 1.15 * fan);
    float rPeak = r0 + (0.02 + 0.87 * uCauchy) * dispSpan + foldShift;

    float d = r - rPeak;
    float baseSig = dispSpan * (0.110 + 0.118 * u + 0.048 * smallBoost);
    float sig = baseSig * (1.0 - 0.22 * pinch - 0.12 * sw.z);
    float sigSide = d < 0.0 ? (sig * (0.60 + 0.20 * u)) : (sig * (1.00 + 0.38 * u));
    float band = exp(-sq(d / max(sigSide, 0.008)));

    float innerGate = smoothstep(r0 - 0.038 - 0.015 * smallBoost, r0 + 0.004, r);
    float contain = mix(1.0, wallContain, smoothstep(0.32, 0.84, u));
    vec3 bandCol = evalLuminaPalette(u, ang, u_wavePhase, sw, wLearn);

    lin += bandCol * (band * innerGate * contain * causticEnergy * 0.54);
  }

  float rCrest = r0 + (0.34 + 0.06 * pinch) * dispSpan;
  float crestSig = max(0.010, dispSpan * (0.125 - 0.030 * pinch + 0.03 * smallBoost));
  float crestBand = exp(-sq((r - rCrest) / crestSig));
  float hotDrive = clamp(0.56 * pinch + 0.42 * slopeFocus + 0.40 * smoothstep(0.45, 0.98, swell)
                 + 0.60 * pulseSurge + 0.48 * thinkOrb + 0.62 * toolSpark + 0.46 * streamJet, 0.0, 1.50);
  float hotCurve = sq(hotDrive) * smoothstep(0.18, 0.85, hotDrive);
  vec3 hotTint = evalLuminaHotTint(sw, wLearn);
  lin += hotTint * (crestBand * hotCurve * 1.08 * wallContain);

  float rInnerFilament = r0 + 0.16 * dispSpan;
  float filBand = exp(-sq((r - rInnerFilament) / max(0.009, dispSpan * 0.095)));
  vec3 filTint = vec3(1.00, 0.68, 0.22) * (sw.x + sw.z * 1.4)
               + vec3(0.74, 0.34, 1.00) * sw.y
               + vec3(0.08, 0.98, 0.68) * (sw.w + wLearn);
  lin += filTint * (filBand * (sq(pinch) * 0.55 + toolSpark * 0.50 + thinkOrb * 0.35));

  float toolCyan = exp(-sq((r - (r0 + 0.82 * dispSpan)) / 0.022)) * wallContain * sw.z
                 * pow(max(0.5 + 0.5 * sin(3.0 * ang + u_wavePhase * 2.1 + 1.5), 0.0001), 3.0);
  lin += vec3(0.06, 0.96, 1.00) * toolCyan * 0.85;

  float lr1 = 0.77 - fract(u_phase * 0.34) * 0.18;
  float lr2 = 0.77 - fract(u_phase * 0.34 + 0.5) * 0.18;
  float lrFade1 = sin(fract(u_phase * 0.34) * 3.14159265);
  float lrFade2 = sin(fract(u_phase * 0.34 + 0.5) * 3.14159265);
  float learnRipple = (exp(-sq((r - lr1) / 0.020)) * lrFade1 + exp(-sq((r - lr2) / 0.020)) * lrFade2)
                    * smoothstep(0.54, 0.62, r) * (1.0 - smoothstep(0.75, 0.82, r)) * wLearn;
  lin += mix(vec3(0.06, 0.96, 0.60), vec3(0.96, 0.78, 0.24), 0.25) * learnRipple * 0.62;

  float rGhost = r0 - 0.056 - 0.015 * fan;
  float ghostBand = exp(-sq((r - rGhost) / max(0.036, 0.044 + 0.010 * smallBoost)));
  float ghostMask = smoothstep(0.50, 0.65, r) * (1.0 - smoothstep(r0 - 0.010, r0 + 0.020, r));
  vec3 ghostCol = evalLuminaRimTint(sw, wLearn) * 0.15;
  lin += ghostCol * (ghostBand * ghostMask * (0.72 + 0.35 * (1.0 - pinch)));

  float rimCenter = 0.986 - 0.006 * smallBoost;
  float rimWidth = max(0.0075, 0.0092 + 0.010 * smallBoost);
  float rimProfile = exp(-sq((r - rimCenter) / rimWidth));
  float rimSheen = 0.54 + 0.38 * cos(2.0 * ang - 0.85 * u_wavePhase + 0.85) + 0.34 * pinch + 0.38 * pClamped;
  vec3 rimTint = mix(evalLuminaRimTint(sw, wLearn), vec3(0.86, 0.94, 1.00), clamp(0.28 * pinch, 0.0, 1.0));
  lin += rimTint * (rimProfile * rimSheen * (0.82 + 0.52 * smallBoost));

  vec3 linPos = max(lin, vec3(0.0));
  vec3 col = (linPos * (1.08 + 0.26 * linPos)) / (1.0 + 0.86 * linPos);
  col = clamp(col, 0.0, 1.0);

  float outA = clamp(orbAlpha, 0.0, 1.0);
  gl_FragColor = vec4(col * outA, outA);
}
"""

/**
 * Self-contained OpenGL ES 2.0 TextureView host with lifecycle pause/resume,
 * safe EGL teardown (joining GL thread before SurfaceTexture release), and
 * strict RGBA8888 config selection for transparent alpha compositing.
 */
private class ShaderTextureView(
    context: Context,
    private val fragmentSource: String,
    private val transparentClear: Boolean
) : TextureView(context), TextureView.SurfaceTextureListener {

    val targetState = AtomicReference(PrismState.IDLE)
    @Volatile var targetOpacity: Float = 0.88f
    @Volatile var clearBgColor: Int = AndroidColor.BLACK
    @Volatile var pulseRequest: Float = 0f

    private var renderThread: GlRenderThread? = null
    @Volatile private var pausedByLifecycle = false
    @Volatile private var viewVisible = true
    @Volatile private var windowVisible = true

    init {
        isOpaque = !transparentClear
        surfaceTextureListener = this
    }

    private fun computeEffectivePaused(): Boolean =
        pausedByLifecycle || !viewVisible || !windowVisible

    fun setLifecyclePaused(paused: Boolean) {
        pausedByLifecycle = paused
        renderThread?.setPaused(computeEffectivePaused())
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        viewVisible = visibility == VISIBLE
        renderThread?.setPaused(computeEffectivePaused())
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisible = visibility == VISIBLE
        renderThread?.setPaused(computeEffectivePaused())
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        stopRenderThread(waitForExit = true)
        val thread = GlRenderThread(
            surface = surface,
            initialWidth = width,
            initialHeight = height,
            fragmentSource = fragmentSource,
            transparentClear = transparentClear,
            stateRef = targetState,
            opacityProvider = { targetOpacity },
            bgColorProvider = { clearBgColor },
            pulseConsumer = {
                val p = pulseRequest
                if (p > 0f) pulseRequest = 0f
                p
            }
        )
        thread.setPaused(computeEffectivePaused())
        renderThread = thread
        thread.start()
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        renderThread?.updateSize(width, height)
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        // Join briefly so EGL destroys the window surface before Android frees SurfaceTexture
        stopRenderThread(waitForExit = true)
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    fun stopRenderThread(waitForExit: Boolean = false) {
        val t = renderThread
        renderThread = null
        if (t != null) {
            t.requestStop()
            if (waitForExit && Thread.currentThread() !== t) {
                try {
                    t.join(350L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }
    }
}

private class GlRenderThread(
    private val surface: SurfaceTexture,
    initialWidth: Int,
    initialHeight: Int,
    private val fragmentSource: String,
    private val transparentClear: Boolean,
    private val stateRef: AtomicReference<PrismState>,
    private val opacityProvider: () -> Float,
    private val bgColorProvider: () -> Int,
    private val pulseConsumer: () -> Float
) : Thread("LuminaGL") {

    private val running = AtomicBoolean(true)
    private val pauseLock = Object()
    @Volatile private var paused = false
    @Volatile private var width = initialWidth.coerceAtLeast(1)
    @Volatile private var height = initialHeight.coerceAtLeast(1)
    @Volatile private var sizeDirty = true

    private data class EglResources(
        val display: EGLDisplay,
        val context: EGLContext,
        val eglSurface: EGLSurface,
        val program: Int,
        val aPos: Int,
        val uRes: Int,
        val uPhase: Int,
        val uWavePhase: Int,
        val uIntensity: Int,
        val uDispersion: Int,
        val uW1: Int,
        val uWLearn: Int,
        val uOpacity: Int,
        val uBg: Int,
        val uPulse: Int,
        val uRot: Int
    )

    fun updateSize(w: Int, h: Int) {
        val nw = w.coerceAtLeast(1)
        val nh = h.coerceAtLeast(1)
        if (nw != width || nh != height) {
            width = nw
            height = nh
            sizeDirty = true
        }
    }

    fun setPaused(isPaused: Boolean) {
        synchronized(pauseLock) {
            paused = isPaused
            if (!isPaused) {
                pauseLock.notifyAll()
            }
        }
    }

    fun requestStop() {
        running.set(false)
        synchronized(pauseLock) {
            paused = false
            pauseLock.notifyAll()
        }
        interrupt()
    }

    private fun initEgl(): EglResources? {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) return null
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null

        val config = chooseRgba8888Config(display, requireAlpha = transparentClear) ?: return null
        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        val context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        if (context == EGL14.EGL_NO_CONTEXT) return null

        val surfAttribs = intArrayOf(EGL14.EGL_NONE)
        val eglSurface = EGL14.eglCreateWindowSurface(display, config, surface, surfAttribs, 0)
        if (eglSurface == EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroyContext(display, context)
            return null
        }

        if (!EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) {
            EGL14.eglDestroySurface(display, eglSurface)
            EGL14.eglDestroyContext(display, context)
            return null
        }
        EGL14.eglSwapInterval(display, 1)

        val program = linkProgram(FULLSCREEN_VERT, fragmentSource)
        if (program == 0) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, eglSurface)
            EGL14.eglDestroyContext(display, context)
            return null
        }

        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glColorMask(true, true, true, true)
        sizeDirty = true

        return EglResources(
            display = display,
            context = context,
            eglSurface = eglSurface,
            program = program,
            aPos = GLES20.glGetAttribLocation(program, "a_pos"),
            uRes = GLES20.glGetUniformLocation(program, "u_res"),
            uPhase = GLES20.glGetUniformLocation(program, "u_phase"),
            uWavePhase = GLES20.glGetUniformLocation(program, "u_wavePhase"),
            uIntensity = GLES20.glGetUniformLocation(program, "u_intensity"),
            uDispersion = GLES20.glGetUniformLocation(program, "u_dispersion"),
            uW1 = GLES20.glGetUniformLocation(program, "u_w1"),
            uWLearn = GLES20.glGetUniformLocation(program, "u_wLearn"),
            uOpacity = GLES20.glGetUniformLocation(program, "u_opacity"),
            uBg = GLES20.glGetUniformLocation(program, "u_bg"),
            uPulse = GLES20.glGetUniformLocation(program, "u_pulse"),
            uRot = GLES20.glGetUniformLocation(program, "u_rot")
        )
    }

    private fun destroyEgl(res: EglResources?) {
        if (res == null) return
        if (res.program != 0) {
            runCatching { GLES20.glDeleteProgram(res.program) }
        }
        if (res.display != EGL14.EGL_NO_DISPLAY) {
            runCatching {
                EGL14.eglMakeCurrent(
                    res.display,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT
                )
            }
            if (res.eglSurface != EGL14.EGL_NO_SURFACE) {
                runCatching { EGL14.eglDestroySurface(res.display, res.eglSurface) }
            }
            if (res.context != EGL14.EGL_NO_CONTEXT) {
                runCatching { EGL14.eglDestroyContext(res.display, res.context) }
            }
            // Never call eglTerminate(display): EGL_DEFAULT_DISPLAY is process-wide and shared
            // with other TextureViews (Backdrop + Orb) and HWUI/Compose.
        }
    }

    override fun run() {
        var egl: EglResources? = null

        try {
            val verts = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, -1f, 1f, 1f, -1f, 1f, 1f)
            val quadBuffer: FloatBuffer = ByteBuffer.allocateDirect(verts.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .put(verts)
            quadBuffer.position(0)

            egl = initEgl() ?: return

            var lastNanos = System.nanoTime()
            var phase = 1.4
            var wavePhase = 0.0
            var rot = 0.0
            var pulse = 0f
            var wIdle = 1f
            var wThink = 0f
            var wTool = 0f
            var wStream = 0f
            var wLearn = 0f
            var curSpeed = 0.44f
            var curWave = 0.65f
            var curIntensity = 1.12f
            var curDispersion = 1.05f
            var curOpacity = opacityProvider()
            var consecutiveRecoveries = 0

            while (running.get()) {
                var resumedFromPause = false
                if (paused) {
                    // Detach EGL context while backgrounded so SurfaceFlinger/HWUI stays unobstructed
                    egl?.let { cur ->
                        runCatching {
                            EGL14.eglMakeCurrent(
                                cur.display,
                                EGL14.EGL_NO_SURFACE,
                                EGL14.EGL_NO_SURFACE,
                                EGL14.EGL_NO_CONTEXT
                            )
                        }
                    }
                    synchronized(pauseLock) {
                        while (paused && running.get()) {
                            resumedFromPause = true
                            try {
                                pauseLock.wait()
                            } catch (_: InterruptedException) {
                                break
                            }
                        }
                    }
                }
                if (!running.get()) break

                var cur = egl
                if (cur == null || resumedFromPause) {
                    lastNanos = System.nanoTime()
                    sizeDirty = true
                    if (cur != null) {
                        val reattached = EGL14.eglGetCurrentContext() == cur.context ||
                            EGL14.eglMakeCurrent(cur.display, cur.eglSurface, cur.eglSurface, cur.context)
                        if (!reattached) {
                            Log.w(TAG, "EGL context lost during pause; recreating")
                            destroyEgl(cur)
                            egl = initEgl()
                            cur = egl
                            if (cur == null) break
                        }
                    } else {
                        egl = initEgl()
                        cur = egl
                        if (cur == null) break
                    }
                }

                val frameStart = System.nanoTime()
                val dt = ((frameStart - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNanos = frameStart

                val st = stateRef.get()
                val meta = opticalTargetFor(st)
                val k = (1.0 - exp((-dt * 2.4).toDouble())).toFloat()

                wIdle += ((if (st == PrismState.IDLE) 1f else 0f) - wIdle) * k
                wThink += ((if (st == PrismState.THINKING) 1f else 0f) - wThink) * k
                wTool += ((if (st == PrismState.TOOL) 1f else 0f) - wTool) * k
                wStream += ((if (st == PrismState.STREAMING) 1f else 0f) - wStream) * k
                wLearn += ((if (st == PrismState.LEARNING) 1f else 0f) - wLearn) * k

                curSpeed += (meta.speed - curSpeed) * k
                curWave += (meta.waveSpeed - curWave) * k
                curIntensity += (meta.intensity - curIntensity) * k
                curDispersion += (meta.dispersion - curDispersion) * k
                curOpacity += (opacityProvider() - curOpacity) * k

                // Seam-free bounded phase accumulation (prevents mediump/fp32 drift over long uptime)
                phase = (phase + dt.toDouble() * curSpeed.toDouble()) % PHASE_WRAP
                wavePhase = (wavePhase + dt.toDouble() * curWave.toDouble()) % PHASE_WRAP
                val rotRate = 0.03 * wIdle + 0.14 * wThink + 0.18 * wTool + 0.26 * wStream + 0.09 * wLearn
                rot = (rot + dt.toDouble() * rotRate) % ROT_WRAP

                val reqPulse = pulseConsumer()
                if (reqPulse > 0f) pulse = maxOf(pulse, reqPulse)
                pulse *= exp((-dt * 3.2).toDouble()).toFloat()
                if (pulse < 0.001f) pulse = 0f

                val w = width
                val h = height
                if (sizeDirty) {
                    sizeDirty = false
                    GLES20.glViewport(0, 0, w, h)
                }

                if (transparentClear) {
                    GLES20.glClearColor(0f, 0f, 0f, 0f)
                } else {
                    val c = bgColorProvider()
                    GLES20.glClearColor(
                        AndroidColor.red(c) / 255f,
                        AndroidColor.green(c) / 255f,
                        AndroidColor.blue(c) / 255f,
                        1f
                    )
                }
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

                GLES20.glUseProgram(cur.program)
                if (cur.uRes >= 0) GLES20.glUniform2f(cur.uRes, w.toFloat(), h.toFloat())
                if (cur.uPhase >= 0) GLES20.glUniform1f(cur.uPhase, phase.toFloat())
                if (cur.uWavePhase >= 0) GLES20.glUniform1f(cur.uWavePhase, wavePhase.toFloat())
                if (cur.uIntensity >= 0) GLES20.glUniform1f(cur.uIntensity, curIntensity)
                if (cur.uDispersion >= 0) GLES20.glUniform1f(cur.uDispersion, curDispersion)
                if (cur.uW1 >= 0) GLES20.glUniform4f(cur.uW1, wIdle, wThink, wTool, wStream)
                if (cur.uWLearn >= 0) GLES20.glUniform1f(cur.uWLearn, wLearn)
                if (cur.uOpacity >= 0) GLES20.glUniform1f(cur.uOpacity, curOpacity)
                if (cur.uBg >= 0) {
                    val c = bgColorProvider()
                    GLES20.glUniform3f(
                        cur.uBg,
                        AndroidColor.red(c) / 255f,
                        AndroidColor.green(c) / 255f,
                        AndroidColor.blue(c) / 255f
                    )
                }
                if (cur.uPulse >= 0) GLES20.glUniform1f(cur.uPulse, pulse)
                if (cur.uRot >= 0) GLES20.glUniform1f(cur.uRot, rot.toFloat())

                if (cur.aPos >= 0) {
                    quadBuffer.position(0)
                    GLES20.glEnableVertexAttribArray(cur.aPos)
                    GLES20.glVertexAttribPointer(cur.aPos, 2, GLES20.GL_FLOAT, false, 0, quadBuffer)
                    GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 6)
                    GLES20.glDisableVertexAttribArray(cur.aPos)
                }

                if (!EGL14.eglSwapBuffers(cur.display, cur.eglSurface)) {
                    val err = EGL14.eglGetError()
                    if (err == EGL14.EGL_CONTEXT_LOST) {
                        consecutiveRecoveries++
                        if (consecutiveRecoveries > 3) {
                            Log.w(TAG, "EGL context lost repeatedly; stopping render loop")
                            break
                        }
                        Log.w(TAG, "EGL context lost; attempting recovery #$consecutiveRecoveries")
                        destroyEgl(cur)
                        egl = null
                        try { sleep(100L) } catch (_: InterruptedException) { break }
                        continue
                    }
                    if (err == EGL14.EGL_BAD_SURFACE || err == EGL14.EGL_BAD_NATIVE_WINDOW) {
                        Log.w(TAG, "EGL surface invalid (0x${err.toString(16)}); stopping render loop")
                        break
                    }
                    try { sleep(16L) } catch (_: InterruptedException) { break }
                    continue
                }
                consecutiveRecoveries = 0

                // Cap to ~60fps cleanly when swap interval doesn't block
                val elapsedMs = (System.nanoTime() - frameStart) / 1_000_000L
                val sleepMs = 15L - elapsedMs
                if (sleepMs > 0L) {
                    try { sleep(sleepMs) } catch (_: InterruptedException) { break }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "GL render thread terminated: ${t.message}")
        } finally {
            destroyEgl(egl)
        }
    }

    /**
     * Picks an exact RGBA8888 (R=8, G=8, B=8, A=8) window-compatible EGLConfig.
     * Inspects candidate configs explicitly because some GPUs (Adreno/Mali) sort
     * 10-10-10-2 or A=0 configs first even when minimums are requested.
     */
    private fun chooseRgba8888Config(display: EGLDisplay, requireAlpha: Boolean): EGLConfig? {
        val attribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, if (requireAlpha) 8 else 0,
            EGL14.EGL_DEPTH_SIZE, 0,
            EGL14.EGL_STENCIL_SIZE, 0,
            EGL14.EGL_NONE
        )
        val candidates = arrayOfNulls<EGLConfig>(32)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attribs, 0, candidates, 0, candidates.size, numConfigs, 0) || numConfigs[0] <= 0) {
            return null
        }

        val value = IntArray(1)
        fun attr(cfg: EGLConfig, key: Int): Int {
            return if (EGL14.eglGetConfigAttrib(display, cfg, key, value, 0)) value[0] else -1
        }

        val count = numConfigs[0].coerceAtMost(candidates.size)
        var fallback: EGLConfig? = null
        for (i in 0 until count) {
            val cfg = candidates[i] ?: continue
            val r = attr(cfg, EGL14.EGL_RED_SIZE)
            val g = attr(cfg, EGL14.EGL_GREEN_SIZE)
            val b = attr(cfg, EGL14.EGL_BLUE_SIZE)
            val a = attr(cfg, EGL14.EGL_ALPHA_SIZE)
            val depth = attr(cfg, EGL14.EGL_DEPTH_SIZE)
            val stencil = attr(cfg, EGL14.EGL_STENCIL_SIZE)
            if (r == 8 && g == 8 && b == 8 && (!requireAlpha || a == 8)) {
                if (depth == 0 && stencil == 0) return cfg
                if (fallback == null) fallback = cfg
            }
        }
        return fallback ?: candidates[0]
    }

    private fun compileShader(type: Int, src: String): Int {
        val sh = GLES20.glCreateShader(type)
        if (sh == 0) return 0
        GLES20.glShaderSource(sh, src)
        GLES20.glCompileShader(sh)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(sh, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            Log.e(TAG, "Shader compile failed: ${GLES20.glGetShaderInfoLog(sh)}")
            GLES20.glDeleteShader(sh)
            return 0
        }
        return sh
    }

    private fun linkProgram(vSrc: String, fSrc: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fSrc)
        if (vs == 0 || fs == 0) {
            if (vs != 0) GLES20.glDeleteShader(vs)
            if (fs != 0) GLES20.glDeleteShader(fs)
            return 0
        }
        val prog = GLES20.glCreateProgram()
        if (prog == 0) {
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            return 0
        }
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, ok, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        if (ok[0] == 0) {
            Log.e(TAG, "Program link failed: ${GLES20.glGetProgramInfoLog(prog)}")
            GLES20.glDeleteProgram(prog)
            return 0
        }
        return prog
    }
}

@Composable
private fun BindShaderViewToLifecycle(viewProvider: () -> ShaderTextureView?) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    viewProvider()?.setLifecyclePaused(true)
                }
                Lifecycle.Event.ON_RESUME -> {
                    viewProvider()?.setLifecyclePaused(false)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewProvider()?.setLifecyclePaused(true)
        }
    }
}

/**
 * Full-screen live OpenGL ES 2.0 Vitrium Opus fluted-glass prism backdrop.
 * Rises smoothly from the bottom of the screen behind the composer and home screen,
 * matching Persona's mobile Lumina web shell on every Android device (API 26–35).
 */
@Composable
fun LuminaPrismBackdrop(
    prismState: PrismState,
    backgroundColor: Color,
    opacity: Float = 0.88f,
    modifier: Modifier = Modifier
) {
    val bgArgb = remember(backgroundColor) {
        AndroidColor.argb(
            255,
            (backgroundColor.red * 255f).toInt().coerceIn(0, 255),
            (backgroundColor.green * 255f).toInt().coerceIn(0, 255),
            (backgroundColor.blue * 255f).toInt().coerceIn(0, 255)
        )
    }

    var viewRef by remember { mutableStateOf<ShaderTextureView?>(null) }
    BindShaderViewToLifecycle { viewRef }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            ShaderTextureView(
                context = context,
                fragmentSource = LUMINA_PRISM_FRAG,
                transparentClear = false
            ).apply {
                targetState.set(prismState)
                targetOpacity = opacity
                clearBgColor = bgArgb
                viewRef = this
            }
        },
        update = { view ->
            view.targetState.set(prismState)
            view.targetOpacity = opacity
            view.clearBgColor = bgArgb
        },
        onRelease = { view ->
            view.stopRenderThread(waitForExit = true)
            if (viewRef === view) viewRef = null
        }
    )
}

/**
 * Live OpenGL ES 2.0 Chromatic Meniscus Orb (exact Lumina WebGL shader).
 * Transparent RGBA8888 TextureView so it floats cleanly over the fluted-glass prism backdrop
 * with zero black-box edge artifacts and reacts smoothly to all 5 Persona states + tap pulses.
 */
@Composable
fun ChromaticMeniscusOrb(
    prismState: PrismState,
    pulseSignal: Int = 0,
    modifier: Modifier = Modifier
) {
    var viewRef by remember { mutableStateOf<ShaderTextureView?>(null) }
    BindShaderViewToLifecycle { viewRef }

    LaunchedEffect(pulseSignal) {
        if (pulseSignal > 0) viewRef?.pulseRequest = 1f
    }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            ShaderTextureView(
                context = context,
                fragmentSource = LUMINA_ORB_FRAG,
                transparentClear = true
            ).apply {
                targetState.set(prismState)
                viewRef = this
            }
        },
        update = { view ->
            view.targetState.set(prismState)
        },
        onRelease = { view ->
            view.stopRenderThread(waitForExit = true)
            if (viewRef === view) viewRef = null
        }
    )
}

/**
 * Lightweight radial-dispersion Chromatic Meniscus Orb mark for small icons (20–32dp)
 * in the top bar, drawer header, and inline streaming indicator — matches /app/static/favicon.svg.
 */
@Composable
fun ChromaticMeniscusOrbMark(
    prismState: PrismState,
    modifier: Modifier = Modifier
) {
    val stops = remember(prismState) {
        when (prismState) {
            PrismState.IDLE -> arrayOf(
                0.00f to Color.Black,
                0.61f to Color.Black,
                0.69f to Color(0xFF7A0608),
                0.75f to Color(0xFFFF3508),
                0.80f to Color(0xFFFFB80F),
                0.85f to Color(0xFF28F56A),
                0.90f to Color(0xFF0CE6FF),
                0.95f to Color(0xFF1444FF),
                0.985f to Color(0xFF5A1FF0),
                1.00f to Color(0xFF0A0E28)
            )
            PrismState.THINKING -> arrayOf(
                0.00f to Color.Black,
                0.60f to Color.Black,
                0.70f to Color(0xFF7E12E8),
                0.78f to Color(0xFFFA1F9E),
                0.87f to Color(0xFF0CE6FF),
                0.95f to Color(0xFF1444FF),
                1.00f to Color(0xFF1A0E42)
            )
            PrismState.TOOL -> arrayOf(
                0.00f to Color.Black,
                0.62f to Color.Black,
                0.72f to Color(0xFFEB1005),
                0.80f to Color(0xFFFFA310),
                0.87f to Color(0xFFFFEA52),
                0.93f to Color(0xFFFA248F),
                0.98f to Color(0xFF0FF0FF),
                1.00f to Color(0xFF180814)
            )
            PrismState.STREAMING -> arrayOf(
                0.00f to Color.Black,
                0.60f to Color.Black,
                0.72f to Color(0xFF0FFAA0),
                0.81f to Color(0xFF0CE6FF),
                0.90f to Color(0xFFFA2494),
                0.96f to Color(0xFF1A45FF),
                1.00f to Color(0xFF0B1228)
            )
            PrismState.LEARNING -> arrayOf(
                0.00f to Color.Black,
                0.60f to Color.Black,
                0.72f to Color(0xFF0AF58A),
                0.82f to Color(0xFF0AD1C7),
                0.91f to Color(0xFF5C3BFF),
                1.00f to Color(0xFF0C1824)
            )
        }
    }

    Canvas(modifier = modifier) {
        val r = size.minDimension * 0.48f
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = stops,
                center = center,
                radius = r
            ),
            radius = r,
            center = center
        )
        // Upper-right warm pinch flare (matches favicon.svg)
        val f1 = Offset(center.x + r * 0.50f, center.y - r * 0.44f)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xE8FFFAF0), Color(0x66FFD26A), Color.Transparent),
                center = f1,
                radius = r * 0.34f
            ),
            radius = r * 0.34f,
            center = f1
        )
        // Lower-left cool cyan pinch flare (matches favicon.svg)
        val f2 = Offset(center.x - r * 0.52f, center.y + r * 0.46f)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xD8DCFBFF), Color(0x6018DCFF), Color.Transparent),
                center = f2,
                radius = r * 0.36f
            ),
            radius = r * 0.36f,
            center = f2
        )
        // Organic slightly off-center pitch-black hollow core
        drawCircle(
            color = Color.Black,
            radius = r * 0.65f,
            center = Offset(center.x - r * 0.02f, center.y + r * 0.015f)
        )
        // Razor-thin sapphire-silver Fresnel hairline
        drawCircle(
            color = Color(0x888FB4FF),
            radius = r,
            center = center,
            style = Stroke(width = (size.minDimension * 0.025f).coerceAtLeast(1f))
        )
    }
}
