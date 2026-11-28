package com.voxelport.android

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TextFileTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(bytes: ByteArray, name: String = "a.yml"): File = tmp.newFile(name).apply { writeBytes(bytes) }
    private fun opened(f: File) = (TextFile.open(f) as TextFile.Result.Opened).doc
    private fun refused(f: File) = (TextFile.open(f) as TextFile.Result.Refused).why

    @Test fun opensUtf8Text() {
        assertEquals("motd=héllo\n", opened(file("motd=héllo\n".toByteArray())).text)
    }

    @Test fun anEmptyFileOpens() {
        assertEquals("", opened(file(ByteArray(0))).text)
    }

    @Test fun refusesBinaryAndNonUtf8() {
        assertEquals(TextFile.Why.NOT_TEXT, refused(file(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4, 0, 0), "p.jar")))
        assertEquals(TextFile.Why.NOT_TEXT, refused(file(byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0x41), "b.txt")))
    }

    @Test fun refusesFilesThatAreTooBig() {
        assertEquals(TextFile.Why.TOO_BIG, refused(file(ByteArray(TextFile.MAX_BYTES + 1) { 'a'.code.toByte() })))
    }

    @Test fun refusesAMissingFile() {
        assertEquals(TextFile.Why.UNREADABLE, refused(File(tmp.root, "gone.txt")))
    }

    @Test fun savingUnchangedTextKeepsEveryByte() {
        for ((i, original) in listOf("a\r\nb\r\n", "a\nb", "﻿a\r\nb\r\n").withIndex()) {
            val f = file(original.toByteArray(), "k$i.txt")
            val doc = opened(f)
            assertTrue("the editor only ever sees \n", '\r' !in doc.text && !doc.text.startsWith("﻿"))
            assertTrue(TextFile.save(doc, doc.text) is TextFile.Saved.Done)
            assertArrayEquals(original.toByteArray(), f.readBytes())
        }
    }

    @Test fun editedLinesKeepWindowsEndings() {
        val f = file("a\r\nb\r\n".toByteArray())
        TextFile.save(opened(f), "a\nc\nd\n")
        assertEquals("a\r\nc\r\nd\r\n", f.readText())
    }

    @Test fun savingLeavesNoTempFileAndReturnsTheNewDocument() {
        val f = file("one".toByteArray())
        val after = (TextFile.save(opened(f), "two") as TextFile.Saved.Done).doc
        assertEquals("two", f.readText())
        assertEquals(listOf("a.yml"), tmp.root.list()!!.toList())
        assertTrue("a second save is not seen as a conflict", TextFile.save(after, "three") is TextFile.Saved.Done)
    }

    @Test fun aFileChangedUnderneathIsNotOverwrittenWithoutAsking() {
        val f = file("one".toByteArray())
        val doc = opened(f)
        f.writeText("written by the server")
        assertTrue(TextFile.save(doc, "mine") is TextFile.Saved.Changed)
        assertEquals("written by the server", f.readText())
        assertTrue(TextFile.save(doc, "mine", overwrite = true) is TextFile.Saved.Done)
        assertEquals("mine", f.readText())
    }

    @Test fun aFailedSaveLeavesTheOldFile() {
        val f = file("one".toByteArray())
        val doc = opened(f)
        f.delete()
        f.mkdir()
        File(f, "x").writeText("x")
        assertTrue(TextFile.save(doc, "mine", overwrite = true) is TextFile.Saved.Failed)
        assertTrue(f.isDirectory)
        assertEquals(listOf("a.yml"), tmp.root.list()!!.toList())
    }
}
