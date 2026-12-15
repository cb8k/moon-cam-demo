package io.github.mooncam.app

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Stores verified ZIPs in private storage without extracting archive paths. */
internal class MoonDirectorStaticPackStore(private val directory: File) {
    internal class Preview internal constructor(val pack: MoonDirectorTemplatePack.Pack, internal val zip: ByteArray)
    enum class Result { INSTALLED, EXISTS, FULL, PHOTOS_UNSUPPORTED }

    fun install(preview: Preview,
                probe: ((MoonDirectorTemplatePack.Asset) -> MoonPackPhotoInfo?)? = null): Result = synchronized(INSTALL_LOCK) {
        val pack = MoonDirectorTemplatePack.inspect(preview.zip.inputStream())
        if (pack.assets.isNotEmpty() && (probe == null || !MoonPackPhotoRules.canInstall(pack, probe)))
            return@synchronized Result.PHOTOS_UNSUPPORTED
        val target = File(directory, "${pack.packId}.zip")
        if (target.exists()) return@synchronized Result.EXISTS
        val old = listPacks()
        if (old.size >= 4 || old.sumOf { it.templates.size } + pack.templates.size > 40 ||
            old.sumOf { p -> p.templates.count { it.reference != null } } + pack.templates.count { it.reference != null } > 16) return@synchronized Result.FULL
        check(directory.isDirectory || directory.mkdirs())
        val temp = File.createTempFile(".incoming-", ".tmp", directory)
        try {
            FileOutputStream(temp).use { it.write(preview.zip); it.fd.sync() }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temp.delete()
        }
        Result.INSTALLED
    }

    @Synchronized fun listPacks(): List<MoonDirectorTemplatePack.Pack> =
        directory.listFiles().orEmpty().asSequence()
            .filter { it.isFile && SAFE_NAME.matches(it.name) && it.length() in 1..MAX_ZIP.toLong() }
            .sortedBy { it.name }.take(4)
            .mapNotNull { f ->
                runCatching { f.inputStream().use(MoonDirectorTemplatePack::inspect) }.getOrNull()
                    ?.takeIf { "${it.packId}.zip" == f.name }
            }.toList()

    fun guides(): List<MoonDirectorTemplate> = listPacks().flatMap { pack ->
        pack.templates.map { entry ->
            val ratio = MoonPackPhotoRules.aspect(entry.aspect)
            MoonDirectorTemplate(
                id = "pack:${pack.packId}:${entry.id}", title = entry.title,
                category = "自定义", hint = entry.hint, guides = entry.guides,
                rule = entry.rule.orEmpty(), keywords = entry.tags, referenceAspect = ratio, usesPackPhoto = entry.reference != null,
            )
        }
    }.take(40)

    fun reference(id: String): MoonDirectorTemplatePack.Asset? {
        val parts = id.split(':',limit = 3)
        if (parts.size != 3 || parts[0] != "pack" || !SAFE_NAME.matches("${parts[1]}.zip")) return null
        val f = File(directory, "${parts[1]}.zip")
        if (!f.isFile || f.length() !in 1..MAX_ZIP.toLong()) return null
        val pack = runCatching { f.inputStream().use(MoonDirectorTemplatePack::inspect) }.getOrNull() ?: return null
        if (pack.packId != parts[1]) return null
        val path = pack.templates.firstOrNull { it.id == parts[2] }?.reference ?: return null
        return pack.assets[path]
    }

    companion object {
        private val INSTALL_LOCK = Any()
        private const val MAX_ZIP = 8 * 1024 * 1024
        private val SAFE_NAME = Regex("[a-z0-9][a-z0-9_-]{0,61}\\.zip")

        fun inspect(input: InputStream): Preview {
            val bytes = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                require(n != 0 && bytes.size() + n <= MAX_ZIP) { "Compressed pack size limit" }
                bytes.write(buf, 0, n)
            }
            val zip = bytes.toByteArray()
            return Preview(MoonDirectorTemplatePack.inspect(zip.inputStream()), zip)
        }
    }
}
