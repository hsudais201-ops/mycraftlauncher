package com.mf.minecraftlauncher.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.util.LruCache
import android.widget.ImageView
import com.mf.minecraftlauncher.R
import com.mf.minecraftlauncher.core.FeatureRules
import java.io.File
import java.util.concurrent.Executor

/**
 * Shows feature icons without holding the screen up or the memory down: pictures are shrunk to the size shown, kept in a
 * cache of 2 MB, and loaded one time each on a background thread. Until a picture is there (or when it cannot be had) the
 * ImageView shows the standard feature icon. Used from the main thread only.
 */
class FeatureIcons(
    private val ui: Ui,
    private val io: Executor,
    private val handler: Handler,
    /** Called on the main thread when a new picture is ready: the list asks its rows to look again. */
    private val onLoaded: () -> Unit
) {
    private val targetPx = ui.dp(44)
    private val cache = object : LruCache<String, Bitmap>(2 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val loading = HashSet<String>()
    private val failed = HashSet<String>()

    /**
     * Puts the icon named [key] into [view]. [source] finds the file (it may download it, so it runs on the background
     * thread). A picture that changes must get a new key.
     */
    fun show(view: ImageView, key: String, source: () -> File?) {
        val cached = cache.get(key)
        if (cached != null) {
            view.setImageBitmap(cached)
            return
        }
        view.setImageResource(R.drawable.ic_feature)
        if (key in failed || !loading.add(key)) return
        io.execute {
            val bitmap = try {
                source()?.let { decode(it) }
            } catch (e: Exception) {
                null
            } catch (e: OutOfMemoryError) {
                null
            }
            handler.post {
                loading.remove(key)
                if (bitmap != null) {
                    cache.put(key, bitmap)
                    onLoaded()
                } else {
                    failed.add(key)
                }
            }
        }
    }

    private fun decode(file: File): Bitmap? {
        if (!file.isFile || file.length() > FeatureRules.MAX_ICON_BYTES) return null
        val bounds = BitmapFactory.Options()
        bounds.inJustDecodeBounds = true
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth > 4096 || bounds.outHeight > 4096) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetPx && bounds.outHeight / (sample * 2) >= targetPx) sample *= 2
        val options = BitmapFactory.Options()
        options.inSampleSize = sample
        return BitmapFactory.decodeFile(file.path, options)
    }
}
