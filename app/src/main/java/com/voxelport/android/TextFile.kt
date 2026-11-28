package com.voxelport.android

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.StandardCopyOption
import java.nio.file.Files as NioFiles

/**
 * Reading and writing a text file for the in-app editor. Anything that is not clearly UTF-8 text is refused rather than
 * shown, because saving it back would damage it. A save replaces the file in one step, so it is never left half written.
 */
object TextFile {
    /** The text field on a phone gets sluggish well before this; server and plugin configs are far smaller. */
    const val MAX_BYTES = 256 * 1024
    private const val BOM = "﻿"

    enum class Why { TOO_BIG, NOT_TEXT, UNREADABLE }

    /** [text] uses \n only; the file's own line ending and byte order mark are put back on save. */
    class Doc(val file: File, val text: String, val crlf: Boolean, val bom: Boolean, val onDisk: ByteArray)

    sealed interface Result {
        class Opened(val doc: Doc) : Result
        class Refused(val why: Why) : Result
    }

    sealed interface Saved {
        class Done(val doc: Doc) : Saved
        /** Something else (usually the running server) wrote the file after it was opened. Nothing was saved. */
        data object Changed : Saved
        class Failed(val detail: String) : Saved
    }

    fun open(file: File): Result {
        if (!file.isFile) return Result.Refused(Why.UNREADABLE)
        if (file.length() > MAX_BYTES) return Result.Refused(Why.TOO_BIG)
        val bytes = try { file.readBytes() } catch (e: IOException) { return Result.Refused(Why.UNREADABLE) }
        return parse(file, bytes)?.let { Result.Opened(it) } ?: Result.Refused(Why.NOT_TEXT)
    }

    private fun parse(file: File, bytes: ByteArray): Doc? {
        if (bytes.any { it == 0.toByte() }) return null
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        val raw = try { decoder.decode(ByteBuffer.wrap(bytes)).toString() } catch (e: CharacterCodingException) { return null }
        val bom = raw.startsWith(BOM)
        val body = raw.removePrefix(BOM)
        val crlf = body.contains("\r\n")
        return Doc(file, if (crlf) body.replace("\r\n", "\n") else body, crlf, bom, bytes)
    }

    fun save(doc: Doc, text: String, overwrite: Boolean = false): Saved {
        val file = doc.file
        var scratch: File? = null
        return try {
            if (!overwrite && !(file.isFile && file.readBytes().contentEquals(doc.onDisk))) return Saved.Changed
            // Unchanged text keeps the original bytes, even for a file with mixed line endings.
            val bytes = if (text == doc.text) doc.onDisk
                else ((if (doc.bom) BOM else "") + if (doc.crlf) text.replace("\n", "\r\n") else text).toByteArray()
            // Named like the importer's scratch files, which the file list hides.
            val next = File.createTempFile(".vp-import-edit", null, file.parentFile).also { scratch = it }
            next.writeBytes(bytes)
            NioFiles.move(next.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            Saved.Done(Doc(file, text, doc.crlf, doc.bom, bytes))
        } catch (e: IOException) {
            Saved.Failed(e.message ?: e.toString())
        } finally {
            scratch?.delete()
        }
    }
}
