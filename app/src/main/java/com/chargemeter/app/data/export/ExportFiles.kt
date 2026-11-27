package com.chargemeter.app.data.export

import java.io.File
import java.io.Writer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** Complete files get unique names; failed writes never replace a file already being shared. */
internal object ExportFiles {
    private const val RETENTION_MS = 7L * 24 * 60 * 60 * 1000

    fun write(directory: File, extension: String, now: Long = System.currentTimeMillis(),
              writeBody: (Writer) -> Unit): File {
        require(extension == "csv" || extension == "json")
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create export directory" }
        val name = "chargemeter-export-$now-${UUID.randomUUID()}.$extension"
        val target = File(directory, name)
        val temporary = File(directory, ".$name.tmp")
        try {
            temporary.bufferedWriter().use(writeBody)
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temporary.delete()
        }
        // Cleanup only after a successful export, preserving recent share targets.
        directory.listFiles()?.filter {
            it != target && it.isFile && now - it.lastModified() > RETENTION_MS
        }?.forEach { it.delete() }
        return target
    }
}
