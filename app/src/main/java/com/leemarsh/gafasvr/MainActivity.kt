package com.leemarsh.gafasvr

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import kotlin.math.acos
import kotlin.math.min
import kotlin.math.sqrt

class MainActivity : Activity(), SensorEventListener {
    lateinit var glView: GLSurfaceView
    lateinit var web: WebHost
    lateinit var renderer: VrRenderer
    private lateinit var sm: SensorManager
    private var rot: Sensor? = null
    val hasSensor get() = rot != null

    private val raw = FloatArray(16)
    private val head = FloatArray(16)
    private val headLock = Any()
    @Volatile private var headOk = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        sm = getSystemService(SENSOR_SERVICE) as SensorManager
        rot = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

        val root = FrameLayout(this)
        web = WebHost(this)
        root.addView(web.webView, FrameLayout.LayoutParams(WebHost.W, WebHost.H))
        renderer = VrRenderer(this)
        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            preserveEGLContextOnPause = true
            setRenderer(renderer)
        }
        root.addView(glView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        askPermissions()
    }

    private fun askPermissions() {
        val need = if (Build.VERSION.SDK_INT >= 33)
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.RECORD_AUDIO)
        else
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.RECORD_AUDIO)
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        glView.queueEvent { renderer.app?.onPermissions() }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
        }
    }

    override fun onResume() {
        super.onResume()
        glView.onResume()
        rot?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST) }
    }

    override fun onPause() {
        sm.unregisterListener(this)
        renderer.app?.video?.pause()
        glView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        glView.queueEvent { renderer.app?.back() }
    }

    // Filtro contra el temblor: los movimientos muy pequeños se suavizan mucho,
    // los giros rápidos pasan casi directo (así no se siente retraso).
    private val q = FloatArray(4)
    private val qs = FloatArray(4)
    private val rv = FloatArray(4)
    private var qInit = false

    override fun onSensorChanged(e: SensorEvent) {
        SensorManager.getQuaternionFromVector(q, e.values)   // w, x, y, z
        if (!qInit) {
            System.arraycopy(q, 0, qs, 0, 4)
            qInit = true
        } else {
            var dot = qs[0] * q[0] + qs[1] * q[1] + qs[2] * q[2] + qs[3] * q[3]
            if (dot < 0f) { for (i in 0..3) q[i] = -q[i]; dot = -dot }
            val ang = 2f * acos(min(1f, dot))
            val a = (ang / 0.035f).coerceIn(0.06f, 1f)
            var n = 0f
            for (i in 0..3) { qs[i] += (q[i] - qs[i]) * a; n += qs[i] * qs[i] }
            n = sqrt(n)
            for (i in 0..3) qs[i] /= n
        }
        rv[0] = qs[1]; rv[1] = qs[2]; rv[2] = qs[3]; rv[3] = qs[0]
        SensorManager.getRotationMatrixFromVector(raw, rv)
        synchronized(headLock) {
            // El celular va acostado (horizontal) dentro de las gafas.
            SensorManager.remapCoordinateSystem(raw, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, head)
        }
        headOk = true
    }

    /** Control Bluetooth, teclado o control remoto de gafas. */
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val cmd = when (e.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_BUTTON_R2 -> "click"
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_ESCAPE -> "back"
            KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT,
            KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR -> "center"
            KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE -> "play"
            KeyEvent.KEYCODE_DPAD_UP -> "up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "down"
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_REWIND -> "left"
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "right"
            else -> null
        } ?: return super.dispatchKeyEvent(e)
        val repeatable = cmd == "up" || cmd == "down"
        if (e.action == KeyEvent.ACTION_DOWN && (e.repeatCount == 0 || (repeatable && e.repeatCount % 4 == 0))) {
            glView.queueEvent { renderer.app?.command(cmd) }
        }
        return true
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    /** Copia la orientación de la cabeza (matriz mundo→pantalla, formato OpenGL). */
    fun readHead(out: FloatArray): Boolean {
        if (!headOk) return false
        synchronized(headLock) { System.arraycopy(head, 0, out, 0, 16) }
        return true
    }
}
