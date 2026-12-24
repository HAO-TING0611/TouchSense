package edu.saihs.touchsense.ui.glove

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import edu.saihs.touchsense.fusion.FusionCalib
import edu.saihs.touchsense.fusion.FusionMode
import edu.saihs.touchsense.fusion.FusionShade
import edu.saihs.touchsense.fusion.Palettes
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

    private var program = 0
    private val textures = IntArray(4)          // camera, depth, thermal, palettes
    private var shown: FusionPicture? = null
    private var cameraSize = 0 to 0
    private var lowSize = 0 to 0

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = link(VERTEX, FRAGMENT)
        shown = null
        cameraSize = 0 to 0
        lowSize = 0 to 0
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
        // Row 0: temperature, row 1: distance.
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
        if (program == 0) return
        val f = p.frame
        GLES30.glUseProgram(program)
        if (p !== shown) {
            shown = p
            upload(0, GLES30.GL_RGBA, f.width, f.height, GLES30.GL_UNSIGNED_BYTE, ByteBuffer.wrap(p.rgba), cameraSize == f.width to f.height)
            cameraSize = f.width to f.height
            val same = lowSize == f.lowW to f.lowH
            upload(1, GLES30.GL_RGBA32F, f.lowW, f.lowH, GLES30.GL_FLOAT, FloatBuffer.wrap(f.depthLow), same)
            upload(2, GLES30.GL_RGBA32F, f.lowW, f.lowH, GLES30.GL_FLOAT, FloatBuffer.wrap(f.thermalLow), same)
            lowSize = f.lowW to f.lowH
        }
        for ((i, name) in listOf("uCamera", "uDepthLow", "uThermalLow", "uPalette").withIndex()) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + i)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[i])
            GLES30.glUniform1i(uniform(name), i)
        }
        val o = f.options
        val (fx, fy, cx, cy) = calib.camera.intrinsics(f.width, f.height)
        val d = calib.camera.dist
        GLES30.glUniform2f(uniform("uSize"), f.width.toFloat(), f.height.toFloat())
        GLES30.glUniform1f(uniform("uZoom"), zoom)
        GLES30.glUniform2i(uniform("uLowSize"), f.lowW, f.lowH)
        GLES30.glUniform1f(uniform("uSigmaLum"), o.sigmaLum.toFloat())
        GLES30.glUniform1f(uniform("uSigmaDepth"), f.sigmaDepthCodes.toFloat())
        GLES30.glUniform1i(uniform("uThermal"), if (f.hasThermal) 1 else 0)
        GLES30.glUniform1f(uniform("uAmbient"), if (f.hasThermal) f.ambientC else 0f)
        GLES30.glUniform1f(uniform("uPaletteLo"), f.paletteLoC.toFloat())
        GLES30.glUniform1f(uniform("uPaletteHi"), f.paletteHiC.toFloat())
        GLES30.glUniform1f(uniform("uAlphaLo"), o.alphaLoC.toFloat())
        GLES30.glUniform1f(uniform("uAlphaHi"), o.alphaHiC.toFloat())
        GLES30.glUniform1f(uniform("uAlpha"), (o.alphaMax * f.fade).toFloat())
        GLES30.glUniform1i(uniform("uMode"), mode.ordinal)
        GLES30.glUniform1i(uniform("uDistorted"), if (calib.camera.distorted) 1 else 0)
        GLES30.glUniform4f(uniform("uCamera4"), fx.toFloat(), fy.toFloat(), cx.toFloat(), cy.toFloat())
        GLES30.glUniform4f(uniform("uRadial"), d[0].toFloat(), d[1].toFloat(), d[4].toFloat(), 0f)
        GLES30.glUniform2f(uniform("uTangential"), d[2].toFloat(), d[3].toFloat())
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun uniform(name: String) = GLES30.glGetUniformLocation(program, name)

    private fun upload(unit: Int, format: Int, w: Int, h: Int, type: Int, data: java.nio.Buffer, sameSize: Boolean) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[unit])
        if (sameSize) GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, w, h, GLES30.GL_RGBA, type, data)
        else GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, format, w, h, 0, GLES30.GL_RGBA, type, data)
    }

    private fun link(vertex: String, fragment: String): Int {
        fun shader(type: Int, source: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, source)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) Log.e(TAG, "shader: " + GLES30.glGetShaderInfoLog(s))
            return s
        }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, shader(GLES30.GL_VERTEX_SHADER, vertex))
        GLES30.glAttachShader(p, shader(GLES30.GL_FRAGMENT_SHADER, fragment))
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] != 0) return p
        Log.e(TAG, "program: " + GLES30.glGetProgramInfoLog(p))
        return 0
    }

    private companion object {
        const val TAG = "FusionRenderer"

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

uniform sampler2D uCamera;       // rgb: the camera picture; a: blurred brightness of the straightened picture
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
uniform int uMode;               // 0 overlay, 1 thermal, 2 depth, 3 camera only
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
    return floor(texelFetch(uCamera, clamp(p, ivec2(0), ivec2(uSize) - 1), 0).a * 255.0 + 0.5);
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

void main() {
    vec2 pos = ((vPos - 0.5) / uZoom + 0.5) * uSize;
    ivec2 p = ivec2(clamp(floor(pos), vec2(0.0), uSize - 1.0));     // the camera pixel this fragment lies in
    vec3 rgb = camera(pos - 0.5);
    if (uMode == 3 || (uMode != 2 && !uThermal)) { oColor = vec4(rgb, 1.0); return; }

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
        if (inv <= 1e-8) { oColor = vec4(vec3(grey * 0.5), 1.0); return; }
        vec3 c = texelFetch(uPalette, ivec2(255 - int(depthCode(inv, ${FusionShade.DEPTH_NEAR_MM}, ${FusionShade.DEPTH_FAR_MM})), 1), 0).rgb;
        if (texelFetch(uThermalLow, cell, 0).a > 0.0) c = c * 0.55 + grey * 0.45;
        oColor = vec4(c, 1.0);
        return;
    }

    // The temperature, with the depth code as a third term so that color does not cross a depth edge.
    float mine = depthCode(inv, 30.0, 6000.0);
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
        oColor = vec4(mix(rgb, heat, a), 1.0);
        return;
    }
    vec3 c = known ? heat : vec3(grey * 0.4);
    float gx = guide(p + ivec2(1, -1)) + 2.0 * guide(p + ivec2(1, 0)) + guide(p + ivec2(1, 1))
             - guide(p + ivec2(-1, -1)) - 2.0 * guide(p + ivec2(-1, 0)) - guide(p + ivec2(-1, 1));
    float gy = guide(p + ivec2(-1, 1)) + 2.0 * guide(p + ivec2(0, 1)) + guide(p + ivec2(1, 1))
             - guide(p + ivec2(-1, -1)) - 2.0 * guide(p + ivec2(0, -1)) - guide(p + ivec2(1, -1));
    if (abs(gx) + abs(gy) >= ${FusionShade.EDGE}.0) c = c * 0.3 + 0.7;
    oColor = vec4(c, 1.0);
}
"""
    }
}
