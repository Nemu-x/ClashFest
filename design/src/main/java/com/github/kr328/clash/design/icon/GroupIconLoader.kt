package com.github.kr328.clash.design.icon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.RectF
import android.os.SystemClock
import android.util.Base64
import android.util.LruCache
import com.caverock.androidsvg.SVG
import com.github.kr328.clash.service.icon.GroupIconFetcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Bitmaps for proxy-group icons, shared by every place that shows a group. Main thread only; the
 * loading itself runs in the background and one image is loaded once however many views want it.
 */
internal object GroupIconLoader {
    /** Longest side of a decoded icon; the largest slot is 28dp. */
    private const val SIZE_PX = 112
    private const val MAX_SOURCE_SIDE_PX = 4096
    private const val MAX_SVG_USES = 32
    private const val RETRY_AFTER_MS = 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val slots = Semaphore(3)
    private val bitmaps = LruCache<GroupIcon, Bitmap>(128)
    private val failedAt = LruCache<GroupIcon, Long>(128)
    private val waiting = HashMap<GroupIcon, MutableList<(Bitmap?) -> Unit>>()

    @Volatile
    private var fetcher: GroupIconFetcher? = null

    fun cached(icon: GroupIcon): Bitmap? = bitmaps.get(icon)

    /** True while a failed icon is left alone: lists rebind every few seconds. */
    fun failedRecently(icon: GroupIcon): Boolean =
        failedAt.get(icon)?.let { SystemClock.elapsedRealtime() - it < RETRY_AFTER_MS } == true

    fun load(context: Context, icon: GroupIcon, onDone: (Bitmap?) -> Unit) {
        waiting[icon]?.let {
            it += onDone
            return
        }
        waiting[icon] = mutableListOf(onDone)
        val app = context.applicationContext
        scope.launch {
            val bitmap = slots.withPermit { withContext(Dispatchers.IO) { produce(app, icon) } }
            if (bitmap != null) {
                bitmaps.put(icon, bitmap)
                failedAt.remove(icon)
            } else {
                failedAt.put(icon, SystemClock.elapsedRealtime())
            }
            waiting.remove(icon)?.forEach { it(bitmap) }
        }
    }

    private fun produce(context: Context, icon: GroupIcon): Bitmap? = runCatching {
        when (icon) {
            is GroupIcon.Remote -> {
                val f = fetcher ?: GroupIconFetcher(context.cacheDir).also { fetcher = it }
                f.load(icon.url, ::decode)
            }
            is GroupIcon.Inline ->
                decode(if (icon.base64) Base64.decode(percentDecode(icon.payload), Base64.DEFAULT) else percentDecode(icon.payload))
            is GroupIcon.Text -> null
        }
    }.getOrNull()

    // runCatching on purpose: a hostile picture may end in OutOfMemoryError or StackOverflowError.
    private fun decode(bytes: ByteArray): Bitmap? = runCatching {
        decodeRaster(bytes) ?: decodeSvg(bytes)
    }.getOrNull()

    private fun decodeRaster(bytes: ByteArray): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val longest = maxOf(options.outWidth, options.outHeight)
        if (options.outWidth <= 0 || options.outHeight <= 0 || longest > MAX_SOURCE_SIDE_PX) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (longest / (options.inSampleSize * 2) >= SIZE_PX) options.inSampleSize *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    private fun decodeSvg(bytes: ByteArray): Bitmap? {
        val text = String(bytes)
        // Entities and nested <use> can blow a small file up to an endless drawing.
        if ("<svg" !in text || "<!ENTITY" in text) return null
        if (text.split("<use").size - 1 > MAX_SVG_USES) return null
        val svg = SVG.getFromString(text)
        val box = svg.documentViewBox ?: RectF(0f, 0f, svg.documentWidth, svg.documentHeight).also {
            if (it.width() <= 0f || it.height() <= 0f) return null
            svg.setDocumentViewBox(0f, 0f, it.width(), it.height())
        }
        if (box.width() <= 0f || box.height() <= 0f) return null
        val scale = SIZE_PX / maxOf(box.width(), box.height())
        val width = (box.width() * scale).toInt().coerceAtLeast(1)
        val height = (box.height() * scale).toInt().coerceAtLeast(1)
        svg.setDocumentWidth(width.toFloat())
        svg.setDocumentHeight(height.toFloat())
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { svg.renderToCanvas(Canvas(it)) }
    }
}
