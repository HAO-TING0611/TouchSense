package edu.saihs.touchsense.ui.glove

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.util.Log
import edu.saihs.touchsense.fusion.FusionCalib
import edu.saihs.touchsense.fusion.FusionMode
import edu.saihs.touchsense.fusion.FusionShade
import edu.saihs.touchsense.fusion.Palettes
import edu.saihs.touchsense.fusion.ThermalMap
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Draws the fused picture with OpenGL ES 3.0 in one pass over the screen: per pixel the depth and the temperature
 * are upsampled from the low-resolution maps, colored and blended (section 7 of
 * tools/pc_vision/fusion/ALGORITHM.md). The shader is [FusionShade] written in GLSL: keep the two alike.
 *
 * The float textures are only read, with texelFetch, so no extension is needed.
 */
class FusionRenderer(private val calib: FusionCalib, private val zoom: Float) : GLSurfaceView.Renderer {
    @Volatile var picture: FusionPicture? = null
    @Volatile var mode = FusionMode.OVERLAY
    /** Whether the picture is from a while ago: it is then drawn in grey. Nothing around the view can do that, for its surface is not part of the window. */
    @Volatile var old = false

    private var program: GlProgram? = null
    private val textures = IntArray(SAMPLERS.size)
    private var shown: FusionPicture? = null
    private var size = 0 to 0

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = runCatching { GlProgram(VERTEX, FRAGMENT) }.onFailure { Log.e("FusionRenderer", "can't draw", it) }.getOrNull()
        shown = null
        size = 0 to 0
        val vertexArray = IntArray(1)
        GLES30.glGenVertexArrays(1, vertexArray, 0)   // the triangle comes from gl_VertexID, but a core profile wants one bound
        GLES30.glBindVertexArray(vertexArray[0])
        GLES30.glGenTextures(textures.size, textures, 0)
        for ((i, texture) in textures.withIndex()) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
            // Only the camera picture is smoothed. The maps must not be: that would blend foreground and background.
            val filter = if (i == 0) GLES30.GL_LINEAR else GLES30.GL_NEAREST
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filter)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        }
        // The palettes, which never change, go into the last texture. Row 0: temperature, row 1: distance.
        val palettes = ByteBuffer.allocate(256 * 2 * 4)
        for (table in listOf(Palettes.iron, Palettes.turbo)) for (c in table) palettes.put((c shr 16).toByte()).put((c shr 8).toByte()).put(c.toByte()).put(-1)
        palettes.position(0)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, 256, 2, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, palettes)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) = GLES30.glViewport(0, 0, width, height)

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        val p = picture ?: return
        val to = program ?: return
        val f = p.frame
        to.use()
        if (p !== shown) {
            shown = p
            val same = size == f.width to f.height
            size = f.width to f.height
            bind(0)
            if (same) GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, p.bitmap) else GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, p.bitmap, 0)
            upload(1, GLES30.GL_R8, GLES30.GL_RED, f.width, f.height, GLES30.GL_UNSIGNED_BYTE, ByteBuffer.wrap(f.guide), same)
            upload(2, GLES30.GL_RGBA32F, GLES30.GL_RGBA, f.lowW, f.lowH, GLES30.GL_FLOAT, FloatBuffer.wrap(f.depthLow), same)
            upload(3, GLES30.GL_RGBA32F, GLES30.GL_RGBA, f.lowW, f.lowH, GLES30.GL_FLOAT, FloatBuffer.wrap(f.thermalLow), same)
        }
        for ((i, name) in SAMPLERS.withIndex()) {
            bind(i)
            GLES30.glUniform1i(to[name], i)
        }
        val o = f.options
        val (fx, fy, cx, cy) = calib.camera.intrinsics(f.width, f.height)
        val d = calib.camera.dist
        GLES30.glUniform2f(to["uSize"], f.width.toFloat(), f.height.toFloat())
        GLES30.glUniform1f(to["uZoom"], zoom)
        GLES30.glUniform2i(to["uLowSize"], f.lowW, f.lowH)
        GLES30.glUniform1f(to["uSigmaLum"], o.sigmaLum.toFloat())
        GLES30.glUniform1f(to["uSigmaDepth"], o.sigmaDepthCodes.toFloat())
        GLES30.glUniform1i(to["uThermal"], if (f.hasThermal) 1 else 0)
        GLES30.glUniform1f(to["uAmbient"], if (f.hasThermal) f.ambientC else 0f)
        GLES30.glUniform1f(to["uPaletteLo"], f.paletteLoC.toFloat())
        GLES30.glUniform1f(to["uPaletteHi"], f.paletteHiC.toFloat())
        GLES30.glUniform1f(to["uAlphaLo"], o.alphaLoC.toFloat())
        GLES30.glUniform1f(to["uAlphaHi"], o.alphaHiC.toFloat())
        GLES30.glUniform1f(to["uAlpha"], (o.alphaMax * f.fade).toFloat())
        GLES30.glUniform1i(to["uMode"], mode.ordinal)
        GLES30.glUniform1i(to["uOld"], if (old) 1 else 0)
        GLES30.glUniform1i(to["uDistorted"], if (calib.camera.distorted) 1 else 0)
        GLES30.glUniform4f(to["uCamera4"], fx.toFloat(), fy.toFloat(), cx.toFloat(), cy.toFloat())
        GLES30.glUniform4f(to["uRadial"], d[0].toFloat(), d[1].toFloat(), d[4].toFloat(), 0f)
        GLES30.glUniform2f(to["uTangential"], d[2].toFloat(), d[3].toFloat())
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun bind(unit: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[unit])
    }

    /** [data] holds [format], which the graphics chip keeps as [kept]. */
    private fun upload(unit: Int, kept: Int, format: Int, w: Int, h: Int, type: Int, data: Buffer, sameSize: Boolean) {
        bind(unit)
        if (sameSize) GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, w, h, format, type, data)
        else GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, kept, w, h, 0, format, type, data)
    }

    private companion object {
        /** The textures, by the unit each is bound to. */
        val SAMPLERS = listOf("uCamera", "uGuide", "uDepthLow", "uThermalLow", "uPalette")

        /** One triangle that covers the view. vPos runs from (0, 0) at the top left to (1, 1). */
        const val VERTEX = """#version 300 es
out vec2 vPos;
void main() {
    vec2 c = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    vPos = vec2(c.x, 1.0 - c.y);
    gl_Position = vec4(c * 2.0 - 1.0, 0.0, 1.0);
}
"""

        val FRAGMENT = """#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;

uniform sampler2D uCamera;       // the camera picture, with its lens distortion
uniform sampler2D uGuide;        // blurred brightness of the straightened picture
uniform sampler2D uDepthLow;     // per cell: 1/Z x confidence, confidence, brightness (0-255), depth code (0-255)
uniform sampler2D uThermalLow;   // per cell: temperature x weight, weight, hidden (0/1), depth borrowed (0/1)
uniform sampler2D uPalette;      // row 0: temperature, row 1: distance
uniform vec2 uSize;              // camera picture in pixels
uniform float uZoom;             // enlarged about its middle, so that straightening leaves no empty edge
uniform ivec2 uLowSize;
uniform float uSigmaLum;         // grey levels
uniform float uSigmaDepth;       // steps of the depth code
uniform bool uThermal;           // there is a thermal image
uniform float uAmbient;
uniform float uPaletteLo;
uniform float uPaletteHi;
uniform float uAlphaLo;
uniform float uAlphaHi;
uniform float uAlpha;            // strongest color x freshness
uniform int uMode;               // 0 overlay, 1 thermal, 2 depth
uniform bool uOld;               // from a while ago
uniform bool uDistorted;
uniform vec4 uCamera4;           // fx, fy, cx, cy
uniform vec4 uRadial;            // k1, k2, k3
uniform vec2 uTangential;        // p1, p2
in vec2 vPos;
out vec4 oColor;

// 1/Z as a code that is even in log distance, like ThermalMap.depthCode.
float depthCode(float inv, float zMin, float zMax) {
    return floor(clamp(log(max(inv, 1e-9) * zMin) * (-255.0 / log(zMax / zMin)), 0.0, 255.0));
}

float guide(ivec2 p) {
    return floor(texelFetch(uGuide, clamp(p, ivec2(0), ivec2(uSize) - 1), 0).r * 255.0 + 0.5);
}

// The camera's color at a position of the straightened picture (in pixels).
vec3 camera(vec2 at) {
    if (uDistorted) {
        vec2 n = (at - uCamera4.zw) / uCamera4.xy;
        float r2 = dot(n, n);
        float radial = 1.0 + r2 * (uRadial.x + r2 * (uRadial.y + r2 * uRadial.z));
        vec2 d = n * radial + vec2(2.0 * uTangential.x * n.x * n.y + uTangential.y * (r2 + 2.0 * n.x * n.x),
                                   uTangential.x * (r2 + 2.0 * n.y * n.y) + 2.0 * uTangential.y * n.x * n.y);
        at = d * uCamera4.xy + uCamera4.zw;
    }
    vec2 uv = (at + 0.5) / uSize;
    if (uv.x < 0.0 || uv.y < 0.0 || uv.x > 1.0 || uv.y > 1.0) return vec3(0.0);
    return texture(uCamera, uv).rgb;
}

// FusionShade.pixel and .color for the pixel this fragment lies in.
vec3 fused() {
    vec2 pos = ((vPos - 0.5) / uZoom + 0.5) * uSize;
    ivec2 p = ivec2(clamp(floor(pos), vec2(0.0), uSize - 1.0));     // the camera pixel this fragment lies in
    vec3 rgb = camera(pos - 0.5);
    if (uMode != 2 && !uThermal) return rgb;

    // Joint bilateral upsampling over the 3x3 cells around the pixel's own cell: position x brightness.
    float g = guide(p);
    ivec2 cell = min(p * uLowSize / ivec2(uSize), uLowSize - 1);
    vec2 at = (vec2(p) + 0.5) * vec2(uLowSize) / uSize - 0.5;
    float weight[9];
    float code[9];
    float num = 0.0;
    float den = 0.0;
    for (int k = 0; k < 9; k++) {
        ivec2 q = cell + ivec2(k % 3 - 1, k / 3 - 1);
        weight[k] = 0.0;
        code[k] = 0.0;
        if (q.x < 0 || q.y < 0 || q.x >= uLowSize.x || q.y >= uLowSize.y) continue;
        vec4 d = texelFetch(uDepthLow, q, 0);
        vec2 off = at - vec2(q);
        float dg = g - d.b;
        weight[k] = exp(-0.5 * dot(off, off)) * exp(-dg * dg / (2.0 * uSigmaLum * uSigmaLum));
        code[k] = d.a;
        num += weight[k] * d.r;
        den += weight[k] * d.g;
    }
    float inv = den > 1e-6 ? num / den : 0.0;
    float grey = dot(rgb, vec3(0.299, 0.587, 0.114));

    if (uMode == 2) {
        if (inv <= 1e-8) return vec3(grey * 0.5);
        vec3 c = texelFetch(uPalette, ivec2(255 - int(depthCode(inv, ${FusionShade.DEPTH_NEAR_MM}, ${FusionShade.DEPTH_FAR_MM})), 1), 0).rgb;
        if (texelFetch(uThermalLow, cell, 0).a > 0.0) c = c * 0.55 + grey * 0.45;
        return c;
    }

    // The temperature, with the depth code as a third term so that color does not cross a depth edge.
    float mine = depthCode(inv, ${ThermalMap.CODE_NEAR_MM}, ${ThermalMap.CODE_FAR_MM});
    float sumT = 0.0;
    float sumC = 0.0;
    float sumHidden = 0.0;
    float sumAll = 0.0;
    for (int k = 0; k < 9; k++) {
        if (weight[k] == 0.0) continue;
        vec4 t = texelFetch(uThermalLow, cell + ivec2(k % 3 - 1, k / 3 - 1), 0);
        float dc = mine - code[k];
        float w = weight[k] * exp(-dc * dc / (2.0 * uSigmaDepth * uSigmaDepth));
        sumT += w * t.r;
        sumC += w * t.g;
        sumHidden += w * t.b;
        sumAll += w;
    }
    bool known = sumC > 1e-6 && !(sumHidden > 0.5 * sumAll);
    float temp = known ? sumT / sumC : uPaletteLo;
    int index = int(clamp((temp - uPaletteLo) * 255.0 / (uPaletteHi - uPaletteLo), 0.0, 255.0));
    vec3 heat = texelFetch(uPalette, ivec2(index, 0), 0).rgb;

    if (uMode == 0) {
        float a = known ? clamp((abs(temp - uAmbient) - uAlphaLo) / (uAlphaHi - uAlphaLo), 0.0, 1.0) * uAlpha : 0.0;
        return mix(rgb, heat, a);
    }
    vec3 c = known ? heat : vec3(grey * 0.4);
    float gx = guide(p + ivec2(1, -1)) + 2.0 * guide(p + ivec2(1, 0)) + guide(p + ivec2(1, 1))
             - guide(p + ivec2(-1, -1)) - 2.0 * guide(p + ivec2(-1, 0)) - guide(p + ivec2(-1, 1));
    float gy = guide(p + ivec2(-1, 1)) + 2.0 * guide(p + ivec2(0, 1)) + guide(p + ivec2(1, 1))
             - guide(p + ivec2(-1, -1)) - 2.0 * guide(p + ivec2(0, -1)) - guide(p + ivec2(1, -1));
    if (abs(gx) + abs(gy) >= ${FusionShade.EDGE}.0) c = c * 0.3 + 0.7;
    return c;
}

void main() {
    vec3 c = fused();
    if (uOld) c = vec3(dot(c, vec3(0.213, 0.715, 0.072)));      // the grey of ColorMatrix.setSaturation(0), as in SightPicture
    oColor = vec4(c, 1.0);
}
"""
    }
}
