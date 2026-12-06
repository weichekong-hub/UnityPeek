package dev.unitypeek.core

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.InputStream

object FileAccess {

    fun displayName(context: Context, uri: Uri): String {
        var name = uri.lastPathSegment ?: "unknown"
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) {
                    val v = c.getString(idx)
                    if (!v.isNullOrBlank()) name = v
                }
            }
        } catch (_: Exception) {
        }
        return name
    }

    fun size(context: Context, uri: Uri): Long {
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && c.moveToFirst() && !c.isNull(idx)) return c.getLong(idx)
            }
        } catch (_: Exception) {
        }
        return -1
    }

    fun readAll(context: Context, uri: Uri): ByteArray {
        context.contentResolver.openInputStream(uri)?.use { ins -> return ins.readBytes() }
        throw IllegalStateException("无法打开该文件（权限或格式问题）")
    }

    fun openStream(context: Context, uri: Uri): InputStream? =
        try {
            context.contentResolver.openInputStream(uri)
        } catch (e: Exception) {
            null
        }
}