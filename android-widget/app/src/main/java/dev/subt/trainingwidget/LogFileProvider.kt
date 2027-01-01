package dev.subt.trainingwidget

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File

/** Hands the debug log to the share sheet as a read-only .txt file (files in cache/shared only). */
class LogFileProvider : ContentProvider() {
    companion object {
        fun uriFor(ctx: Context, name: String): Uri = Uri.parse("content://${ctx.packageName}.logs/$name")
    }

    private fun fileOf(uri: Uri): File? {
        val name = uri.lastPathSegment ?: return null
        if (name.contains('/') || name.contains("..")) return null
        val dir = File(context?.cacheDir ?: return null, "shared")
        return File(dir, name).takeIf { it.isFile }
    }

    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val f = fileOf(uri) ?: throw java.io.FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val f = fileOf(uri) ?: return null
        val c = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
        c.addRow(arrayOf<Any>(f.name, f.length()))
        return c
    }

    override fun getType(uri: Uri): String = when {
        uri.lastPathSegment?.endsWith(".gpx") == true -> "application/gpx+xml"
        uri.lastPathSegment?.endsWith(".kml") == true -> RouteOut.KML
        uri.lastPathSegment?.endsWith(".jpg") == true -> "image/jpeg"
        uri.lastPathSegment?.endsWith(".png") == true -> "image/png"
        else -> "text/plain"
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
