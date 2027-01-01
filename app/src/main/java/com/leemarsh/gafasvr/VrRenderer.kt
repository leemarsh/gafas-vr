package com.leemarsh.gafasvr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.atan2

/**
 * Dibuja la sala dos veces (un ojo en cada mitad de la pantalla) y calcula
 * hacia dónde miras con el giroscopio.
 */
class VrRenderer(private val act: MainActivity) : GLSurfaceView.Renderer {
    @Volatile var app: VrApp? = null
    @Volatile var recenterPending = true

    private var p2d = 0
    private var pOes = 0
    private var pCur = 0
    private lateinit var quad: Mesh
    private lateinit var sphere: Mesh
    private var floorTex = 0
    private var w = 1
    private var h = 1
    private var recenterYaw = 0f
    private var awaySince = 0L

    private val proj = FloatArray(16)
    private val eyeProj = FloatArray(16)
    private val shiftM = FloatArray(16)
    private val sensor = FloatArray(16)
    private val world = FloatArray(16).also { Matrix.setRotateM(it, 0, 90f, 1f, 0f, 0f) }
    private val ry = FloatArray(16)
    private val view = FloatArray(16)
    private val eyeView = FloatArray(16)
    private val eyeT = FloatArray(16)
    private val tmp = FloatArray(16)
    private val inv = FloatArray(16)
    private val mvp = FloatArray(16)
    private val model = FloatArray(16)
    private val gaze = FloatArray(4)
    private val fwd = floatArrayOf(0f, 0f, -1f, 0f)
    private val floorModel = FloatArray(16).also {
        Matrix.setIdentityM(it, 0)
        Matrix.translateM(it, 0, 0f, -1.6f, 0f)
        Matrix.rotateM(it, 0, -90f, 1f, 0f, 0f)
        Matrix.scaleM(it, 0, 40f, 40f, 1f)
    }

    companion object {
        const val IPD = 0.064f
        private const val VS = """
uniform mat4 uMvp; uniform vec2 uUvScale;
attribute vec4 aPos; attribute vec2 aUv; varying vec2 vUv;
void main(){ gl_Position = uMvp * aPos; vUv = aUv * uUvScale; }"""
        private const val FS_2D = """
precision mediump float; uniform sampler2D uTex; varying vec2 vUv;
void main(){ gl_FragColor = texture2D(uTex, vUv); }"""
        private const val FS_OES = """
#extension GL_OES_EGL_image_external : require
precision mediump float; uniform samplerExternalOES uTex; uniform mat4 uSt; uniform vec4 uRect; varying vec2 vUv;
void main(){ vec2 b = uRect.xy + vUv * uRect.zw; vec2 t = (uSt * vec4(b.x, 1.0 - b.y, 0.0, 1.0)).xy; gl_FragColor = texture2D(uTex, t); }"""
        private const val FS_CUR = """
precision mediump float; uniform float uProg; varying vec2 vUv;
void main(){
  vec2 p = vUv * 2.0 - 1.0; float r = length(p);
  float a = fract(atan(p.x, -p.y) / 6.28318 + 1.0);
  vec4 c = vec4(0.0);
  if (r < 0.2) c = vec4(1.0);
  else if (r > 0.62 && r < 0.95) c = (uProg > 0.0 && a < uProg) ? vec4(0.88, 0.19, 0.25, 1.0) : vec4(1.0, 1.0, 1.0, 0.45);
  if (c.a == 0.0) discard;
  gl_FragColor = vec4(c.rgb * c.a, c.a);
}"""
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        p2d = Gl.program(VS, FS_2D)
        pOes = Gl.program(VS, FS_OES)
        pCur = Gl.program(VS, FS_CUR)
        quad = Mesh.quad()
        sphere = Mesh.sphere(20f)
        floorTex = makeFloor()
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glClearColor(0.03f, 0.03f, 0.05f, 1f)
        app?.releaseAll()
        app = VrApp(act, this).also { it.showHome() }
    }

    private fun makeFloor(): Int {
        val b = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(0xFF0E0E15.toInt())
        val p = Paint().apply { color = 0xFF2C2C3C.toInt() }
        c.drawRect(0f, 0f, 256f, 4f, p)
        c.drawRect(0f, 0f, 4f, 256f, p)
        val t = Gl.newTex(repeat = true)
        Gl.upload(t, b)
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
        b.recycle()
        return t
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        w = width
        h = height
        Matrix.perspectiveM(proj, 0, 85f, (w / 2f) / h, 0.1f, 100f)
    }

    override fun onDrawFrame(gl: GL10?) {
        val a = app ?: return
        val now = SystemClock.uptimeMillis()
        val hasHead = act.readHead(sensor)

        if (recenterPending && hasHead) {
            recenterPending = false
            Matrix.multiplyMM(tmp, 0, sensor, 0, world, 0)
            Matrix.invertM(inv, 0, tmp, 0)
            Matrix.multiplyMV(gaze, 0, inv, 0, fwd, 0)
            recenterYaw = -Math.toDegrees(atan2(gaze[0].toDouble(), -gaze[2].toDouble())).toFloat()
        }
        Matrix.setRotateM(ry, 0, recenterYaw, 0f, 1f, 0f)
        if (hasHead) {
            Matrix.multiplyMM(tmp, 0, world, 0, ry, 0)
            Matrix.multiplyMM(view, 0, sensor, 0, tmp, 0)
        } else {
            System.arraycopy(ry, 0, view, 0, 16)
        }
        Matrix.invertM(inv, 0, view, 0)
        Matrix.multiplyMV(gaze, 0, inv, 0, fwd, 0)
        // Pantalla fija (modo cómodo): la imagen no se mueve con la cabeza.
        // Si miras bien abajo, vuelve a seguirte para que alcances los botones de salir.
        if (a.lockView && gaze[1] > -0.62f) {
            Matrix.setIdentityM(view, 0)
            gaze[0] = 0f; gaze[1] = 0f; gaze[2] = -1f
        }

        // Si miras muy de lado por un rato (y no estás en 360°), la vista se centra sola.
        val side = Math.toDegrees(atan2(gaze[0].toDouble(), -gaze[2].toDouble()))
        if (hasHead && !a.sphereVideo && a.sphereTex == 0 && !a.cinema && kotlin.math.abs(side) > 65) {
            if (awaySince == 0L) awaySince = now
            else if (now - awaySince > 1500) { recenterPending = true; awaySince = 0L }
        } else awaySince = 0L

        a.update(gaze, now)
        a.prepareTextures()

        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        for (eye in 0..1) {
            GLES20.glViewport(eye * w / 2, 0, w / 2, h)
            val shift = if (eye == 0) IPD / 2 else -IPD / 2
            Matrix.setIdentityM(eyeT, 0)
            Matrix.translateM(eyeT, 0, shift, 0f, 0f)
            Matrix.multiplyMM(eyeView, 0, eyeT, 0, view, 0)
            drawEye(a, eye, shift)
        }
    }

    private fun drawEye(a: VrApp, eye: Int, shift: Float) {
        // Separación de ojos de la persona: mueve cada imagen hacia afuera o hacia adentro.
        val sep = if (eye == 0) -a.eyeSep else a.eyeSep
        Matrix.setIdentityM(shiftM, 0)
        Matrix.translateM(shiftM, 0, sep, 0f, 0f)
        Matrix.multiplyMM(eyeProj, 0, shiftM, 0, proj, 0)
        // Fondo: esfera 360 o piso con cuadrícula.
        val v = a.video
        if (a.sphereVideo && v.prepared && v.tex != 0) {
            Matrix.multiplyMM(mvp, 0, eyeProj, 0, view, 0)
            drawOes(sphere, mvp, v.tex, v.stMat, 0f, 0f, 1f, 1f)
        } else if (a.sphereTex != 0) {
            Matrix.multiplyMM(mvp, 0, eyeProj, 0, view, 0)
            draw2d(sphere, mvp, a.sphereTex, 1f)
        } else if (!a.cinema) {
            Matrix.multiplyMM(tmp, 0, eyeView, 0, floorModel, 0)
            Matrix.multiplyMM(mvp, 0, eyeProj, 0, tmp, 0)
            draw2d(quad, mvp, floorTex, 40f)
        }

        for (p in a.panels) {
            Matrix.multiplyMM(tmp, 0, eyeView, 0, p.model, 0)
            Matrix.multiplyMM(mvp, 0, eyeProj, 0, tmp, 0)
            when (p.kind) {
                Kind.VIDEO -> if (v.prepared && v.tex != 0) {
                    when (a.videoMode) {
                        1 -> drawOes(quad, mvp, v.tex, v.stMat, if (eye == 0) 0f else 0.5f, 0f, 0.5f, 1f)
                        else -> drawOes(quad, mvp, v.tex, v.stMat, 0f, 0f, 1f, 1f)
                    }
                }
                Kind.WEB -> drawOes(quad, mvp, a.webTex, a.webMat, 0f, 0f, 1f, 1f)
                else -> if (p.tex != 0) draw2d(quad, mvp, p.tex, 1f)
            }
        }

        // Punto de mira: a la distancia de lo que estás mirando.
        val d = a.hitDist ?: 3f
        val s = 0.035f * d
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, shift, 0f, -d)
        Matrix.scaleM(model, 0, s, s, 1f)
        Matrix.multiplyMM(mvp, 0, eyeProj, 0, model, 0)
        GLES20.glUseProgram(pCur)
        GLES20.glUniformMatrix4fv(u(pCur, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniform2f(u(pCur, "uUvScale"), 1f, 1f)
        GLES20.glUniform1f(u(pCur, "uProg"), a.progress)
        quad.draw()
    }

    private fun u(p: Int, n: String) = GLES20.glGetUniformLocation(p, n)

    private fun draw2d(m: Mesh, mvp: FloatArray, tex: Int, uvs: Float) {
        GLES20.glUseProgram(p2d)
        GLES20.glUniformMatrix4fv(u(p2d, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniform2f(u(p2d, "uUvScale"), uvs, uvs)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glUniform1i(u(p2d, "uTex"), 0)
        m.draw()
    }

    private fun drawOes(m: Mesh, mvp: FloatArray, tex: Int, st: FloatArray, x: Float, y: Float, sw: Float, sh: Float) {
        GLES20.glUseProgram(pOes)
        GLES20.glUniformMatrix4fv(u(pOes, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniform2f(u(pOes, "uUvScale"), 1f, 1f)
        GLES20.glUniformMatrix4fv(u(pOes, "uSt"), 1, false, st, 0)
        GLES20.glUniform4f(u(pOes, "uRect"), x, y, sw, sh)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glUniform1i(u(pOes, "uTex"), 0)
        m.draw()
    }
}
