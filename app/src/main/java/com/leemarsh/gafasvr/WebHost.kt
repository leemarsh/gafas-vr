package com.leemarsh.gafasvr

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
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
 * Un navegador escondido detrás de la vista VR. Cada 120 ms se copia su imagen
 * a un Bitmap que la sala muestra en un panel. Los métodos se pueden llamar desde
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
</style></head><body><h1>Favoritos</h1><p>Mira un enlace 2 segundos para abrirlo. Usa "Buscar por voz" para buscar en Google.</p>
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

    val webView: WebView = QuietWebView(act)
    val bmp: Bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
    val lock = Any()
    @Volatile var ready = false
    @Volatile var active = false
    @Volatile var status = ""
    private val handler = Handler(Looper.getMainLooper())
    private var speech: SpeechRecognizer? = null

    private val tick = object : Runnable {
        override fun run() {
            if (active) {
                synchronized(lock) {
                    val c = Canvas(bmp)
                    c.drawColor(Color.WHITE)
                    c.translate(-webView.scrollX.toFloat(), -webView.scrollY.toFloat())
                    webView.draw(c)
                }
                ready = true
            }
            handler.postDelayed(this, 120)
        }
    }

    init {
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.useWideViewPort = true
        webView.settings.loadWithOverviewMode = true
        webView.webViewClient = WebViewClient()
        webView.loadDataWithBaseURL("https://favoritos.local/", FAV, "text/html", "utf-8", null)
        handler.post(tick)
    }

    fun click(x: Float, y: Float) = handler.post {
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0)
        down.source = InputDevice.SOURCE_TOUCHSCREEN
        webView.dispatchTouchEvent(down)
        down.recycle()
        val up = MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, x, y, 0)
        up.source = InputDevice.SOURCE_TOUCHSCREEN
        webView.dispatchTouchEvent(up)
        up.recycle()
    }

    fun scroll(dy: Int) = handler.post { webView.scrollBy(0, dy) }

    fun back() = handler.post {
        if (webView.canGoBack()) webView.goBack() else favorites()
    }

    fun favorites() = handler.post {
        webView.loadDataWithBaseURL("https://favoritos.local/", FAV, "text/html", "utf-8", null)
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
                webView.loadUrl("https://www.google.com/search?q=" + URLEncoder.encode(t, "UTF-8"))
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
        webView.loadUrl(url)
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
        webView.evaluateJavascript(js) { r ->
            status = if (r != null && r.contains("ok")) "Listo, texto escrito en la página"
                     else "Primero toca una casilla de la página y luego escribe"
        }
    }

    /** Aprieta Enter dentro de la página (por ejemplo, para enviar una búsqueda). */
    fun pressEnter() = handler.post {
        webView.requestFocus()
        webView.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER))
        webView.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER))
    }

    fun destroy() {
        handler.removeCallbacksAndMessages(null)
        speech?.destroy()
        webView.destroy()
    }
}
