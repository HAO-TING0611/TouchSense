package edu.saihs.touchsense.ui.glove

import android.opengl.GLES30
import android.util.Log

/** A vertex and a fragment shader, compiled and linked in the current OpenGL ES 3.0 context. Throws when they don't fit together. */
internal class GlProgram(vertex: String, fragment: String) {
    private val id = GLES30.glCreateProgram()
    private val places = HashMap<String, Int>()

    init {
        for ((type, source) in listOf(GLES30.GL_VERTEX_SHADER to vertex, GLES30.GL_FRAGMENT_SHADER to fragment)) {
            val shader = GLES30.glCreateShader(type)
            GLES30.glShaderSource(shader, source)
            GLES30.glCompileShader(shader)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) Log.e("GlProgram", "shader: " + GLES30.glGetShaderInfoLog(shader))
            GLES30.glAttachShader(id, shader)
            GLES30.glDeleteShader(shader)
        }
        GLES30.glLinkProgram(id)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "program: " + GLES30.glGetProgramInfoLog(id) }
    }

    fun use() = GLES30.glUseProgram(id)

    /** Where the uniform [name] is. */
    operator fun get(name: String) = places.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }
}
