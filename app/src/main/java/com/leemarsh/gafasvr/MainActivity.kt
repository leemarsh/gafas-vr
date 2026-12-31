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
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import kotlin.math.abs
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
        renderer = VrRenderer(this)
        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            preserveEGLContextOnPause = true
            setRenderer(renderer)
        }
        root.addView(glView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        askPermissions()
        padHandler.post(padLoop)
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
            val a = (ang / 0.02f).coerceIn(0.2f, 1f)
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
    private val exitGame = Runnable {
        selDown = false; startDown = false
        GamePad.reset()
        glView.queueEvent { renderer.app?.setGameMode(false) }
    }
    private var selDown = false
    private var startDown = false

    private fun fromPad(e: android.view.InputEvent) =
        (e.source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
        (e.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val app = renderer.app
        // Modo juego: todo lo del control va al juego, menos Select + Start (o el botón central) para salir.
        if (app != null && app.gameMode && (isGamepadKey(e.keyCode) || fromPad(e))) {
            val down = e.action == KeyEvent.ACTION_DOWN
            if (e.keyCode == KeyEvent.KEYCODE_BUTTON_SELECT) selDown = down
            if (e.keyCode == KeyEvent.KEYCODE_BUTTON_START) startDown = down
            // Mantener Start o Select 2 segundos también sale.
            if (e.keyCode == KeyEvent.KEYCODE_BUTTON_START || e.keyCode == KeyEvent.KEYCODE_BUTTON_SELECT ||
                e.keyCode == KeyEvent.KEYCODE_MENU) {
                if (down && e.repeatCount == 0) padHandler.postDelayed(exitGame, 2000)
                if (!down) padHandler.removeCallbacks(exitGame)
            }
            if ((e.keyCode == KeyEvent.KEYCODE_BUTTON_MODE && down) || (selDown && startDown)) {
                selDown = false; startDown = false
                glView.queueEvent { renderer.app?.setGameMode(false) }
                return true
            }
            GamePad.key(e)
            return true
        }
        // Teclado Bluetooth físico mientras el teclado VR está abierto: escribe directo.
        if (app != null && app.keyboardOpen && !isGamepadKey(e.keyCode)) {
            val t = when (e.keyCode) {
                KeyEvent.KEYCODE_DEL -> "\b"
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "\n"
                else -> e.unicodeChar.takeIf { it != 0 }?.let { String(Character.toChars(it)) }
            }
            if (t != null && e.keyCode != KeyEvent.KEYCODE_BACK) {
                if (e.action == KeyEvent.ACTION_DOWN) glView.queueEvent { renderer.app?.kbInput(t) }
                return true
            }
        }
        val cmd = when (e.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE -> "click"
            KeyEvent.KEYCODE_BUTTON_R2 -> "zoomIn"
            KeyEvent.KEYCODE_BUTTON_L2 -> "zoomOut"
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_ESCAPE -> "back"
            KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_START,
            KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR -> "center"
            KeyEvent.KEYCODE_BUTTON_SELECT -> "keyboard"
            KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE -> "play"
            KeyEvent.KEYCODE_DPAD_UP -> "up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "down"
            KeyEvent.KEYCODE_DPAD_LEFT -> "left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND -> "prev"
            KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "next"
            else -> null
        } ?: return super.dispatchKeyEvent(e)
        val repeatable = cmd == "up" || cmd == "down" || cmd == "left" || cmd == "right" || cmd == "zoomIn" || cmd == "zoomOut"
        if (e.action == KeyEvent.ACTION_DOWN && (e.repeatCount == 0 || (repeatable && e.repeatCount % 3 == 0))) {
            glView.queueEvent { renderer.app?.command(cmd) }
        }
        return true
    }

    private fun isGamepadKey(k: Int) = KeyEvent.isGamepadButton(k) ||
        k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN ||
        k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT || k == KeyEvent.KEYCODE_DPAD_CENTER

    // Palancas del control: la izquierda (y la cruceta analógica) mueve entre botones,
    // la derecha sube y baja las páginas.
    private var stickDir = ""
    private var trigDir = ""
    private var stickNext = 0L
    @Volatile private var scrollSpeed = 0f
    private val padHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val padLoop = object : Runnable {
        override fun run() {
            val now = android.os.SystemClock.uptimeMillis()
            if (stickDir.isNotEmpty() && now >= stickNext) {
                val d = stickDir
                glView.queueEvent { renderer.app?.command(d) }
                stickNext = now + 260
            }
            if (scrollSpeed != 0f && web.active) web.scroll((scrollSpeed * 45).toInt())
            padHandler.postDelayed(this, 40)
        }
    }

    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (renderer.app?.gameMode == true && fromPad(e)) {
            stickDir = ""; scrollSpeed = 0f; trigDir = ""
            GamePad.motion(e)
            return true
        }
        if (e.source and InputDevice.SOURCE_JOYSTICK != InputDevice.SOURCE_JOYSTICK || e.action != MotionEvent.ACTION_MOVE)
            return super.onGenericMotionEvent(e)
        val hx = e.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y)
        val x = if (abs(hx) > 0.5f) hx else e.getAxisValue(MotionEvent.AXIS_X)
        val y = if (abs(hy) > 0.5f) hy else e.getAxisValue(MotionEvent.AXIS_Y)
        val dir = when {
            abs(x) < 0.6f && abs(y) < 0.6f -> ""
            abs(x) > abs(y) -> if (x > 0) "right" else "left"
            else -> if (y > 0) "down" else "up"
        }
        if (dir != stickDir) {
            stickDir = dir
            if (dir.isNotEmpty()) {
                glView.queueEvent { renderer.app?.command(dir) }
                stickNext = android.os.SystemClock.uptimeMillis() + 420   // luego se repite mientras la sostengas
            }
        }
        // Gatillos analógicos: R2 agranda, L2 achica.
        val trig = when {
            maxOf(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS)) > 0.6f -> "zoomIn"
            maxOf(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE)) > 0.6f -> "zoomOut"
            else -> ""
        }
        if (trig != trigDir) {
            trigDir = trig
            if (trig.isNotEmpty()) glView.queueEvent { renderer.app?.command(trig) }
        }
        val rz = e.getAxisValue(MotionEvent.AXIS_RZ)
        scrollSpeed = if (abs(rz) > 0.25f) rz else 0f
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
