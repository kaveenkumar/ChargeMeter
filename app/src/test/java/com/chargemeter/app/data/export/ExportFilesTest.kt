package com.chargemeter.app.data.export

import java.io.File
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExportFilesTest {
    @get:Rule val folder = TemporaryFolder()
    @Test fun `simultaneous exports get distinct complete files`() {
        val executor = Executors.newFixedThreadPool(4)
        try {
            val jobs = (1..12).map { n -> executor.submit<File> {
                ExportFiles.write(folder.root, "json", 1000) { it.write("{\"id\":$n}") }
            } }
            val files = jobs.map { it.get() }
            assertEquals(12, files.map { it.name }.toSet().size)
            assertEquals((1..12).map { "{\"id\":$it}" }.toSet(), files.map { it.readText() }.toSet())
        } finally { executor.shutdownNow() }
    }
    @Test fun `failed write keeps previous share and leaves no partial file`() {
        val old = ExportFiles.write(folder.root, "csv") { it.write("previous") }
        try {
            ExportFiles.write(folder.root, "csv") { it.write("partial"); error("disk failure") }
            fail("Expected failure")
        } catch (_: IllegalStateException) { }
        assertEquals("previous", old.readText())
        assertEquals(listOf(old), folder.root.listFiles()!!.toList())
    }
    @Test fun `cleanup retains recent shares and removes files older than seven days`() {
        val now = System.currentTimeMillis()
        val old = File(folder.root, "old.csv").apply { writeText("old"); setLastModified(now - 8L*86_400_000) }
        val recent = File(folder.root, "recent.csv").apply { writeText("recent") }
        ExportFiles.write(folder.root, "json", now) { it.write("{}") }
        assertFalse(old.exists())
        assertTrue(recent.exists())
    }
}
