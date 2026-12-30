package com.leemarsh.gafasvr

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.opengl.GLES11Ext
import android.opengl.Matrix
import android.provider.MediaStore
import android.util.Size
import android.view.Surface
import kotlin.math.max

data class Media(val uri: Uri, val name: String, val duration: Long)

/** Lee fotos y videos del celular. */
object MediaRepo {
    fun videos(ctx: Context) = query(ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
    fun images(ctx: Context) = query(ctx, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false)

    private fun query(ctx: Context, base: Uri, video: Boolean): List<Media> {
        val out = ArrayList<Media>()
        val proj = if (video)
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.Video.VideoColumns.DURATION)
        else
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME)
        try {
            ctx.contentResolver.query(base, proj, null, null, MediaStore.MediaColumns.DATE_ADDED + " DESC")?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    out.add(Media(ContentUris.withAppendedId(base, id), c.getString(1) ?: "Sin nombre",
                        if (video) c.getLong(2) else 0L))
                }
            }
        } catch (e: Exception) { }
        return out
    }

    private fun soft(b: Bitmap): Bitmap =
        if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b

    fun thumb(ctx: Context, uri: Uri): Bitmap? = try {
        soft(ctx.contentResolver.loadThumbnail(uri, Size(480, 360), null))
    } catch (e: Exception) { null }

    /** Foto completa, reducida para que el lado más largo no pase de maxDim. */
    fun full(ctx: Context, uri: Uri, maxDim: Int): Bitmap? = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { dec, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val s = max(w, h).toFloat() / maxDim
            if (s > 1f) dec.setTargetSize((w / s).toInt().coerceAtLeast(1), (h / s).toInt().coerceAtLeast(1))
            dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } catch (e: Exception) { null }
}

/** Reproduce un video dentro de una textura OpenGL. Se usa desde el hilo de OpenGL. */
class VideoHost(private val ctx: Context) {
    var tex = 0
        private set
    private var st: SurfaceTexture? = null
    private var surface: Surface? = null
    private var mp: MediaPlayer? = null
    @Volatile private var frame = false
    @Volatile var prepared = false
    @Volatile var sizeChanged = false
    @Volatile var error: String? = null
    @Volatile var vw = 16
    @Volatile var vh = 9
    val stMat = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    fun open(uri: Uri) {
        release()
        tex = Gl.newTex(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        val s = SurfaceTexture(tex)
        s.setOnFrameAvailableListener { frame = true }
        st = s
        val sf = Surface(s)
        surface = sf
        val p = MediaPlayer()
        mp = p
        try {
            p.setDataSource(ctx, uri)
            p.setSurface(sf)
            p.setOnPreparedListener { m ->
                if (m.videoWidth > 0 && m.videoHeight > 0) { vw = m.videoWidth; vh = m.videoHeight }
                prepared = true
                sizeChanged = true
                m.start()
            }
            p.setOnVideoSizeChangedListener { _, w, h ->
                if (w > 0 && h > 0 && (w != vw || h != vh)) { vw = w; vh = h; sizeChanged = true }
            }
            p.setOnErrorListener { _, _, _ -> error = "No se pudo reproducir este video"; true }
            p.prepareAsync()
        } catch (e: Exception) {
            error = "No se pudo abrir este video"
        }
    }

    fun update() {
        if (!frame) return
        frame = false
        try {
            st?.updateTexImage()
            st?.getTransformMatrix(stMat)
        } catch (e: Exception) { }
    }

    fun playing() = try { prepared && mp?.isPlaying == true } catch (e: Exception) { false }

    fun toggle() {
        val p = mp ?: return
        if (!prepared) return
        try { if (p.isPlaying) p.pause() else p.start() } catch (e: Exception) { }
    }

    fun seek(deltaMs: Int) {
        val p = mp ?: return
        if (!prepared) return
        try { p.seekTo((p.currentPosition + deltaMs).coerceIn(0, max(0, p.duration))) } catch (e: Exception) { }
    }

    fun pos(): Int = try { if (prepared) mp?.currentPosition ?: 0 else 0 } catch (e: Exception) { 0 }
    fun dur(): Int = try { if (prepared) mp?.duration ?: 0 else 0 } catch (e: Exception) { 0 }

    fun pause() {
        try { if (prepared) mp?.pause() } catch (e: Exception) { }
    }

    fun release() {
        try { mp?.release() } catch (e: Exception) { }
        mp = null
        surface?.release(); surface = null
        st?.release(); st = null
        Gl.deleteTex(tex); tex = 0
        prepared = false; frame = false; sizeChanged = false; error = null
        vw = 16; vh = 9
        Matrix.setIdentityM(stMat, 0)
    }
}
