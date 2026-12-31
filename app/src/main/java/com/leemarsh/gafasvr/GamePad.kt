package com.leemarsh.gafasvr

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.webkit.JavascriptInterface
import kotlin.math.abs
import kotlin.math.max

/**
 * Control virtual para las páginas web. En modo juego, la app guarda aquí el estado
 * del control Bluetooth y la página lo lee como si fuera un control "standard"
 * (el mismo formato que usan GeForce NOW, Xbox Cloud y casi todos los juegos web).
 */
object GamePad {
    @Volatile var active = false
    private val b = FloatArray(17)
    private val a = FloatArray(4)
    private val dpadKey = FloatArray(4)
    private val dpadHat = FloatArray(4)
    private val lock = Any()

    private fun index(k: Int) = when (k) {
        KeyEvent.KEYCODE_BUTTON_A -> 0
        KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK -> 1
        KeyEvent.KEYCODE_BUTTON_X -> 2
        KeyEvent.KEYCODE_BUTTON_Y -> 3
        KeyEvent.KEYCODE_BUTTON_L1 -> 4
        KeyEvent.KEYCODE_BUTTON_R1 -> 5
        KeyEvent.KEYCODE_BUTTON_L2 -> 6
        KeyEvent.KEYCODE_BUTTON_R2 -> 7
        KeyEvent.KEYCODE_BUTTON_SELECT -> 8
        KeyEvent.KEYCODE_BUTTON_START -> 9
        KeyEvent.KEYCODE_BUTTON_THUMBL -> 10
        KeyEvent.KEYCODE_BUTTON_THUMBR -> 11
        KeyEvent.KEYCODE_DPAD_UP -> 12
        KeyEvent.KEYCODE_DPAD_DOWN -> 13
        KeyEvent.KEYCODE_DPAD_LEFT -> 14
        KeyEvent.KEYCODE_DPAD_RIGHT -> 15
        else -> -1
    }

    fun key(e: KeyEvent) {
        val i = index(e.keyCode)
        if (i < 0) return
        val v = if (e.action == KeyEvent.ACTION_UP) 0f else 1f
        synchronized(lock) {
            if (i in 12..15) { dpadKey[i - 12] = v; b[i] = max(dpadKey[i - 12], dpadHat[i - 12]) } else b[i] = v
        }
    }

    private fun dz(v: Float) = if (abs(v) < 0.08f) 0f else v

    fun motion(e: MotionEvent) {
        synchronized(lock) {
            a[0] = dz(e.getAxisValue(MotionEvent.AXIS_X))
            a[1] = dz(e.getAxisValue(MotionEvent.AXIS_Y))
            a[2] = dz(e.getAxisValue(MotionEvent.AXIS_Z))
            a[3] = dz(e.getAxisValue(MotionEvent.AXIS_RZ))
            val lt = max(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE))
            val rt = max(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS))
            if (e.device?.getMotionRange(MotionEvent.AXIS_LTRIGGER) != null || e.device?.getMotionRange(MotionEvent.AXIS_BRAKE) != null) b[6] = lt
            if (e.device?.getMotionRange(MotionEvent.AXIS_RTRIGGER) != null || e.device?.getMotionRange(MotionEvent.AXIS_GAS) != null) b[7] = rt
            val hx = e.getAxisValue(MotionEvent.AXIS_HAT_X)
            val hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y)
            dpadHat[0] = if (hy < -0.5f) 1f else 0f
            dpadHat[1] = if (hy > 0.5f) 1f else 0f
            dpadHat[2] = if (hx < -0.5f) 1f else 0f
            dpadHat[3] = if (hx > 0.5f) 1f else 0f
            for (i in 0..3) b[12 + i] = max(dpadKey[i], dpadHat[i])
        }
    }

    fun reset() = synchronized(lock) { b.fill(0f); a.fill(0f); dpadKey.fill(0f); dpadHat.fill(0f) }

    /** Lo que la página llama para leer el control. */
    class Bridge {
        @JavascriptInterface fun on(): Boolean = active
        @JavascriptInterface fun state(): String {
            if (!active) return ""
            synchronized(lock) {
                return "{\"b\":[" + b.joinToString(",") + "],\"a\":[" + a.joinToString(",") + "]}"
            }
        }
    }

    /** Reemplaza navigator.getGamepads() en la página por nuestro control. */
    const val SCRIPT = """(function(){
if(window.__gafasPad||typeof GafasPad==='undefined')return;window.__gafasPad=true;
var orig=navigator.getGamepads?navigator.getGamepads.bind(navigator):null;
function make(){var s=GafasPad.state();if(!s)return null;var d=JSON.parse(s);
var bt=d.b.map(function(v){return{pressed:v>0.5,touched:v>0.1,value:v};});
return{id:'Xbox 360 Controller (STANDARD GAMEPAD Vendor: 045e Product: 028e)',index:0,connected:true,
mapping:'standard',timestamp:performance.now(),buttons:bt,axes:d.a,hapticActuators:[],vibrationActuator:null};}
var fn=function(){var p=make();if(!p)return orig?orig():[];return[p,null,null,null];};
try{Object.defineProperty(Navigator.prototype,'getGamepads',{value:fn,configurable:true,writable:true});}catch(e){}
try{Object.defineProperty(navigator,'getGamepads',{value:fn,configurable:true,writable:true});}catch(e){}
var shown=false;
setInterval(function(){var on=GafasPad.on();
if(on&&!shown){shown=true;var e=new Event('gamepadconnected');Object.defineProperty(e,'gamepad',{value:make()});window.dispatchEvent(e);}
if(!on&&shown){shown=false;var e2=new Event('gamepaddisconnected');Object.defineProperty(e2,'gamepad',{value:{index:0,connected:false,id:'',buttons:[],axes:[]}});window.dispatchEvent(e2);}
},400);})();"""
}
