package dev.subt.trainingwidget

import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream

/**
 * Crash-safe storage for a JSON array kept in one file (pure Java IO, no Android): a write goes to a temp file, is flushed to disk, and is
 * renamed over the real file, after the previous good file was copied to ".bak". A read that finds the main file missing or unparseable
 * recovers from ".bak" (and says so through [onProblem]); it never treats a damaged file as empty, so the next write can't overwrite
 * what could still be recovered.
 */
object SafeFile {
    /** The result of a read: [array] is null only when there is no readable copy at all, and [damaged] says whether a file was there but unreadable. */
    class Read(val array: JSONArray?, val recoveredFromBackup: Boolean, val damaged: Boolean)

    private fun bak(f: File) = File(f.path + ".bak")
    private fun tmp(f: File) = File(f.path + ".tmp")

    private fun parse(f: File): JSONArray? = runCatching { if (f.exists()) JSONArray(f.readText()) else null }.getOrNull()

    fun read(f: File): Read {
        val main = parse(f)
        if (main != null) return Read(main, false, false)
        val b = parse(bak(f))
        val mainThere = f.exists() && f.length() > 0
        if (b != null) return Read(b, true, mainThere)
        return Read(if (mainThere || bak(f).exists()) null else JSONArray(), false, mainThere || bak(f).exists())
    }

    /** Writes [text] (a JSON array) atomically; the old good file becomes the backup. Throws on failure, leaving the old file in place. */
    fun write(f: File, array: JSONArray) {
        val text = array.toString()
        f.parentFile?.mkdirs()
        val t = tmp(f)
        FileOutputStream(t).use { it.write(text.toByteArray(Charsets.UTF_8)); it.fd.sync() }
        // the new file must parse before it replaces anything
        JSONArray(t.readText())
        if (parse(f) != null) runCatching { f.copyTo(bak(f), overwrite = true) }
        if (!t.renameTo(f)) {
            // some file systems refuse to rename over an existing file
            if (f.exists() && !f.delete()) throw java.io.IOException("can't replace ${f.name}")
            if (!t.renameTo(f)) throw java.io.IOException("can't rename ${t.name}")
        }
    }
}
