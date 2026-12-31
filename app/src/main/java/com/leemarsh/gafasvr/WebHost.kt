package com.leemarsh.gafasvr

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.app.Presentation
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.InputDevice
import android.view.MotionEvent
import android.webkit.WebView
import android.webkit.WebViewClient
import java.net.URLEncoder

/**
 * El navegador vive en una pantalla virtual propia de la app (una "Presentation").
 * Esa pantalla se dibuja directo en una textura de OpenGL, así que los videos de
 * las páginas se ven a velocidad normal. Los métodos se pueden llamar desde
 * cualquier hilo: todo se pasa al hilo principal.
 */
class WebHost(private val act: MainActivity) {
    companion object {
        const val W = 1280
        const val H = 800
        private const val FAV = """<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width">
<style>body{font-family:sans-serif;background:#141419;color:#fff;margin:0;padding:24px}
h1{font-size:26px;margin:0 0 12px}p{color:#aaa;font-size:15px}
a{display:block;background:#e0303f;color:#fff;text-decoration:none;font-size:22px;font-weight:bold;padding:16px 20px;margin:10px 0;border-radius:14px}
</style></head><body><h1>Favoritos</h1><p>Abre un enlace con el botón A (o mirándolo). Usa "Escribir" o "Voz" para buscar.</p>
<a href="https://www.google.com">Google</a>
<a href="https://es.wikipedia.org">Wikipedia</a>
<a href="https://www.nacion.com">La Nación</a>
<a href="https://www.crhoy.com">CRHoy</a>
<a href="https://www.teletica.com">Teletica</a>
<a href="https://itch.io">itch.io</a>
</body></html>"""
    }

    /** WebView que nunca abre el teclado del celular (no se ve con las gafas puestas). */
    private class QuietWebView(c: android.content.Context) : WebView(c) {
        override fun onCreateInputConnection(outAttrs: android.view.inputmethod.EditorInfo): android.view.inputmethod.InputConnection? = null
        override fun onCheckIsTextEditor() = false
    }

    @Volatile var active = false
    @Volatile var status = ""
    /** La página pidió pantalla completa (por ejemplo, el botón de pantalla completa de un video). */
    @Volatile var fullscreen = false
    private val handler = Handler(Looper.getMainLooper())
    private var speech: SpeechRecognizer? = null
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var root: FrameLayout? = null
    private var wv: WebView? = null
    private var custom: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null

    /** Conecta la pantalla virtual del navegador a la textura de OpenGL. */
    fun attach(surface: Surface) = handler.post {
        val d = display
        if (d != null) { d.surface = surface; return@post }
        val dm = act.getSystemService(DisplayManager::class.java)
        val vd = dm.createVirtualDisplay("gafas-web", W, H, 220, surface, 0)
        display = vd
        val pres = Presentation(act, vd.display)
        val fl = FrameLayout(pres.context)
        val w = QuietWebView(pres.context)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.mediaPlaybackRequiresUserGesture = false
        // Control virtual para juegos web (ver GamePad.kt).
        w.addJavascriptInterface(GamePad.Bridge(), "GafasPad")
        val early = try {
            androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)
        } catch (e: Throwable) { false }
        if (early) androidx.webkit.WebViewCompat.addDocumentStartJavaScript(w, GamePad.SCRIPT, setOf("*"))
        w.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                view.evaluateJavascript(GamePad.SCRIPT, null)
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                custom?.let { fl.removeView(it) }
                custom = view
                customCallback = callback
                fl.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                fullscreen = true
            }
            override fun onHideCustomView() {
                custom?.let { fl.removeView(it) }
                custom = null
                customCallback = null
                fullscreen = false
            }
        }
        fl.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        pres.setContentView(fl)
        try { pres.show() } catch (e: Exception) { status = "No se pudo abrir el navegador" }
        presentation = pres
        root = fl
        wv = w
        w.loadDataWithBaseURL("https://favoritos.local/", FAV, "text/html", "utf-8", null)
    }

    /** Lo que recibe los toques: el video en pantalla completa, o la página. */
    private fun target(): View? = custom ?: wv

    fun click(x: Float, y: Float) = handler.post {
        val v = target() ?: return@post
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0)
        down.source = InputDevice.SOURCE_TOUCHSCREEN
        v.dispatchTouchEvent(down)
        down.recycle()
        val up = MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, x, y, 0)
        up.source = InputDevice.SOURCE_TOUCHSCREEN
        v.dispatchTouchEvent(up)
        up.recycle()
    }

    /** Pasa el control Bluetooth directo a la página (para juegos). Solo desde el hilo principal. */
    fun sendKey(e: android.view.KeyEvent): Boolean = target()?.dispatchKeyEvent(e) ?: false
    fun sendMotion(e: MotionEvent): Boolean = target()?.dispatchGenericMotionEvent(e) ?: false
    fun focusPage() = handler.post { wv?.requestFocus() }

    fun scroll(dy: Int) = handler.post { wv?.scrollBy(0, dy) }

    fun back() = handler.post {
        val w = wv ?: return@post
        if (custom != null) { customCallback?.onCustomViewHidden(); return@post }
        if (w.canGoBack()) w.goBack() else favorites()
    }

    /** Sale de la pantalla completa que pidió la página. */
    fun exitFullscreen() = handler.post {
        if (custom != null) customCallback?.onCustomViewHidden()
        wv?.evaluateJavascript("if(document.fullscreenElement)document.exitFullscreen();", null)
    }

    /** Pausa o sigue el video de la página. */
    fun toggleVideo() = handler.post {
        wv?.evaluateJavascript("(function(){var v=document.querySelector('video');if(!v)return;if(v.paused)v.play();else v.pause();})()", null)
    }

    fun favorites() = handler.post {
        wv?.loadDataWithBaseURL("https://favoritos.local/", FAV, "text/html", "utf-8", null)
    }

    fun voice() = handler.post {
        if (!SpeechRecognizer.isRecognitionAvailable(act)) {
            status = "Este celular no tiene reconocimiento de voz"
            return@post
        }
        if (act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status = "Falta el permiso del micrófono (dalo en Ajustes)"
            return@post
        }
        val sr = speech ?: SpeechRecognizer.createSpeechRecognizer(act).also { speech = it }
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { status = "Escuchando… di lo que quieres buscar" }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { status = "Pensando…" }
            override fun onError(error: Int) { status = "No te entendí, intenta otra vez" }
            override fun onResults(results: Bundle?) {
                val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (t.isNullOrBlank()) { status = "No te entendí, intenta otra vez"; return }
                status = "Buscando: $t"
                wv?.loadUrl("https://www.google.com/search?q=" + URLEncoder.encode(t, "UTF-8"))
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-CR")
        status = "Preparando el micrófono…"
        sr.startListening(i)
    }

    /** Abre una dirección o busca en Google. */
    fun go(text: String) = handler.post {
        val t = text.trim()
        if (t.isEmpty()) return@post
        val url = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            !t.contains(' ') && t.contains('.') -> "https://$t"
            else -> "https://www.google.com/search?q=" + URLEncoder.encode(t, "UTF-8")
        }
        status = ""
        wv?.loadUrl(url)
    }

    /** Escribe el texto en la casilla de la página que tenga el foco. */
    fun insertText(text: String) = handler.post {
        val js = "(function(t){var e=document.activeElement;" +
            "if(!e||!(e.tagName=='INPUT'||e.tagName=='TEXTAREA'||e.isContentEditable))return 'no';" +
            "if(e.isContentEditable){document.execCommand('insertText',false,t);return 'ok';}" +
            "var p=e.tagName=='INPUT'?HTMLInputElement.prototype:HTMLTextAreaElement.prototype;" +
            "Object.getOwnPropertyDescriptor(p,'value').set.call(e,e.value+t);" +
            "e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));" +
            "return 'ok';})(" + org.json.JSONObject.quote(text) + ")"
        wv?.evaluateJavascript(js) { r ->
            status = if (r != null && r.contains("ok")) "Listo, texto escrito en la página"
                     else "Primero toca una casilla de la página y luego escribe"
        }
    }

    /** Aprieta Enter dentro de la página (por ejemplo, para enviar una búsqueda). */
    fun pressEnter() = handler.post {
        val w = wv ?: return@post
        w.requestFocus()
        w.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER))
        w.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER))
    }

    /** Pausa los videos de la página cuando sales de Internet. */
    fun pauseAll() = handler.post {
        wv?.evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(m){m.pause()})", null)
    }

    fun destroy() {
        handler.removeCallbacksAndMessages(null)
        speech?.destroy()
        wv?.destroy()
        try { presentation?.dismiss() } catch (e: Exception) { }
        display?.release()
    }
}
