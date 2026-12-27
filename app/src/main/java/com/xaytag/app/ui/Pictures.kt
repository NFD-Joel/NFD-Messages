package com.xaytag.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.xaytag.app.sms.Outgoing
import java.io.ByteArrayOutputStream

/** Bilder in Nachrichten: klein machen zum Senden, laden zum Anzeigen. */
object Pictures {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024 }

    fun load(context: Context, uri: Uri, size: Int): ImageBitmap? = (cache.get("$uri $size") ?: runCatching { decode(context, uri, size) }.getOrNull()?.also { cache.put("$uri $size", it) })?.asImageBitmap()
    fun cached(uri: Uri, size: Int): ImageBitmap? = cache.get("$uri $size")?.asImageBitmap()

    private fun decode(context: Context, uri: Uri, size: Int): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val long = maxOf(info.size.width, info.size.height)
        if (long > size) d.setTargetSize((info.size.width.toLong() * size / long).toInt().coerceAtLeast(1), (info.size.height.toLong() * size / long).toInt().coerceAtLeast(1))
    }

    /** Netze nehmen nur kleine MMS an, oft 300 KB. Lieber kleiner als zu stark gepresst. */
    fun shrink(context: Context, uri: Uri, limit: Int, name: String): Outgoing {
        require(limit > 20_000) { "There is no more room for pictures" }
        val type = context.contentResolver.getType(uri).orEmpty()
        if (type == "image/gif") context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }.let { if (it.size <= limit) return Outgoing(type, "$name.gif", it) }
        for (size in (if (limit > 1_000_000) listOf(3200, 2400) else emptyList()) + listOf(1600, 1280, 1024, 800, 640, 480, 320)) {
            val b = decode(context, uri, size)
            for (quality in listOf(85, 72, 60)) {
                val out = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
                if (out.size <= limit) return Outgoing("image/jpeg", "$name.jpg", out)
            }
        }
        throw java.io.IOException("This picture is too large")
    }
}
