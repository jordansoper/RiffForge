package com.riffforge.platform

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.riffforge.share.Outside
import java.io.IOException
import java.io.OutputStream

/** Documents/RiffForge, or RiffForge-fex for that app, as both can be on a device. An app may put files there without asking, and see its own; Android leaves them there when it is uninstalled. */
internal class Documents(private val context: Context) : Outside {
    override val where = "Documents/RiffForge" + if (context.packageName.endsWith(".fex")) "-fex" else ""
    private val resolver get() = context.contentResolver

    override fun put(name: String, old: String?, write: (OutputStream) -> Unit): String {
        val new = resolver.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, where); put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: throw IOException("The file could not be made.")
        try {
            write(resolver.openOutputStream(new, "w") ?: throw IOException("The file could not be opened."))
            // The old one goes first, so that the new one can have its name.
            if (old != null) delete(old)
            resolver.update(new, ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) { runCatching { resolver.delete(new, null, null) }; throw e }
        return "${ContentUris.parseId(new)}"
    }

    private fun uri(ref: String): Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY, ref.toLong())
    /** One that is in the bin is not found. */
    override fun has(ref: String) = runCatching { resolver.query(uri(ref), arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToFirst() } }.getOrNull() == true
    override fun delete(ref: String) { resolver.delete(uri(ref), null, null) }
}
