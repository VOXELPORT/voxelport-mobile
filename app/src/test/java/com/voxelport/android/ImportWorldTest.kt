package com.voxelport.android

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Importing a world from a foreign zip (Aternos, another host, a friend's copy): not a VoxelPort backup,
 * no voxelport-backup.json, the world files sitting wherever that other host happened to put them.
 */
class ImportWorldTest {
    private val cleanup = mutableListOf<File>()

    @After fun tidy() { cleanup.forEach { it.deleteRecursively() } }

    private class Server(val root: File, val serverDir: File, val backupDir: File)

    private fun server(level: String = "world"): Server {
        val root = Files.createTempDirectory("vp-import-").toFile().also { cleanup += it }
        val s = File(root, "server").apply { mkdirs() }
        File(s, "server.properties").writeText("motd=Test\nlevel-name=$level\nserver-port=25565\n")
        File(s, "$level/region").mkdirs()
        File(s, "$level/level.dat").writeBytes(bytes(2000))
        File(s, "$level/region/r.0.0.mca").writeBytes(bytes(50_000))
        File(s, "ops.json").writeText("""[{"name":"Steve"}]""")
        File(s, "server.jar").writeText("not part of a world")
        File(s, "plugins").mkdirs()
        File(s, "plugins/keep.yml").writeText("a plugin file")
        return Server(root, s, File(root, "backups"))
    }

    private fun bytes(n: Int) = ByteArray(n).also { Random(n.toLong()).nextBytes(it) }

    private fun zip(file: File, vararg entries: Pair<String, ByteArray>) {
        file.parentFile?.mkdirs()
        ZipOutputStream(file.outputStream()).use { z ->
            for ((name, body) in entries) { z.putNextEntry(ZipEntry(name)); z.write(body); z.closeEntry() }
        }
    }

    private fun code(block: () -> Unit): String {
        try { block() } catch (e: BackupException) { return e.code }
        fail("expected a BackupException")
        return ""
    }

    @Test fun `a world at the root of the zip is found and put in place`() {
        val s = server()
        val levelDat = bytes(999)
        val src = File(s.root, "src.zip")
        zip(src, "level.dat" to levelDat, "region/r.0.0.mca" to bytes(1000), "session.lock" to "held".toByteArray())

        val res = Backups.importWorld(s.serverDir, s.backupDir, src)

        assertTrue(levelDat.contentEquals(File(s.serverDir, "world/level.dat").readBytes()))
        assertTrue(File(s.serverDir, "world/region/r.0.0.mca").isFile)
        assertFalse("a lock file from the source is never carried over", File(s.serverDir, "world/session.lock").exists())
        assertEquals("world", res.levelName)
        assertTrue("plugins are not touched", File(s.serverDir, "plugins/keep.yml").isFile)
    }

    @Test fun `a world one folder down, as Aternos exports it, is also found`() {
        val s = server()
        val levelDat = bytes(999)
        val src = File(s.root, "src.zip")
        zip(src, "MyAternosWorld/level.dat" to levelDat, "MyAternosWorld/region/r.0.0.mca" to bytes(1000))

        val res = Backups.importWorld(s.serverDir, s.backupDir, src)

        assertTrue(levelDat.contentEquals(File(s.serverDir, "world/level.dat").readBytes()))
        assertEquals("world", res.levelName)
    }

    @Test fun `the current world is saved first so an import can be undone`() {
        val s = server()
        val before = File(s.serverDir, "world/level.dat").readBytes()
        val src = File(s.root, "src.zip")
        zip(src, "level.dat" to bytes(111))

        val res = Backups.importWorld(s.serverDir, s.backupDir, src)

        assertTrue(res.safetyBackup!!.endsWith("_before-import.zip"))
        val (meta, _) = Backups.readInfo(File(s.backupDir, res.safetyBackup!!))
        assertEquals("before-import", meta.reason)
        Backups.restore(s.serverDir, s.backupDir, res.safetyBackup!!)
        assertTrue(before.contentEquals(File(s.serverDir, "world/level.dat").readBytes()))
    }

    @Test fun `a zip with no level dat anywhere is refused before anything is touched`() {
        val s = server()
        val before = File(s.serverDir, "world/level.dat").readBytes()
        val src = File(s.root, "src.zip")
        zip(src, "readme.txt" to "not a world".toByteArray())

        assertEquals("no-world", code { Backups.importWorld(s.serverDir, s.backupDir, src) })
        assertTrue(before.contentEquals(File(s.serverDir, "world/level.dat").readBytes()))
        assertTrue("no safety backup was taken for a rejected import", s.backupDir.listFiles().isNullOrEmpty())
    }

    @Test fun `a file that is not a zip at all is refused`() {
        val s = server()
        val src = File(s.root, "src.zip")
        src.writeText("not a zip")
        assertEquals("bad-backup", code { Backups.importWorld(s.serverDir, s.backupDir, src) })
    }

    @Test fun `a zip that tries to write outside the server folder is refused`() {
        val s = server()
        val before = File(s.serverDir, "world/level.dat").readBytes()
        val src = File(s.root, "src.zip")
        zip(src, "level.dat" to bytes(10), "../../evil.txt" to "pwned".toByteArray())

        val c = code { Backups.importWorld(s.serverDir, s.backupDir, src) }
        assertTrue(c == "unsafe" || c == "failed" || c == "no-world")
        assertFalse(File(s.root, "evil.txt").exists())
        assertFalse(File(s.root.parentFile, "evil.txt").exists())
        assertTrue(before.contentEquals(File(s.serverDir, "world/level.dat").readBytes()))
    }

    @Test fun `no temporary folders are left after an import`() {
        val s = server()
        val src = File(s.root, "src.zip")
        zip(src, "level.dat" to bytes(10))
        Backups.importWorld(s.serverDir, s.backupDir, src)
        assertTrue(s.serverDir.list()!!.none { it.startsWith(".vp-") })
    }

    @Test fun `importing into a level-name that is not plain falls back to world`() {
        val s = server()
        File(s.serverDir, "server.properties").writeText("level-name=../../escape\n")
        val src = File(s.root, "src.zip")
        zip(src, "level.dat" to bytes(10))
        val res = Backups.importWorld(s.serverDir, s.backupDir, src)
        assertEquals("world", res.levelName)
    }
}
