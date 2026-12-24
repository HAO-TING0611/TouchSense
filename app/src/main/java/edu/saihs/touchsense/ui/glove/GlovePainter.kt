package edu.saihs.touchsense.ui.glove

import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.GLES30
import android.util.Log
import android.view.Surface
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import java.nio.ByteBuffer

/** One picture of the model. */
@Immutable
data class ModelScene(
    val look: Look,
    val colors: ModelColors,
    /** Pixels per dp. */
    val density: Float,
    /** 0: together, 1: taken apart. */
    val open: Float = 0f,
    /** The parts that are drawn over everything else, as if the case were made of glass, and how clearly (0-1). */
    val lifted: Map<Part, Float> = emptyMap(),
    /** How far everything else fades, 0-1. */
    val dim: Float = 0f,
    val broken: Set<Part> = emptySet(),
    /** The pieces that do something right now, like a motor that runs. */
    val busy: Set<String> = emptySet(),
)

/** [ground] has to be the color of what lies behind the model: its faces have the same, so only the lines are seen. */
@Immutable
data class ModelColors(
    val ground: Color, val shade: Color, val ink: Color, val tone: Color, val toneShade: Color, val busy: Color,
    val bad: Color, val badTone: Color, val dark: Boolean,
)

/** An OpenGL ES 3.0 context that draws on [surface]. Everything has to happen on the thread that made it. */
class GlWindow(surface: Surface) : AutoCloseable {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val context: android.opengl.EGLContext
    private val window: android.opengl.EGLSurface

    init {
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize" }
        val config = listOf(24, 16).firstNotNullOfOrNull(::config) ?: error("no config")
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT) { "eglCreateContext" }
        window = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(window != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display, window, window, context)) { "eglCreateWindowSurface" }
        EGL14.eglSwapInterval(display, 0)
    }

    private fun config(depth: Int): android.opengl.EGLConfig? {
        val wanted = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_DEPTH_SIZE, depth,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL14.EGL_NONE,
        )
        val found = arrayOfNulls<android.opengl.EGLConfig>(1)
        val count = IntArray(1)
        return if (EGL14.eglChooseConfig(display, wanted, 0, found, 0, 1, count, 0) && count[0] > 0) found[0] else null
    }

    /** Hands the picture over and does not wait for the screen: the caller only draws when something has changed. */
    fun show() { check(EGL14.eglSwapBuffers(display, window)) { "eglSwapBuffers" } }

    override fun close() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, window)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }
}

/**
 * Draws a [GloveModel] as a line drawing. First its faces in the color of the ground, which only hide what is behind
 * them; then every edge as a stroke with round ends, always equally wide on the screen; and on curved faces the outline
 * for this view, found in the vertex shader where the surface turns away. Strokes only darken (or on a dark ground only
 * lighten), so they can meet without spots. Needs a current OpenGL ES 3.0 context.
 */
class GlovePainter(private val model: GloveModel) {
    private val faces = Program(FACE_VERTEX, FACE_FRAGMENT)
    private val edges = Program(EDGE_VERTEX, STROKE_FRAGMENT)
    private val curves = Program(CURVE_VERTEX, STROKE_FRAGMENT)
    private val faceData = Data(model.vertices, 6, listOf(Field(3, GLES30.GL_SHORT, 0)), each = false, model.corners)
    private val edgeData = Data(model.edges, GloveModel.EDGE, listOf(Field(3, GLES30.GL_SHORT, 0), Field(3, GLES30.GL_SHORT, 6), Field(1, GLES30.GL_UNSIGNED_SHORT, 12)), each = true)
    private val curveData = Data(
        model.curves, GloveModel.CURVE,
        List(3) { Field(3, GLES30.GL_SHORT, it * 6) } + List(3) { Field(3, GLES30.GL_BYTE, 18 + it * 3, normalized = true) } + Field(1, GLES30.GL_UNSIGNED_SHORT, 28),
        each = true,
    )
    private val partOf = Part.entries.flatMap { p -> p.pieces.map { it to p } }.toMap()

    fun draw(s: ModelScene, width: Int, height: Int) {
        val camera = ModelCamera(s.look, width.toFloat(), height.toFloat())
        val rest = 1 - (1 - FAINT) * s.dim.coerceIn(0f, 1f)
        // The arm would hide the parts that come out below, so it goes first.
        val worn = (1 - s.open / 0.3f).coerceIn(0f, 1f)
        val shown = model.pieces.filter { !it.isWorn || worn > 0 }
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClearColor(s.colors.ground.red, s.colors.ground.green, s.colors.ground.blue, 1f)
        GLES30.glDepthMask(true)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        fill(s, camera, shown, 1f, lifted = null, shade = rest)
        strokes(s, camera, shown, width, height) { if (it.isWorn) 0.3f * worn else rest }
        for ((part, weight) in s.lifted) if (weight > 0) {
            val own = model.pieces.filter { it.id in part.pieces }
            GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
            fill(s, camera, own, weight, part, shade = 1f)
            strokes(s, camera, own, width, height) { weight }
        }
    }

    private val GloveModel.Piece.isWorn get() = id == "arm" || id.startsWith("strap")

    private fun fill(s: ModelScene, camera: ModelCamera, pieces: List<GloveModel.Piece>, alpha: Float, lifted: Part?, shade: Float) {
        val c = s.colors
        faces.use(camera)
        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glPolygonOffset(1f, 1f)
        if (alpha < 1) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendEquation(GLES30.GL_FUNC_ADD)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        } else GLES30.glDisable(GLES30.GL_BLEND)
        for (p in pieces) {
            val (light, dark) = when {
                p.id in s.busy && lifted !in s.broken -> c.busy to c.busy
                lifted in s.broken -> c.badTone to c.badTone
                lifted != null || p.id in LOGO -> c.tone to c.toneShade
                else -> c.ground to c.shade
            }
            faces.move(p.move * s.open)
            faces.color("color", c.ground, light, shade)
            faces.color("shade", c.ground, dark, if (p.isWorn) shade * 0.3f else shade)
            GLES30.glUniform1f(faces["alpha"], alpha)
            faceData.from(p.firstVertex)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, p.corners.count, GLES30.GL_UNSIGNED_SHORT, p.corners.first * 2)
        }
        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)
    }

    private fun strokes(s: ModelScene, camera: ModelCamera, pieces: List<GloveModel.Piece>, width: Int, height: Int, clear: (GloveModel.Piece) -> Float) {
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendEquation(if (s.colors.dark) GLES30.GL_MAX else GLES30.GL_MIN)
        GLES30.glDepthMask(false)
        for ((program, data) in listOf(edges to edgeData, curves to curveData)) {
            program.use(camera)
            GLES30.glUniform2f(program["screen"], width.toFloat(), height.toFloat())
            GLES30.glUniform1f(program["dp"], s.density)
            GLES30.glUniform1f(program["scale"], camera.scale / s.density)
            program.color("ground", s.colors.ground)
            for (p in pieces) {
                val part = if (program === edges) p.edges else p.curves
                if (part.count == 0) continue
                program.move(p.move * s.open)
                program.color("color", if (partOf[p.id] in s.broken) s.colors.bad else s.colors.ink)
                GLES30.glUniform1f(program["alpha"], clear(p))
                data.from(part.first)
                GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, part.count)
            }
        }
        GLES30.glDepthMask(true)
    }

    private class Field(val count: Int, val type: Int, val offset: Int, val normalized: Boolean = false)

    /** A buffer on the graphics chip. [each]: one entry per stroke, not per corner. */
    private class Data(content: ByteBuffer, private val stride: Int, private val fields: List<Field>, private val each: Boolean, corners: ByteBuffer? = null) {
        private val names = IntArray(3)

        init {
            GLES30.glGenVertexArrays(1, names, 0)
            GLES30.glGenBuffers(2, names, 1)
            GLES30.glBindVertexArray(names[0])
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, names[1])
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, content.capacity(), content.position(0), GLES30.GL_STATIC_DRAW)
            for (i in fields.indices) {
                GLES30.glEnableVertexAttribArray(i)
                if (each) GLES30.glVertexAttribDivisor(i, 1)
            }
            if (corners != null) {
                GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, names[2])
                GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, corners.capacity(), corners.position(0), GLES30.GL_STATIC_DRAW)
            }
        }

        /** The next drawing begins with entry [first]. */
        fun from(first: Int) {
            GLES30.glBindVertexArray(names[0])
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, names[1])
            fields.forEachIndexed { i, f -> GLES30.glVertexAttribPointer(i, f.count, f.type, f.normalized, stride, first * stride + f.offset) }
        }
    }

    private class Program(vertex: String, fragment: String) {
        private val id = GLES30.glCreateProgram()
        private val places = HashMap<String, Int>()

        init {
            for ((type, source) in listOf(GLES30.GL_VERTEX_SHADER to vertex, GLES30.GL_FRAGMENT_SHADER to fragment)) {
                val shader = GLES30.glCreateShader(type)
                GLES30.glShaderSource(shader, source)
                GLES30.glCompileShader(shader)
                val ok = IntArray(1)
                GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0)
                if (ok[0] == 0) Log.e(TAG, "shader: " + GLES30.glGetShaderInfoLog(shader))
                GLES30.glAttachShader(id, shader)
                GLES30.glDeleteShader(shader)
            }
            GLES30.glLinkProgram(id)
            val ok = IntArray(1)
            GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { "program: " + GLES30.glGetProgramInfoLog(id) }
        }

        operator fun get(name: String) = places.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }

        fun use(camera: ModelCamera) {
            GLES30.glUseProgram(id)
            GLES30.glUniformMatrix4fv(get("view"), 1, false, camera.view, 0)
            GLES30.glUniformMatrix4fv(get("proj"), 1, false, camera.projection, 0)
        }

        fun move(p: P3) = GLES30.glUniform3f(get("shift"), p.x, p.y, p.z)

        /** [t] of the way from [a] to [b], as the eye mixes them on a flat drawing. */
        fun color(name: String, a: Color, b: Color = a, t: Float = 0f) =
            GLES30.glUniform3f(get(name), a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t, a.blue + (b.blue - a.blue) * t)
    }

    private companion object {
        const val TAG = "GlovePainter"
        /** What isn't chosen stays this clear. */
        const val FAINT = 0.13f
        /** The mark on the lid is the only color on the whole glove. */
        val LOGO = setOf("arc", "ring")

        const val FACE_VERTEX = """#version 300 es
layout(location = 0) in vec3 p;
uniform mat4 view, proj;
uniform vec3 shift;
out vec3 v;
void main() {
    vec4 q = view * vec4(p * 0.01 + shift, 1.0);
    v = q.xyz;
    gl_Position = proj * q;
}
"""

        /** Flat faces, a little darker where they turn away from the light. */
        const val FACE_FRAGMENT = """#version 300 es
precision highp float;
in vec3 v;
uniform vec3 color, shade;
uniform float alpha;
out vec4 o;
void main() {
    vec3 n = normalize(cross(dFdx(v), dFdy(v)));
    float k = clamp(dot(n, normalize(vec3(-0.35, 0.8, 0.5))), 0.0, 1.0);
    o = vec4(mix(shade, color, smoothstep(0.0, 0.9, k)), alpha);
}
"""

        /**
         * A stroke from a to b (as the camera sees them) becomes a rectangle around it. size: how large the thing is that
         * it belongs to; the strokes of small things are thinner, and those of tiny ones fade out, so that a small picture
         * doesn't clot.
         */
        private const val STROKE = """
uniform mat4 view, proj;
uniform vec3 shift;
uniform vec2 screen;
uniform float dp, scale;
flat out vec2 A, B;
flat out float R, fade;
out vec2 P;
vec2 pixel(vec4 c) { return (c.xy / c.w * 0.5 + 0.5) * screen; }
void line(vec3 a, vec3 b, float size) {
    float s = size * 0.01 * scale;
    fade = smoothstep(3.0, 7.0, s);
    R = mix(1.1, 2.0, smoothstep(8.0, 40.0, s)) * dp * 0.5;
    A = pixel(proj * vec4(a, 1.0));
    B = pixel(proj * vec4(b, 1.0));
    vec2 d = B - A;
    float l = length(d);
    d = l > 1e-3 ? d / l : vec2(1.0, 0.0);
    vec2 n = vec2(-d.y, d.x);
    float t = float(gl_VertexID & 1), side = float(gl_VertexID >> 1) * 2.0 - 1.0, r = R + 1.0;
    P = mix(A - d * r, B + d * r, t) + n * side * r;
    vec3 e = mix(a, b, t);
    e.z += 0.5;                                     // half a millimetre in front of the faces it lies on
    vec4 c = proj * vec4(e, 1.0);
    gl_Position = vec4(P / screen * 2.0 - 1.0, c.z / c.w, 1.0);
}
"""

        const val EDGE_VERTEX = """#version 300 es
layout(location = 0) in vec3 a;
layout(location = 1) in vec3 b;
layout(location = 2) in float size;
$STROKE
void main() { line((view * vec4(a * 0.01 + shift, 1.0)).xyz, (view * vec4(b * 0.01 + shift, 1.0)).xyz, size); }
"""

        /** The outline crosses a triangle where its interpolated normal is square to the line of sight. */
        const val CURVE_VERTEX = """#version 300 es
layout(location = 0) in vec3 p0;
layout(location = 1) in vec3 p1;
layout(location = 2) in vec3 p2;
layout(location = 3) in vec3 n0;
layout(location = 4) in vec3 n1;
layout(location = 5) in vec3 n2;
layout(location = 6) in float size;
$STROKE
void main() {
    vec3 a = (view * vec4(p0 * 0.01 + shift, 1.0)).xyz, b = (view * vec4(p1 * 0.01 + shift, 1.0)).xyz, c = (view * vec4(p2 * 0.01 + shift, 1.0)).xyz;
    mat3 turn = mat3(view);
    float f = dot(turn * n0, -a), g = dot(turn * n1, -b), h = dot(turn * n2, -c);
    bvec3 s = greaterThan(vec3(f, g, h), vec3(0.0));
    if (all(s) || !any(s)) {
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
        A = vec2(0.0); B = vec2(0.0); P = vec2(0.0); R = 0.0; fade = 0.0;
        return;
    }
    vec3 k, i, j;                                   // k: the corner that is alone on its side
    float x, y, z;
    if (s.y == s.z) { k = a; i = b; j = c; x = f; y = g; z = h; }
    else if (s.x == s.z) { k = b; i = a; j = c; x = g; y = f; z = h; }
    else { k = c; i = a; j = b; x = h; y = f; z = g; }
    line(mix(k, i, x / (x - y)), mix(k, j, x / (x - z)), size);
}
"""

        const val STROKE_FRAGMENT = """#version 300 es
precision highp float;
flat in vec2 A, B;
flat in float R, fade;
in vec2 P;
uniform vec3 color, ground;
uniform float alpha;
out vec4 o;
void main() {
    vec2 d = B - A;
    float t = clamp(dot(P - A, d) / max(dot(d, d), 1e-6), 0.0, 1.0);
    float k = clamp(R + 0.5 - length(P - A - d * t), 0.0, 1.0) * fade * alpha;
    if (k <= 0.0) discard;
    o = vec4(mix(ground, color, k), 1.0);
}
"""
    }
}
