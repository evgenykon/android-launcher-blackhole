package com.evgenykon.blackhole

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.graphics.drawable.ColorDrawable
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.ImageView
import java.util.concurrent.Executors

/**
 * Фон лончера: стандартная чёрная дыра (статичная картинка), выбранная
 * картинка или зацикленное беззвучное видео. Один и тот же вью используется
 * на главном экране и на экране блокировки.
 */
class LauncherBackground @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val image = ImageView(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        scaleType = ImageView.ScaleType.CENTER_CROP
    }
    private val texture = TextureView(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        visibility = GONE
    }

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var player: MediaPlayer? = null
    private var videoUri: Uri? = null
    private var surfaceReady = false
    private var playerPrepared = false
    private var active = true
    private var loadToken = 0
    private var videoWidth = 0
    private var videoHeight = 0

    /** Экран блокировки: видео не играет, вместо него — кадр-постер. */
    var stillPosterInsteadOfVideo = false
        set(value) {
            if (field == value) return
            field = value
            refresh()
        }

    init {
        setBackgroundDrawable(ColorDrawable(Color.parseColor("#050506")))
        addView(image)
        addView(texture)
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                surfaceReady = true
                startPlayerIfNeeded()
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                applyVideoTransform()
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                surfaceReady = false
                releasePlayer()
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
    }

    /** Перечитать выбор фона из настроек. */
    fun refresh() {
        val state = BackgroundStore.read(context)
        loadToken++
        when {
            state.type == BackgroundStore.TYPE_VIDEO && state.source != null -> {
                if (stillPosterInsteadOfVideo) showVideoPoster() else showVideo(Uri.parse(state.source))
            }
            state.type == BackgroundStore.TYPE_IMAGE && state.source != null -> showImage(Uri.parse(state.source))
            else -> showDefault()
        }
    }

    fun resume() {
        active = true
        startPlayerIfNeeded()
    }

    fun pause() {
        active = false
        player?.let { if (it.isPlaying) it.pause() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        active = true
        refresh()
    }

    override fun onDetachedFromWindow() {
        active = false
        stopVideo()
        super.onDetachedFromWindow()
    }

    private fun showDefault() {
        stopVideo()
        texture.visibility = GONE
        image.visibility = VISIBLE
        BlackHoleBackdrop.apply(image)
    }

    private fun showVideoPoster() {
        stopVideo()
        texture.visibility = GONE
        image.visibility = VISIBLE
        val poster = BackgroundStore.posterFile(context)
        if (poster.exists()) {
            showImage(Uri.fromFile(poster))
        } else {
            showDefault()
            // постер ещё не сделан (видео выбрано старой версией) — сделаем
            val state = BackgroundStore.read(context)
            state.source?.let { source ->
                VideoPoster.generate(context, Uri.parse(source), poster) { refresh() }
            }
        }
    }

    private fun showVideo(uri: Uri) {
        image.setImageDrawable(null)
        image.visibility = VISIBLE
        texture.visibility = VISIBLE
        // Всегда перезапускаем: файл мог быть перезаписан новым видео по тому же пути.
        stopVideo()
        videoUri = uri
        if (!texture.isAvailable) {
            // surfaceTextureAvailable придёт сам, как только вью будет на экране
            return
        }
        surfaceReady = true
        startPlayerIfNeeded()
    }

    private fun showImage(uri: Uri) {
        stopVideo()
        texture.visibility = GONE
        image.visibility = VISIBLE
        val token = loadToken
        val w = if (width > 0) width else resources.displayMetrics.widthPixels
        val h = if (height > 0) height else resources.displayMetrics.heightPixels
        io.execute {
            val bitmap = decodeScaled(uri, w, h)
            main.post {
                if (token != loadToken) return@post
                if (bitmap != null) {
                    image.setImageBitmap(bitmap)
                } else {
                    Log.w(TAG, "image decode failed: $uri")
                    showDefault()
                }
            }
        }
    }

    private fun decodeScaled(uri: Uri, reqW: Int, reqH: Int): Bitmap? {
        return try {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= reqW && bounds.outHeight / (sample * 2) >= reqH) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        } catch (e: Exception) {
            Log.e(TAG, "decode failed: ${e.message}")
            null
        }
    }

    // ---------------------------------------------------------------- video

    private fun startPlayerIfNeeded() {
        val uri = videoUri ?: return
        if (!active || !surfaceReady) return
        val existing = player
        if (existing != null) {
            if (playerPrepared && !existing.isPlaying) {
                try {
                    existing.start()
                } catch (e: Exception) {
                    Log.w(TAG, "video start failed: ${e.message}")
                }
            }
            return
        }
        val st = texture.surfaceTexture ?: return
        try {
            readVideoSize(uri)
            val mp = MediaPlayer()
            player = mp
            playerPrepared = false
            mp.setDataSource(context, uri)
            mp.setSurface(Surface(st))
            mp.isLooping = true
            mp.setVolume(0f, 0f)
            mp.setOnVideoSizeChangedListener { _, _, _ -> applyVideoTransform() }
            mp.setOnPreparedListener {
                playerPrepared = true
                if (active) {
                    try {
                        it.start()
                    } catch (e: Exception) {
                        Log.w(TAG, "video start failed: ${e.message}")
                    }
                }
                applyVideoTransform()
            }
            mp.setOnErrorListener { _, what, extra ->
                Log.e(TAG, "video error $what/$extra")
                stopVideo()
                showDefault()
                true
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            Log.e(TAG, "video prepare failed: ${e.message}")
            stopVideo()
            showDefault()
        }
    }

    /** Размер видео с учётом поворота из метаданных (портретная съёмка часто 90°). */
    private fun readVideoSize(uri: Uri) {
        videoWidth = 0
        videoHeight = 0
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            if (w > 0 && h > 0) {
                if (rotation % 180 != 0) {
                    videoWidth = h
                    videoHeight = w
                } else {
                    videoWidth = w
                    videoHeight = h
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "video metadata failed: ${e.message}")
        } finally {
            try {
                retriever.release()
            } catch (e: Exception) {
                // ignore
            }
        }
    }

    private fun applyVideoTransform() {
        val mp = player ?: return
        var vw = videoWidth
        var vh = videoHeight
        if (vw <= 0 || vh <= 0) {
            vw = mp.videoWidth
            vh = mp.videoHeight
        }
        val w = texture.width
        val h = texture.height
        if (vw <= 0 || vh <= 0 || w <= 0 || h <= 0) return
        // MediaPlayer растягивает кадр на весь TextureView (w x h), поэтому
        // считаем масштаб от растянутого кадра: приводим к пропорциям видео и
        // покрываем экран (centerCrop).
        val scale = maxOf(w.toFloat() / vw, h.toFloat() / vh)
        val targetW = vw * scale
        val targetH = vh * scale
        val matrix = Matrix()
        matrix.setScale(targetW / w, targetH / h)
        matrix.postTranslate((w - targetW) / 2f, (h - targetH) / 2f)
        texture.setTransform(matrix)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { applyVideoTransform() }
    }

    private fun stopVideo() {
        videoUri = null
        releasePlayer()
    }

    private fun releasePlayer() {
        playerPrepared = false
        player?.let {
            try {
                it.setSurface(null)
            } catch (e: Exception) {
                // ignore
            }
            try {
                it.release()
            } catch (e: Exception) {
                // ignore
            }
        }
        player = null
    }

    companion object {
        private const val TAG = "LauncherBackground"
    }
}