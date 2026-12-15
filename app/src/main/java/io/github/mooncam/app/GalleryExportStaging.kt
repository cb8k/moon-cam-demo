package io.github.mooncam.app

import java.io.File

internal object GalleryExportStaging {
    fun <T> withCopy(cache: File, source: File, action: (File) -> T): T {
        val folder = File(cache, "exports")
        check(folder.isDirectory || folder.mkdirs() || folder.isDirectory) { "Unable to prepare export folder" }
        val staged = File.createTempFile("moon-edit-", ".jpg", folder)
        try {
            val copied = source.inputStream().use { input ->
                staged.outputStream().use { output -> input.copyTo(output) }
            }
            check(copied > 0) { "Edited photo has no data" }
            return action(staged)
        } finally {
            staged.delete()
        }
    }
}
