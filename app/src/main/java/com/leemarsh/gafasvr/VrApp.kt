package com.leemarsh.gafasvr

import android.graphics.Bitmap
import android.net.Uri
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.max

/**
 * Las pantallas de la app: inicio, películas, fotos e internet.
 * Todo corre en el hilo de OpenGL; lo lento (leer fotos) va a otro hilo.
 */
class VrApp(private val act: MainActivity, private val r: VrRenderer) {
    companion object {
        const val DWELL = 1600L      // milisegundos mirando para hacer clic
        const val DWELL_WEB = 2600L  // dentro de una página se espera más, para poder leer
        const val COOLDOWN = 700L    // pausa después de cada clic
        private val MODES = arrayOf("Plano", "3D lado a lado", "360°")
    }

    var panels: List<Panel> = emptyList()
        private set
    val video = VideoHost(act)
    var videoMode = 0
        private set
    var sphereTex = 0
        private set
    var sphereVideo = false
        private set
    @Volatile var hitDist: Float? = null
    @Volatile var progress = 0f

    private val prefs = act.getSharedPreferences("gafas", android.content.Context.MODE_PRIVATE)
    /** Si el punto toca solo al quedarse quieto. Se apaga al usar el control Bluetooth. */
    private var gazeClick = prefs.getBoolean("gazeClick", true)
    /** Tamaño de la pantalla principal (películas, internet, fotos). */
    private var zoom = prefs.getFloat("zoom" + prefs.getInt("profile", 0), prefs.getFloat("zoom", 1.3f))
    private var content: Panel? = null
    /** Perfiles de la familia: cada persona guarda su separación de ojos y su tamaño. */
    private var profile = prefs.getInt("profile", 0)
    @Volatile var eyeSep = prefs.getFloat("sep$profile", 0f)
        private set
    /** Modo cómodo: en el modo cine la pantalla queda fija frente a ti (marea mucho menos). */
    private var fixedCinema = prefs.getBoolean("fixedCinema", true)
    val lockView get() = cinema && fixedCinema
    private val bg = Executors.newSingleThreadExecutor()

    // Textura donde se dibuja el navegador (con sus videos).
    val webTex = Gl.newTex(android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
    private val webSt = android.graphics.SurfaceTexture(webTex).apply { setDefaultBufferSize(WebHost.W, WebHost.H) }
    private val webSurface = android.view.Surface(webSt)
    val webMat = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
    @Volatile private var webFrame = false

    /** Modo cine: pantalla gigante, sala a oscuras y sin controles a la vista. */
    var cinema = false
        private set
    private var lastFullscreen = false

    init {
        webSt.setOnFrameAvailableListener { webFrame = true }
        act.web.attach(webSurface)
    }
    private var state = ""
    private var videos: List<Media>? = null
    private var images: List<Media>? = null
    private var videoPage = 0
    private var photoPage = 0
    private var photoIndex = 0
    private var current: Media? = null
    private var controls: Panel? = null
    private val thumbs = HashMap<Uri, Bitmap>()
    private var lastTick = 0L
    private var lastWebStatus = ""

    private var dwellKey: String? = null
    private var dwellStart = 0L
    private var fx = 0f
    private var fy = 0f
    private var focusBtn: Button? = null
    private var focusPanel: Panel? = null
    private var focusGazeKey: String? = null
    @Volatile var keyboardOpen = false
        private set
    private val typed = StringBuilder()
    private var shift = false
    private var kbPanel: Panel? = null
    private var webPanel: Panel? = null
    private var curBtn: Button? = null
    private var curPanel: Panel? = null
    private var curX = 0f
    private var curY = 0f

    // ---------- mirada y clic ----------

    fun update(d: FloatArray, now: Long) {
        var best: Panel? = null
        var bestHit: FloatArray? = null
        for (p in panels) {
            if (!p.interactive()) continue
            val h = p.hit(d) ?: continue
            if (bestHit == null || h[0] < bestHit[0]) { best = p; bestHit = h }
        }
        hitDist = bestHit?.get(0)

        var key: String? = null
        var btn: Button? = null
        val hp = best
        val hh = bestHit
        if (hp != null && hh != null) {
            btn = hp.buttons.firstOrNull { it.rect.contains(hh[1], hh[2]) }
            if (btn != null) key = "b" + System.identityHashCode(btn)
            else if (hp.onFreeClick != null) key = "f" + System.identityHashCode(hp)
        }
        // Si elegiste un botón con la cruceta, manda la cruceta hasta que muevas la cabeza a otra cosa.
        if (focusGazeKey == "?") focusGazeKey = key
        if (focusBtn != null && (key != focusGazeKey || !panels.contains(focusPanel))) { focusBtn = null; focusPanel = null }
        val showBtn = focusBtn ?: btn
        val showPanel = if (focusBtn != null) focusPanel else hp
        curBtn = showBtn
        curPanel = if (focusBtn != null) focusPanel else if (key != null) hp else null
        if (hh != null) { curX = hh[1]; curY = hh[2] }
        for (p in panels) {
            val hv = if (p === showPanel) showBtn else null
            if (p.hovered !== hv) { p.hovered = hv; p.dirty = true }
        }

        if (key != dwellKey) {
            dwellKey = key
            dwellStart = now
            if (hh != null) { fx = hh[1]; fy = hh[2] }
        } else if (key != null && btn == null && hh != null && hypot(hh[1] - fx, hh[2] - fy) > 40f) {
            dwellStart = now; fx = hh[1]; fy = hh[2]
        }
        val need = if (btn == null) DWELL_WEB else DWELL
        val dwellOk = if (gameMode) btn != null else gazeClick
        progress = if (key == null || !dwellOk || focusBtn != null) 0f else ((now - dwellStart).toFloat() / need).coerceIn(0f, 1f)

        if (dwellOk && focusBtn == null && key != null && now - dwellStart >= need) {
            dwellStart = now + COOLDOWN
            progress = 0f
            if (btn != null) btn.action() else hp?.onFreeClick?.invoke(fx, fy)
        }

        if (state == "player") {
            if (video.sizeChanged) { video.sizeChanged = false; buildPlayer() }
            if (now - lastTick > 500) {
                lastTick = now
                controls?.let { c ->
                    c.buttons.firstOrNull()?.label = if (video.playing()) "Pausa" else "Seguir"
                    c.dirty = true
                }
            }
        }
        if (state == "web" && act.web.fullscreen != lastFullscreen) {
            lastFullscreen = act.web.fullscreen
            if (lastFullscreen != cinema) { cinema = lastFullscreen; buildWebPanels() }
        }
        if (state == "web" && act.web.status != lastWebStatus) {
            lastWebStatus = act.web.status
            controls?.dirty = true
        }
    }

    fun prepareTextures() {
        for (p in panels) when (p.kind) {
            Kind.BITMAP -> if (p.dirty) {
                p.dirty = false
                p.render()
                if (p.tex == 0) p.tex = Gl.newTex()
                p.bitmap?.let { Gl.upload(p.tex, it) }
            }
            Kind.WEB, Kind.VIDEO -> {}
        }
        if (webFrame) {
            webFrame = false
            try { webSt.updateTexImage(); webSt.getTransformMatrix(webMat) } catch (e: Exception) { }
        }
        video.update()
    }

    // ---------- control Bluetooth ----------

    fun command(cmd: String) {
        when (cmd) {
            "click" -> {
                val b = curBtn
                val p = curPanel
                dwellStart = android.os.SystemClock.uptimeMillis() + COOLDOWN
                progress = 0f
                val isToggle = b?.label?.startsWith("Tocar con la mirada") == true
                if (gazeClick && !isToggle) {
                    // Usó el control: desde ahora el punto ya no toca solo.
                    gazeClick = false
                    prefs.edit().putBoolean("gazeClick", false).apply()
                }
                if (b != null) b.action() else p?.onFreeClick?.invoke(curX, curY)
                if (!isToggle && state == "home" && panels.firstOrNull()?.buttons?.contains(b) == true) showHome()
            }
            "back" -> back()
            "center" -> r.recenterPending = true
            "play" -> if (state == "player") video.toggle() else if (state == "web") act.web.toggleVideo()
            "keyboard" -> if (state == "web") { if (keyboardOpen) closeKeyboard() else openKeyboard() }
            "up" -> if (!move(0, -1) && state == "web") act.web.scroll(-450)
            "down" -> if (!move(0, 1) && state == "web") act.web.scroll(450)
            "left" -> if (state == "eyes") changeSep(-0.005f) else if (!move(-1, 0)) prevNext(-1)
            "right" -> if (state == "eyes") changeSep(0.005f) else if (!move(1, 0)) prevNext(1)
            "zoomIn" -> changeZoom(0.1f)
            "zoomOut" -> changeZoom(-0.1f)
            "prev" -> prevNext(-1)
            "next" -> prevNext(1)
        }
    }

    private fun prevNext(d: Int) {
        when (state) {
            "player" -> video.seek(d * 10_000)
            "photo" -> showPhoto(photoIndex + d, sphereTex != 0)
            "videos" -> showVideos(videoPage + d)
            "photos" -> showPhotos(photoPage + d)
            "web" -> if (d < 0) act.web.back()
        }
    }

    /** Dónde queda el centro de un botón, en grados (derecha y arriba positivos). */
    private fun angles(p: Panel, b: Button): FloatArray {
        val lx = b.rect.centerX() / p.pxW - 0.5f
        val ly = 0.5f - b.rect.centerY() / p.pxH
        val v = FloatArray(4)
        android.opengl.Matrix.multiplyMV(v, 0, p.model, 0, floatArrayOf(lx, ly, 0f, 1f), 0)
        val yaw = Math.toDegrees(kotlin.math.atan2(v[0].toDouble(), -v[2].toDouble())).toFloat()
        val pitch = Math.toDegrees(kotlin.math.atan2(v[1].toDouble(), kotlin.math.hypot(v[0], v[2]).toDouble())).toFloat()
        return floatArrayOf(yaw, pitch)
    }

    /** Mueve la selección al botón más cercano en esa dirección. dy positivo es hacia abajo. */
    private fun move(dx: Int, dy: Int): Boolean {
        val all = panels.flatMap { p -> p.buttons.map { p to it } }
        if (all.isEmpty()) return false
        val from = focusBtn ?: curBtn
        val cur = all.firstOrNull { it.second === from }
        if (cur == null) { setFocus(all.first()); return true }
        val a = angles(cur.first, cur.second)
        var best: Pair<Panel, Button>? = null
        var bestScore = Float.MAX_VALUE
        for (c in all) {
            if (c.second === cur.second) continue
            val b = angles(c.first, c.second)
            val ddx = b[0] - a[0]
            val ddy = a[1] - b[1]
            val primary = if (dx != 0) ddx * dx else ddy * dy
            if (primary < 0.3f) continue
            val score = primary + 2.5f * kotlin.math.abs(if (dx != 0) ddy else ddx)
            if (score < bestScore) { bestScore = score; best = c }
        }
        val bb = best ?: return false
        setFocus(bb)
        return true
    }

    private fun setFocus(c: Pair<Panel, Button>) {
        focusPanel = c.first
        focusBtn = c.second
        focusGazeKey = dwellKey
    }

    // ---------- teclado VR ----------

    private val rows = arrayOf("1234567890", "qwertyuiop", "asdfghjklñ", "zxcvbnm,.-")

    private fun openKeyboard() {
        keyboardOpen = true
        buildWebPanels()
    }

    private fun closeKeyboard() {
        keyboardOpen = false
        buildWebPanels()
    }

    fun kbInput(t: String) {
        if (!keyboardOpen) return
        when (t) {
            "\b" -> if (typed.isNotEmpty()) typed.setLength(typed.length - 1)
            "\n" -> { act.web.go(typed.toString()); typed.setLength(0); closeKeyboard(); return }
            else -> typed.append(t)
        }
        kbPanel?.dirty = true
    }

    private fun keyboardPanel(): Panel {
        val k = Panel(Kind.BITMAP, 1700, 700, 2.6f, 0f, -34f, 2.4f)
        k.painter = { c ->
            Ui.background(c, k.pxW, k.pxH)
            Ui.field(c, 40f, 22f, 1660f, 102f)
            if (typed.isEmpty()) Ui.text(c, "Escribe aquí: una dirección, una búsqueda o un texto…", 65f, 78f, 40f, Ui.MUTE, 1570f)
            else Ui.text(c, typed.toString() + "|", 65f, 78f, 44f, Ui.WHITE, 1570f)
        }
        val kw = 152f
        val gap = 10f
        val letterBtns = ArrayList<Button>()
        rows.forEachIndexed { r, row ->
            val y = 118f + r * 92f
            val x0 = (1700f - (row.length * kw + (row.length - 1) * gap)) / 2f
            row.forEachIndexed { i, ch ->
                val x = x0 + i * (kw + gap)
                val bt = k.btn(ch.toString(), x, y, x + kw, y + 82f) {
                    typed.append(if (shift) ch.uppercaseChar() else ch)
                    if (shift) { shift = false; relabel(letterBtns) }
                    k.dirty = true
                }
                if (ch.isLetter()) letterBtns.add(bt)
            }
        }
        val y4 = 118f + 4 * 92f
        val specials: List<Triple<String, Float, () -> Unit>> = listOf(
            Triple("⇧ Mayús", 1.6f, { shift = !shift; relabel(letterBtns); k.dirty = true }),
            Triple("@", 1f, { typed.append('@'); k.dirty = true }),
            Triple("/", 1f, { typed.append('/'); k.dirty = true }),
            Triple("espacio", 3.4f, { typed.append(' '); k.dirty = true }),
            Triple(".com", 1.4f, { typed.append(".com"); k.dirty = true }),
            Triple("⌫ Borrar", 1.6f, { if (typed.isNotEmpty()) typed.setLength(typed.length - 1); k.dirty = true })
        )
        val units = specials.sumOf { it.second.toDouble() }.toFloat()
        val unit = (1620f - (specials.size - 1) * gap) / units
        var x = 40f
        for ((label, w, act0) in specials) {
            k.btn(label, x, y4, x + unit * w, y4 + 82f, action = act0)
            x += unit * w + gap
        }
        val y5 = y4 + 96f
        val acts = listOf<Pair<String, () -> Unit>>(
            "Cancelar" to { closeKeyboard() },
            "Enter en la página" to { act.web.pressEnter(); closeKeyboard() },
            "Escribir en la página" to { act.web.insertText(typed.toString()); typed.setLength(0); closeKeyboard() },
            "Buscar / Ir" to { act.web.go(typed.toString()); typed.setLength(0); closeKeyboard() }
        )
        val aw = (1620f - 3 * gap) / 4
        acts.forEachIndexed { i, (label, fn) ->
            val xx = 40f + i * (aw + gap)
            k.btn(label, xx, y5, xx + aw, y5 + 86f, action = fn)
        }
        return k
    }

    private fun relabel(btns: List<Button>) {
        for (b in btns) b.label = if (shift) b.label.uppercase() else b.label.lowercase()
    }

    private fun changeZoom(d: Float) {
        zoom = ((zoom + d) * 10f).let { Math.round(it) / 10f }.coerceIn(0.6f, 2.4f)
        prefs.edit().putFloat("zoom$profile", zoom).apply()
        applyZoom()
        controls?.dirty = true
        if (state == "home") panels.firstOrNull()?.dirty = true
    }

    /** Agranda la pantalla principal y baja los controles para que no la tapen. */
    private fun applyZoom() {
        val c = content ?: return
        val pitchC = if (c.kind == Kind.BITMAP) 4f else c.pitch
        c.place(pitchC, zoom)
        val bottom = pitchC - c.halfAngle()
        for (p in listOfNotNull(controls, kbPanel)) {
            val base = if (p === kbPanel) -34f else if (cinema) -52f else -30f
            p.place(minOf(base, bottom - 3f - p.halfAngle()).coerceAtLeast(-72f), 1f)
        }
    }

    /** Botones − y + para el tamaño, en la esquina de arriba de un panel de controles. */
    private fun zoomButtons(c: Panel, top: Float, bottom: Float) {
        c.btn("−", c.pxW - 260f, top, c.pxW - 150f, bottom) { changeZoom(-0.1f) }
        c.btn("+", c.pxW - 140f, top, c.pxW - 30f, bottom) { changeZoom(0.1f) }
    }

    private fun setCinema(on: Boolean) {
        cinema = on
        if (!on) { gameMode = false; GamePad.active = false }
        when (state) {
            "player" -> buildPlayer()
            "web" -> { if (!on) act.web.exitFullscreen(); buildWebPanels() }
        }
    }

    /** Panel pequeño, muy abajo, para salir del modo cine (también sale con B). */
    private fun cinemaExitPanel(withPause: Boolean): Panel {
        val c = Panel(Kind.BITMAP, 1360, 200, 1.85f, 0f, -52f, 2.2f)
        c.painter = { cv -> Ui.background(cv, c.pxW, c.pxH) }
        if (withPause) {
            c.btn(if (video.playing()) "Pausa" else "Seguir", 30f, 30f, 380f, 170f) { video.toggle() }
            c.btn("Salir del modo cine", 400f, 30f, 1060f, 170f) { setCinema(false) }
        } else {
            c.btn("Modo juego", 30f, 30f, 380f, 170f) { setGameMode(true) }
            c.btn("Salir del modo cine", 400f, 30f, 1060f, 170f) { setCinema(false) }
        }
        zoomButtons(c, 30f, 170f)
        return c
    }

    /** Modo juego: el control Bluetooth maneja la página (juegos en la nube), no la app. */
    @Volatile var gameMode = false
        private set

    fun setGameMode(on: Boolean) {
        if (state != "web") return
        gameMode = on
        GamePad.reset()
        GamePad.active = on
        if (on) { cinema = true; act.web.focusPage() }
        buildWebPanels()
    }

    private fun gamePanel(): Panel {
        val c = Panel(Kind.BITMAP, 1360, 260, 1.85f, 0f, -52f, 2.2f)
        c.painter = { cv ->
            Ui.background(cv, c.pxW, c.pxH)
            Ui.text(cv, "Modo juego: el control maneja el juego", 40f, 62f, 38f, Ui.WHITE, 1280f)
            Ui.text(cv, "Para salir: mantén Start o Select 2 segundos, o mira este botón", 40f, 108f, 30f, Ui.MUTE, 1280f)
        }
        c.btn("Salir del modo juego", 30f, 135f, 1060f, 235f) { setGameMode(false) }
        zoomButtons(c, 135f, 235f)
        return c
    }

    private fun setGazeClick(on: Boolean) {
        gazeClick = on
        prefs.edit().putBoolean("gazeClick", on).apply()
        if (state == "home") showHome()
    }

    // ---------- utilidades ----------

    private fun setPanels(list: List<Panel>) {
        for (p in panels) if (p !in list) p.release()
        panels = list
        dwellKey = null
    }

    private fun clear360() {
        Gl.deleteTex(sphereTex)
        sphereTex = 0
        sphereVideo = false
    }

    private fun leaveCurrent() {
        if (state == "player") video.release()
        if (state == "web") {
            act.web.active = false; keyboardOpen = false; webPanel = null; kbPanel = null
            act.web.exitFullscreen(); act.web.pauseAll(); gameMode = false; GamePad.active = false
        }
        cinema = false
        content = null
        clear360()
        controls = null
    }

    fun releaseAll() {
        leaveCurrent()
        for (p in panels) p.release()
        panels = emptyList()
        bg.shutdownNow()
        webSurface.release()
        webSt.release()
        Gl.deleteTex(webTex)
    }

    private fun later(job: () -> Unit) = act.glView.queueEvent(job)

    private fun fmt(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600
        val m = (s / 60) % 60
        val x = s % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, x) else String.format("%d:%02d", m, x)
    }

    private fun message(text: String, home: Boolean = true): Panel {
        val p = Panel(Kind.BITMAP, 1600, 600, 3.2f, 0f, 0f, 3f)
        p.painter = { c ->
            Ui.background(c, p.pxW, p.pxH)
            Ui.text(c, text, 800f, 230f, 56f, Ui.WHITE, 1450f, android.graphics.Paint.Align.CENTER)
        }
        if (home) p.btn("Inicio", 550f, 360f, 1050f, 520f) { showHome() }
        return p
    }

    fun onPermissions() {
        videos = null
        images = null
        when (state) {
            "videos" -> showVideos(0)
            "photos" -> showPhotos(0)
            "home" -> showHome()
        }
    }

    fun back() {
        if (keyboardOpen) { closeKeyboard(); return }
        if (gameMode) { setGameMode(false); return }
        if (cinema) { setCinema(false); return }
        when (state) {
            "home" -> act.runOnUiThread { act.finish() }
            "player" -> showVideos(videoPage)
            "photo" -> showPhotos(photoPage)
            else -> showHome()
        }
    }

    // ---------- inicio ----------

    fun showHome() {
        leaveCurrent()
        state = "home"
        val p = Panel(Kind.BITMAP, 1600, 1500, 3.2f, 0f, 0f, 3f)
        p.painter = { c ->
            Ui.background(c, p.pxW, p.pxH)
            Ui.text(c, "Gafas VR", 80f, 150f, 96f, Ui.WHITE)
            Ui.text(c, "Persona ${profile + 1}", 1520f, 150f, 50f, Ui.MUTE, align = android.graphics.Paint.Align.RIGHT)
            Ui.text(c, when {
                    !act.hasSensor -> "Tu celular no tiene giroscopio: la vista no seguirá tu cabeza"
                    gazeClick -> "Mira un botón y quédate quieto 2 segundos para elegirlo"
                    else -> "Apunta con la cabeza y aprieta A en el control para elegir"
                }, 80f, 235f, 44f, Ui.MUTE, 1440f)
            Ui.text(c, "Tamaño de la pantalla: ${Math.round(zoom * 100)}%", 80f, 1392f, 50f, Ui.WHITE, 980f)
        }
        p.btn("Películas", 80f, 320f, 780f, 600f) { showVideos(0) }
        p.btn("Fotos", 820f, 320f, 1520f, 600f) { showPhotos(0) }
        p.btn("Internet", 80f, 640f, 780f, 920f) { showWeb() }
        p.btn("Centrar vista", 820f, 640f, 1150f, 920f) { r.recenterPending = true }
        p.btn("Ajustar ojos", 1190f, 640f, 1520f, 920f) { showEyes() }
        p.btn(if (gazeClick) "Tocar con la mirada: SÍ" else "Tocar con la mirada: NO  (usa el botón A)",
            80f, 960f, 1520f, 1100f) { setGazeClick(!gazeClick) }
        p.btn(if (fixedCinema) "Pantalla fija en modo cine: SÍ (marea menos)" else "Pantalla fija en modo cine: NO",
            80f, 1130f, 1520f, 1270f) {
            fixedCinema = !fixedCinema
            prefs.edit().putBoolean("fixedCinema", fixedCinema).apply()
            showHome()
        }
        p.btn("−", 1080f, 1310f, 1280f, 1440f) { changeZoom(-0.1f) }
        p.btn("+", 1320f, 1310f, 1520f, 1440f) { changeZoom(0.1f) }
        setPanels(listOf(p))
    }

    // ---------- ajustar ojos ----------

    private fun changeSep(d: Float) {
        eyeSep = ((eyeSep + d) * 1000f).let { Math.round(it) / 1000f }.coerceIn(-0.2f, 0.2f)
        prefs.edit().putFloat("sep$profile", eyeSep).apply()
        controls?.dirty = true
    }

    private fun setProfile(i: Int) {
        profile = i
        eyeSep = prefs.getFloat("sep$i", 0f)
        zoom = prefs.getFloat("zoom$i", 1.3f)
        prefs.edit().putInt("profile", i).apply()
        showEyes()
    }

    /** Imagen de prueba y botones para que cada persona acomode la vista. */
    fun showEyes() {
        leaveCurrent()
        state = "eyes"
        val t = Panel(Kind.BITMAP, 1600, 900, 3.0f, 0f, 4f, 3f)
        t.painter = { c ->
            c.drawColor(0xFF1B1B22.toInt())
            val line = android.graphics.Paint().apply { color = 0xFF3C3C48.toInt(); strokeWidth = 4f }
            for (i in 1 until 8) c.drawLine(i * 200f, 0f, i * 200f, 900f, line)
            for (i in 1 until 5) c.drawLine(0f, i * 180f, 1600f, i * 180f, line)
            val red = android.graphics.Paint().apply { color = Ui.RED; strokeWidth = 14f }
            c.drawLine(800f, 250f, 800f, 650f, red)
            c.drawLine(600f, 450f, 1000f, 450f, red)
            c.drawCircle(800f, 450f, 30f, android.graphics.Paint().apply { color = Ui.WHITE })
            Ui.text(c, "Ajusta hasta ver UNA sola cruz, nítida", 800f, 150f, 64f, Ui.WHITE, 1500f, android.graphics.Paint.Align.CENTER)
            Ui.text(c, "Letras para probar el enfoque: A B C D E F G H", 800f, 800f, 44f, Ui.MUTE, 1500f, android.graphics.Paint.Align.CENTER)
        }
        val c = Panel(Kind.BITMAP, 1700, 470, 2.6f, 0f, -32f, 2.4f)
        c.painter = { cv ->
            Ui.background(cv, c.pxW, c.pxH)
            Ui.text(cv, "Separación: ${Math.round(eyeSep * 1000)}   (cruceta izquierda / derecha también)", 50f, 70f, 40f, Ui.WHITE, 1600f)
            Ui.text(cv, "Si ves dos cruces: usa Juntar o Separar. Si se ve borroso: mueve la rueda de enfoque de las gafas.", 50f, 118f, 30f, Ui.MUTE, 1600f)
        }
        c.btn("◀ Juntar", 50f, 150f, 600f, 290f) { changeSep(-0.005f) }
        c.btn("Separar ▶", 630f, 150f, 1180f, 290f) { changeSep(0.005f) }
        c.btn("Listo", 1210f, 150f, 1650f, 290f) { showHome() }
        val pw = (1600f - 3 * 20f) / 4
        for (i in 0 until 4) {
            val x = 50f + i * (pw + 20f)
            c.btn(if (i == profile) "✓ Persona ${i + 1}" else "Persona ${i + 1}", x, 315f, x + pw, 440f) { setProfile(i) }
        }
        controls = c
        setPanels(listOf(t, c))
    }

    // ---------- películas ----------

    fun showVideos(pg: Int) {
        leaveCurrent()
        state = "videos"
        val list = videos
        if (list == null) {
            setPanels(listOf(message("Buscando películas…", false)))
            bg.execute {
                val v = MediaRepo.videos(act)
                later { videos = v; if (state == "videos") showVideos(pg) }
            }
            return
        }
        val per = 6
        val pages = max(1, (list.size + per - 1) / per)
        val page = pg.coerceIn(0, pages - 1)
        videoPage = page
        val p = Panel(Kind.BITMAP, 1600, 1150, 3.4f, 0f, 0f, 3f)
        p.painter = { c ->
            Ui.background(c, p.pxW, p.pxH)
            Ui.text(c, "Películas", 70f, 120f, 80f, Ui.WHITE)
            if (list.isEmpty()) Ui.text(c, "No encontré videos. Revisa el permiso de fotos y videos en Ajustes.", 70f, 300f, 44f, Ui.MUTE, 1460f)
            else Ui.text(c, "Página ${page + 1} de $pages", 1530f, 120f, 40f, Ui.MUTE, align = android.graphics.Paint.Align.RIGHT)
        }
        list.drop(page * per).take(per).forEachIndexed { i, m ->
            val y = 170f + i * 125f
            p.btn("${m.name}   ·   ${fmt(m.duration)}", 70f, y, 1530f, y + 108f, left = true) { playVideo(m) }
        }
        p.btn("◀ Anterior", 70f, 950f, 560f, 1080f) { showVideos(page - 1) }
        p.btn("Siguiente ▶", 590f, 950f, 1080f, 1080f) { showVideos(page + 1) }
        p.btn("Inicio", 1110f, 950f, 1530f, 1080f) { showHome() }
        setPanels(listOf(p))
    }

    private fun playVideo(m: Media) {
        leaveCurrent()
        state = "player"
        current = m
        videoMode = 0
        video.open(m.uri)
        buildPlayer()
    }

    private fun screenAspect(): Float {
        val full = video.vw.toFloat() / video.vh
        if (videoMode != 1) return full
        val half = full / 2f
        return if (half < 1.2f) full else half   // 3D "half-SBS" viene aplastado
    }

    private fun buildPlayer() {
        val ar = screenAspect().coerceIn(0.5f, 3f)
        if (cinema) {
            val big = Panel(Kind.VIDEO, 1600, (1600 / ar).toInt(), if (ar >= 1.2f) 7.2f else 4.6f * ar, 0f, 0f, 4f)
            val ex = cinemaExitPanel(true)
            controls = ex
            sphereVideo = videoMode == 2
            content = if (videoMode == 2) null else big
            setPanels(if (videoMode == 2) listOf(ex) else listOf(big, ex))
            applyZoom()
            return
        }
        val vp = Panel(Kind.VIDEO, 1600, (1600 / ar).toInt(), 5f, 0f, 0f, 4f)
        val c = Panel(Kind.BITMAP, 1700, 330, 2.6f, 0f, -30f, 2.4f)
        c.painter = { cv ->
            Ui.background(cv, c.pxW, c.pxH)
            val err = video.error
            if (err != null) Ui.text(cv, err, 50f, 75f, 40f, Ui.RED, 1600f)
            else {
                Ui.text(cv, "${fmt(video.pos().toLong())} / ${fmt(video.dur().toLong())}", 50f, 75f, 40f, Ui.WHITE)
                Ui.text(cv, current?.name ?: "", 1400f, 75f, 34f, Ui.MUTE, 850f, android.graphics.Paint.Align.RIGHT)
            }
        }
        val bw = (1700f - 100f - 5 * 16f) / 6
        val labels = arrayOf(if (video.playing()) "Pausa" else "Seguir", "−10 s", "+10 s", "Modo: " + MODES[videoMode], "Modo cine", "Salir")
        val actions = arrayOf<() -> Unit>(
            { video.toggle() },
            { video.seek(-10_000) },
            { video.seek(10_000) },
            { videoMode = (videoMode + 1) % 3; buildPlayer() },
            { setCinema(true) },
            { showVideos(videoPage) }
        )
        for (i in 0 until 6) {
            val x = 50f + i * (bw + 16f)
            c.btn(labels[i], x, 115f, x + bw, 290f, action = actions[i])
        }
        controls = c
        sphereVideo = videoMode == 2
        zoomButtons(c, 18f, 100f)
        content = if (videoMode == 2) null else vp
        setPanels(if (videoMode == 2) listOf(c) else listOf(vp, c))
        applyZoom()
    }

    // ---------- fotos ----------

    fun showPhotos(pg: Int) {
        leaveCurrent()
        state = "photos"
        val list = images
        if (list == null) {
            setPanels(listOf(message("Buscando fotos…", false)))
            bg.execute {
                val v = MediaRepo.images(act)
                later { images = v; if (state == "photos") showPhotos(pg) }
            }
            return
        }
        val per = 6
        val pages = max(1, (list.size + per - 1) / per)
        val page = pg.coerceIn(0, pages - 1)
        photoPage = page
        if (thumbs.size > 60) { thumbs.values.forEach { it.recycle() }; thumbs.clear() }
        val p = Panel(Kind.BITMAP, 1600, 1150, 3.4f, 0f, 0f, 3f)
        p.painter = { c ->
            Ui.background(c, p.pxW, p.pxH)
            Ui.text(c, "Fotos", 70f, 120f, 80f, Ui.WHITE)
            if (list.isEmpty()) Ui.text(c, "No encontré fotos. Revisa el permiso de fotos y videos en Ajustes.", 70f, 300f, 44f, Ui.MUTE, 1460f)
            else Ui.text(c, "Página ${page + 1} de $pages", 1530f, 120f, 40f, Ui.MUTE, align = android.graphics.Paint.Align.RIGHT)
        }
        list.drop(page * per).take(per).forEachIndexed { i, m ->
            val x = 70f + (i % 3) * 493f
            val y = 160f + (i / 3) * 390f
            val index = page * per + i
            val b = p.btn("", x, y, x + 470f, y + 365f, thumbs[m.uri]) { showPhoto(index, false) }
            if (b.image == null) bg.execute {
                val t = MediaRepo.thumb(act, m.uri)
                later {
                    if (t != null) {
                        thumbs[m.uri] = t
                        if (state == "photos" && photoPage == page) { b.image = t; p.dirty = true }
                    }
                }
            }
        }
        p.btn("◀ Anterior", 70f, 950f, 560f, 1080f) { showPhotos(page - 1) }
        p.btn("Siguiente ▶", 590f, 950f, 1080f, 1080f) { showPhotos(page + 1) }
        p.btn("Inicio", 1110f, 950f, 1530f, 1080f) { showHome() }
        setPanels(listOf(p))
    }

    private fun photoControls(as360: Boolean): Panel {
        val c = Panel(Kind.BITMAP, 1700, 230, 2.6f, 0f, -30f, 2.4f)
        c.painter = { cv -> Ui.background(cv, c.pxW, c.pxH) }
        val bw = (1700f - 100f - 3 * 20f) / 4
        val labels = arrayOf("◀ Anterior", "Siguiente ▶", if (as360) "Ver normal" else "Ver en 360°", "Volver")
        val actions = arrayOf<() -> Unit>(
            { showPhoto(photoIndex - 1, as360) },
            { showPhoto(photoIndex + 1, as360) },
            { showPhoto(photoIndex, !as360) },
            { showPhotos(photoPage) }
        )
        for (i in 0 until 4) {
            val x = 50f + i * (bw + 20f)
            c.btn(labels[i], x, 40f, x + bw, 190f, action = actions[i])
        }
        return c
    }

    private fun showPhoto(i: Int, as360: Boolean) {
        val list = images ?: return
        if (list.isEmpty()) return
        val idx = ((i % list.size) + list.size) % list.size
        leaveCurrent()
        state = "photo"
        photoIndex = idx
        photoPage = idx / 6
        setPanels(listOf(message("Cargando foto…", false), photoControls(as360)))
        val m = list[idx]
        bg.execute {
            val b = MediaRepo.full(act, m.uri, if (as360) 4096 else 2048)
            later {
                if (state != "photo" || photoIndex != idx) { b?.recycle(); return@later }
                if (b == null) {
                    setPanels(listOf(message("No pude abrir esta foto", false), photoControls(as360)))
                    return@later
                }
                if (as360) {
                    clear360()
                    sphereTex = Gl.newTex()
                    Gl.upload(sphereTex, b)
                    b.recycle()
                    setPanels(listOf(photoControls(true)))
                } else {
                    val ar = b.width.toFloat() / b.height
                    val wM = if (ar >= 1f) 4.2f else 2.6f * ar
                    val pp = Panel(Kind.BITMAP, b.width, b.height, wM, 0f, 4f, 3.4f, b)
                    val pc = photoControls(false)
                    controls = pc
                    content = pp
                    setPanels(listOf(pp, pc))
                    applyZoom()
                }
            }
        }
    }

    // ---------- internet ----------

    fun showWeb() {
        leaveCurrent()
        state = "web"
        act.web.active = true
        keyboardOpen = false
        val wp = Panel(Kind.WEB, WebHost.W, WebHost.H, 4f, 0f, 3f, 3.2f)
        wp.onFreeClick = { x, y -> act.web.click(x, y) }
        webPanel = wp
        buildWebPanels()
    }

    private fun buildWebPanels() {
        val wp = webPanel ?: return
        if (cinema) {
            keyboardOpen = false
            kbPanel = null
            val big = Panel(Kind.WEB, WebHost.W, WebHost.H, 5.8f, 0f, 0f, 3.2f)
            big.onFreeClick = { x, y -> act.web.click(x, y) }
            val ex = if (gameMode) gamePanel() else cinemaExitPanel(false)
            controls = ex
            content = big
            setPanels(listOf(big, ex))
            applyZoom()
            return
        }
        if (keyboardOpen) {
            val k = keyboardPanel()
            kbPanel = k
            controls = null
            content = wp
            setPanels(listOf(wp, k))
            applyZoom()
            focusPanel = k
            focusBtn = k.buttons.firstOrNull { it.label == "q" }
            focusGazeKey = "?"
            return
        }
        kbPanel = null
        val c = Panel(Kind.BITMAP, 1700, 330, 2.6f, 0f, -30f, 2.4f)
        c.painter = { cv ->
            Ui.background(cv, c.pxW, c.pxH)
            val s = act.web.status
            Ui.text(cv, if (s.isEmpty()) "Toca una casilla de la página y luego \"Escribir\" para llenarla" else s, 50f, 75f, 40f,
                if (s.isEmpty()) Ui.MUTE else Ui.WHITE, 1340f)
        }
        val labels = arrayOf("Atrás", "Subir", "Bajar", "Escribir", "Voz", "Favoritos", "Cine", "Salir")
        val actions = arrayOf<() -> Unit>(
            { act.web.back() },
            { act.web.scroll(-450) },
            { act.web.scroll(450) },
            { openKeyboard() },
            { act.web.voice() },
            { act.web.favorites() },
            { setCinema(true) },
            { showHome() }
        )
        val n = labels.size
        val bw = (1700f - 100f - (n - 1) * 14f) / n
        for (i in 0 until n) {
            val x = 50f + i * (bw + 14f)
            c.btn(labels[i], x, 115f, x + bw, 290f, action = actions[i])
        }
        zoomButtons(c, 18f, 100f)
        controls = c
        content = wp
        setPanels(listOf(wp, c))
        applyZoom()
    }
}
