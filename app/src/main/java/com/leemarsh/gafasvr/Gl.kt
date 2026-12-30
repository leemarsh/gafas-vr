package com.leemarsh.gafasvr

import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Pequeñas ayudas de OpenGL ES 2.0. */
object Gl {
    fun program(vs: String, fs: String): Int {
        val v = shader(GLES20.GL_VERTEX_SHADER, vs)
        val f = shader(GLES20.GL_FRAGMENT_SHADER, fs)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, v)
        GLES20.glAttachShader(p, f)
        GLES20.glBindAttribLocation(p, 0, "aPos")
        GLES20.glBindAttribLocation(p, 1, "aUv")
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("Error al enlazar shader: " + GLES20.glGetProgramInfoLog(p))
        return p
    }

    private fun shader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("Error en shader: " + GLES20.glGetShaderInfoLog(s))
        return s
    }

    fun newTex(target: Int = GLES20.GL_TEXTURE_2D, repeat: Boolean = false): Int {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(target, t[0])
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        val wrap = if (repeat) GLES20.GL_REPEAT else GLES20.GL_CLAMP_TO_EDGE
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, wrap)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, wrap)
        return t[0]
    }

    fun upload(tex: Int, bmp: Bitmap) {
        if (bmp.isRecycled) return
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
    }

    fun deleteTex(t: Int) {
        if (t != 0) GLES20.glDeleteTextures(1, intArrayOf(t), 0)
    }
}

/** Malla con vértices x,y,z,u,v. */
class Mesh(verts: FloatArray, idx: ShortArray) {
    private val vb: FloatBuffer = ByteBuffer.allocateDirect(verts.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(verts); position(0) }
    private val ib: ShortBuffer = ByteBuffer.allocateDirect(idx.size * 2)
        .order(ByteOrder.nativeOrder()).asShortBuffer().apply { put(idx); position(0) }
    private val count = idx.size

    fun draw() {
        vb.position(0)
        GLES20.glVertexAttribPointer(0, 3, GLES20.GL_FLOAT, false, 20, vb)
        GLES20.glEnableVertexAttribArray(0)
        vb.position(3)
        GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, 20, vb)
        GLES20.glEnableVertexAttribArray(1)
        ib.position(0)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, count, GLES20.GL_UNSIGNED_SHORT, ib)
    }

    companion object {
        /** Cuadro de 1x1 centrado; uv (0,0) arriba a la izquierda. */
        fun quad() = Mesh(
            floatArrayOf(
                -0.5f, 0.5f, 0f, 0f, 0f,
                0.5f, 0.5f, 0f, 1f, 0f,
                0.5f, -0.5f, 0f, 1f, 1f,
                -0.5f, -0.5f, 0f, 0f, 1f
            ),
            shortArrayOf(0, 1, 2, 0, 2, 3)
        )

        /** Esfera vista desde adentro, para fotos y videos 360 (equirectangular). */
        fun sphere(r: Float, lat: Int = 32, lon: Int = 64): Mesh {
            val v = FloatArray((lat + 1) * (lon + 1) * 5)
            var k = 0
            for (i in 0..lat) {
                val vv = i.toFloat() / lat
                val phi = vv * PI
                for (j in 0..lon) {
                    val u = j.toFloat() / lon
                    val a = (u - 0.5) * 2.0 * PI
                    v[k++] = (r * sin(phi) * sin(a)).toFloat()
                    v[k++] = (r * cos(phi)).toFloat()
                    v[k++] = (-r * sin(phi) * cos(a)).toFloat()
                    v[k++] = u
                    v[k++] = vv
                }
            }
            val idx = ShortArray(lat * lon * 6)
            k = 0
            for (i in 0 until lat) for (j in 0 until lon) {
                val a = i * (lon + 1) + j
                val b = a + lon + 1
                idx[k++] = a.toShort(); idx[k++] = b.toShort(); idx[k++] = (a + 1).toShort()
                idx[k++] = (a + 1).toShort(); idx[k++] = b.toShort(); idx[k++] = (b + 1).toShort()
            }
            return Mesh(v, idx)
        }
    }
}
