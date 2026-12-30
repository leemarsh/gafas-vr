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
    private val bg = Executors.newSingleThreadExecutor()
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
        curBtn = btn
        curPanel = if (key != null) hp else null
        if (hh != null) { curX = hh[1]; curY = hh[2] }
        for (p in panels) {
            val hv = if (p === hp) btn else null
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
        progress = if (key == null || !gazeClick) 0f else ((now - dwellStart).toFloat() / need).coerceIn(0f, 1f)

        if (gazeClick && key != null && now - dwellStart >= need) {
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
            Kind.WEB -> if (act.web.ready) {
                act.web.ready = false
                if (p.tex == 0) p.tex = Gl.newTex()
                synchronized(act.web.lock) { Gl.upload(p.tex, act.web.bmp) }
            }
            Kind.VIDEO -> {}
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
            "play" -> if (state == "player") video.toggle()
            "up" -> if (state == "web") act.web.scroll(-450)
            "down" -> if (state == "web") act.web.scroll(450)
            "left" -> when (state) {
                "player" -> video.seek(-10_000)
                "photo" -> showPhoto(photoIndex - 1, sphereTex != 0)
                "videos" -> showVideos(videoPage - 1)
                "photos" -> showPhotos(photoPage - 1)
                "web" -> act.web.back()
            }
            "right" -> when (state) {
                "player" -> video.seek(10_000)
                "photo" -> showPhoto(photoIndex + 1, sphereTex != 0)
                "videos" -> showVideos(videoPage + 1)
                "photos" -> showPhotos(photoPage + 1)
            }
        }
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
        if (state == "web") act.web.active = false
        clear360()
        controls = null
    }

    fun releaseAll() {
        leaveCurrent()
        for (p in panels) p.release()
        panels = emptyList()
        bg.shutdownNow()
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
        val p = Panel(Kind.BITMAP, 1600, 1170, 3.2f, 0f, 0f, 3f)
        p.painter = { c ->
            Ui.background(c, p.pxW, p.pxH)
            Ui.text(c, "Gafas VR", 80f, 150f, 96f, Ui.WHITE)
            Ui.text(c, when {
                    !act.hasSensor -> "Tu celular no tiene giroscopio: la vista no seguirá tu cabeza"
                    gazeClick -> "Mira un botón y quédate quieto 2 segundos para elegirlo"
                    else -> "Apunta con la cabeza y aprieta A en el control para elegir"
                }, 80f, 235f, 44f, Ui.MUTE, 1440f)
        }
        p.btn("Películas", 80f, 320f, 780f, 600f) { showVideos(0) }
        p.btn("Fotos", 820f, 320f, 1520f, 600f) { showPhotos(0) }
        p.btn("Internet", 80f, 640f, 780f, 920f) { showWeb() }
        p.btn("Centrar vista", 820f, 640f, 1520f, 920f) { r.recenterPending = true }
        p.btn(if (gazeClick) "Tocar con la mirada: SÍ" else "Tocar con la mirada: NO  (usa el botón A)",
            80f, 960f, 1520f, 1100f) { setGazeClick(!gazeClick) }
        setPanels(listOf(p))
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
        val vp = Panel(Kind.VIDEO, 1600, (1600 / ar).toInt(), 5f, 0f, 0f, 4f)
        val c = Panel(Kind.BITMAP, 1700, 330, 2.6f, 0f, -30f, 2.4f)
        c.painter = { cv ->
            Ui.background(cv, c.pxW, c.pxH)
            val err = video.error
            if (err != null) Ui.text(cv, err, 50f, 75f, 40f, Ui.RED, 1600f)
            else {
                Ui.text(cv, "${fmt(video.pos().toLong())} / ${fmt(video.dur().toLong())}", 50f, 75f, 40f, Ui.WHITE)
                Ui.text(cv, current?.name ?: "", 1650f, 75f, 34f, Ui.MUTE, 1100f, android.graphics.Paint.Align.RIGHT)
            }
        }
        val bw = (1700f - 100f - 4 * 20f) / 5
        val labels = arrayOf(if (video.playing()) "Pausa" else "Seguir", "−10 s", "+10 s", "Modo: " + MODES[videoMode], "Salir")
        val actions = arrayOf<() -> Unit>(
            { video.toggle() },
            { video.seek(-10_000) },
            { video.seek(10_000) },
            { videoMode = (videoMode + 1) % 3; buildPlayer() },
            { showVideos(videoPage) }
        )
        for (i in 0 until 5) {
            val x = 50f + i * (bw + 20f)
            c.btn(labels[i], x, 115f, x + bw, 290f, action = actions[i])
        }
        controls = c
        sphereVideo = videoMode == 2
        setPanels(if (videoMode == 2) listOf(c) else listOf(vp, c))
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
                    setPanels(listOf(pp, photoControls(false)))
                }
            }
        }
    }

    // ---------- internet ----------

    fun showWeb() {
        leaveCurrent()
        state = "web"
        act.web.active = true
        val wp = Panel(Kind.WEB, WebHost.W, WebHost.H, 4f, 0f, 3f, 3.2f)
        wp.onFreeClick = { x, y -> act.web.click(x, y) }
        val c = Panel(Kind.BITMAP, 1700, 330, 2.6f, 0f, -30f, 2.4f)
        c.painter = { cv ->
            Ui.background(cv, c.pxW, c.pxH)
            val s = act.web.status
            Ui.text(cv, if (s.isEmpty()) "Mira un enlace 2 segundos para tocarlo" else s, 50f, 75f, 40f,
                if (s.isEmpty()) Ui.MUTE else Ui.WHITE, 1600f)
        }
        val bw = (1700f - 100f - 5 * 16f) / 6
        val labels = arrayOf("Atrás", "Subir", "Bajar", "Buscar por voz", "Favoritos", "Salir")
        val actions = arrayOf<() -> Unit>(
            { act.web.back() },
            { act.web.scroll(-450) },
            { act.web.scroll(450) },
            { act.web.voice() },
            { act.web.favorites() },
            { showHome() }
        )
        for (i in 0 until 6) {
            val x = 50f + i * (bw + 16f)
            c.btn(labels[i], x, 115f, x + bw, 290f, action = actions[i])
        }
        controls = c
        setPanels(listOf(wp, c))
    }
}
