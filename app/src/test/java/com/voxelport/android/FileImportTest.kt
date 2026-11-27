package com.voxelport.android

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FileImportTest {
    private val dirs = mutableListOf<File>()

    @After fun tidy() { dirs.forEach { it.deleteRecursively() } }

    private fun temp(): File = Files.createTempDirectory("vp-import-").toFile().also { dirs += it }

    private class Mem(override val name: String, private val text: String? = null, private val kids: List<Mem> = emptyList()) : FileImport.Node {
        override val isDirectory get() = text == null
        override fun children() = kids
        override fun open(): InputStream = text!!.byteInputStream()
    }

    private fun zip(vararg entries: Pair<String, String>): File {
        val f = File(temp(), "pack.zip")
        ZipOutputStream(f.outputStream()).use { out ->
            for ((name, text) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(text.toByteArray())
                out.closeEntry()
            }
        }
        return f
    }

    private fun files(root: File) = root.walkTopDown().filter { it.isFile }.map { it.relativeTo(root).invariantSeparatorsPath }.sorted().toList()

    private fun refused(code: String, block: () -> Unit) {
        try {
            block()
            fail("expected $code")
        } catch (e: FileImport.Refused) {
            assertEquals(code, e.code)
        }
    }

    @Test fun `a folder is copied with everything inside it`() {
        val into = temp()
        val made = FileImport.copyTree(Mem("world", kids = listOf(Mem("level.dat", "L"), Mem("region", kids = listOf(Mem("r.0.0.mca", "R"))), Mem("empty"))), into)
        assertEquals("world", made.name)
        assertEquals(listOf("level.dat", "region/r.0.0.mca"), files(made))
        assertTrue(File(made, "empty").isDirectory)
        assertEquals("R", File(made, "region/r.0.0.mca").readText())
    }

    @Test fun `a taken name gets a number and nothing is overwritten`() {
        val into = temp()
        File(into, "world").mkdirs()
        File(into, "world/keep.txt").writeText("mine")
        val second = FileImport.copyTree(Mem("world", kids = listOf(Mem("a", "1"))), into)
        val third = FileImport.copyTree(Mem("world", kids = emptyList()), into)
        assertEquals("world (2)", second.name)
        assertEquals("world (3)", third.name)
        assertEquals("mine", File(into, "world/keep.txt").readText())
    }

    @Test fun `a folder with an unsafe name inside is refused and leaves nothing behind`() {
        for (bad in listOf("..", ".", "a/b", "a\\b", "")) {
            val into = temp()
            refused("unsafe") { FileImport.copyTree(Mem("pack", kids = listOf(Mem("ok", "1"), Mem(bad, "2"))), into) }
            assertEquals(emptyList<String>(), into.list()!!.toList())
        }
    }

    @Test fun `a copy that fails part way is removed`() {
        val into = temp()
        val broken = object : FileImport.Node {
            override val name = "broken"
            override val isDirectory = false
            override fun children() = emptyList<FileImport.Node>()
            override fun open(): InputStream = throw java.io.IOException("gone")
        }
        val tree = object : FileImport.Node {
            override val name = "pack"
            override val isDirectory = true
            override fun children() = listOf(Mem("ok", "1"), broken)
            override fun open(): InputStream = error("a folder")
        }
        refused("failed") { FileImport.copyTree(tree, into) }
        assertEquals(emptyList<String>(), into.list()!!.toList())
    }

    @Test fun `copying stops before the phone is full`() {
        val into = temp()
        refused("no-space") { FileImport.copyTree(Mem("big", kids = listOf(Mem("a", "x".repeat(100)))), into, room = 50) }
        assertEquals(emptyList<String>(), into.list()!!.toList())
    }

    @Test fun `a zip is unpacked into a new folder named after it`() {
        val into = temp()
        val made = FileImport.unzip(zip("config.yml" to "c", "data/a.txt" to "a", "emptydir/" to ""), into, "pack.zip")
        assertEquals("pack", made.name)
        assertEquals(listOf("config.yml", "data/a.txt"), files(made))
        assertTrue(File(made, "emptydir").isDirectory)
        assertEquals("pack (2)", FileImport.unzip(zip("x" to "1"), into, "pack.ZIP").name)
    }

    @Test fun `a zip that reaches outside the folder is refused and writes nothing`() {
        for (bad in listOf("../evil.txt", "a/../../evil.txt", "/etc/evil", "c:\\evil", "a\\b")) {
            val into = temp()
            val inner = File(into, "inner").apply { mkdirs() }
            refused("unsafe") { FileImport.unzip(zip("ok.txt" to "1", bad to "2"), inner, "pack.zip") }
            assertEquals(emptyList<String>(), inner.list()!!.toList())
            assertFalse(File(into, "evil.txt").exists())
        }
    }

    @Test fun `a zip that unpacks to more than there is room for is refused`() {
        val into = temp()
        refused("no-space") { FileImport.unzip(zip("a" to "x".repeat(10_000)), into, "pack.zip", room = 5_000) }
        assertEquals(emptyList<String>(), into.list()!!.toList())
    }

    @Test fun `a file that is not a zip is refused`() {
        val into = temp()
        val notZip = File(temp(), "x.zip").apply { writeText("hello") }
        refused("bad-zip") { FileImport.unzip(notZip, into, "x.zip") }
        assertEquals(emptyList<String>(), into.list()!!.toList())
    }
}
