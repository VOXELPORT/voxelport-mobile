package com.voxelport.android

import java.io.File
import java.io.InputStream
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Copying a picked folder, or the contents of a zip, into the server folder. Plain logic, so it is unit-tested.
 *
 * Nothing is overwritten (a taken name gets a number), and everything is built in a hidden folder that only gets its
 * real name once it is complete, so a server never sees half of it. Names that would land outside are refused.
 */
object FileImport {
    /** [code]: "unsafe", "too-big", "no-space", "bad-zip" or "failed". */
    class Refused(val code: String, message: String) : Exception(message)

    /** Something in the folder the person picked. */
    interface Node {
        val name: String
        val isDirectory: Boolean
        fun children(): List<Node>
        fun open(): InputStream
    }

    const val MAX_ENTRIES = 50_000
    const val MAX_DEPTH = 64
    private const val KEEP_FREE = 200L * 1024 * 1024

    /** [name], or "name (2)", "name (3)"... whichever is not taken in [dir]. */
    fun freeName(dir: File, name: String): File {
        var f = File(dir, name)
        var n = 2
        while (f.exists()) f = File(dir, "$name (${n++})")
        return f
    }

    /** [room]: how many bytes may be written. */
    fun copyTree(source: Node, into: File, room: Long = into.usableSpace - KEEP_FREE): File {
        checkName(source.name)
        val budget = Budget(room)
        return build(into, source.name) { top ->
            fun copy(node: Node, to: File, depth: Int) {
                if (depth > MAX_DEPTH) throw Refused("too-big", "folders nested too deeply")
                for (child in node.children()) {
                    checkName(child.name)
                    budget.entry()
                    val target = File(to, child.name)
                    if (child.isDirectory) {
                        mkdirs(target)
                        copy(child, target, depth + 1)
                    } else {
                        child.open().use { budget.copy(it, target) }
                    }
                }
            }
            copy(source, top, 1)
        }
    }

    fun unzip(zip: File, into: File, zipName: String, room: Long = into.usableSpace - KEEP_FREE): File {
        val folder = zipName.replace(Regex("(?i)\\.zip$"), "").ifBlank { "unzipped" }
        checkName(folder)
        val budget = Budget(room)
        val opened = try { ZipFile(zip) } catch (e: ZipException) { throw Refused("bad-zip", e.message ?: "not a zip") }
        return opened.use { z ->
            build(into, folder) { top ->
                for (entry in z.entries()) {
                    budget.entry()
                    val parts = entry.name.removeSuffix("/").split('/')
                    if (parts.size > MAX_DEPTH) throw Refused("too-big", "folders nested too deeply")
                    parts.forEach(::checkName)
                    val target = File(top, parts.joinToString(File.separator))
                    if (entry.isDirectory) {
                        mkdirs(target)
                    } else {
                        mkdirs(target.parentFile!!)
                        z.getInputStream(entry).use { budget.copy(it, target) }
                    }
                }
            }
        }
    }

    /** One plain name: no way up, no separators, no drive letters. */
    private fun checkName(name: String) {
        if (name.isEmpty() || name == "." || name == ".." || name.any { it == '/' || it == '\\' || it == ':' || it == '\u0000' })
            throw Refused("unsafe", "\"$name\" is not a safe file name")
    }

    private fun mkdirs(dir: File) {
        if (!dir.isDirectory && !dir.mkdirs()) throw Refused("failed", "could not make the folder ${dir.name}")
    }

    /** Fills a hidden folder, then gives it its name. Anything going wrong removes it. */
    private fun build(into: File, name: String, fill: (File) -> Unit): File {
        mkdirs(into)
        val work = freeName(into, ".vp-import")
        mkdirs(work)
        try {
            fill(work)
            val target = freeName(into, name)
            if (!work.renameTo(target)) throw Refused("failed", "could not name the new folder")
            return target
        } catch (e: Refused) {
            work.deleteRecursively()
            throw e
        } catch (e: Exception) {
            work.deleteRecursively()
            throw Refused("failed", e.message ?: e.toString())
        }
    }

    /** Counts what is really written: a zip's own size claims are not to be trusted. */
    private class Budget(private var room: Long) {
        private var entries = 0

        fun entry() {
            if (++entries > MAX_ENTRIES) throw Refused("too-big", "too many files")
        }

        fun copy(input: InputStream, target: File) {
            target.outputStream().use { out ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    room -= n
                    if (room < 0) throw Refused("no-space", "not enough free space")
                    out.write(buffer, 0, n)
                }
            }
        }
    }
}
