package io.github.mooncam.app

internal data class MoonPackPhotoInfo(val width: Int, val height: Int, val mime: String,
                                     val animated: Boolean, val normalOrientation: Boolean)

internal object MoonPackPhotoRules {
    fun aspect(label: String?): Float? = label?.split(':')?.let { parts ->
        val w = parts.getOrNull(0)?.toFloatOrNull()
        val h = parts.getOrNull(1)?.toFloatOrNull()
        if (parts.size == 2 && w != null && h != null && w.isFinite() && h.isFinite() && w > 0 && h > 0) w / h
        else null
    }

    fun accepted(path: String, info: MoonPackPhotoInfo): Boolean {
        val mime = when (path.substringAfterLast('.')) {
            "jpg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            else -> return false
        }
        return info.mime == mime && info.width in 64..2048 && info.height in 64..2048 &&
            info.width.toLong() * info.height <= 2_097_152L && !info.animated && info.normalOrientation
    }

    fun sameAspect(label: String?, info: MoonPackPhotoInfo): Boolean {
        if (info.width <= 0 || info.height <= 0) return false
        val declared = aspect(label) ?: return label == null || label == "full"
        val measured = info.width.toFloat() / info.height
        return kotlin.math.abs(measured / declared - 1f) <= .015f
    }

    fun canInstall(pack: MoonDirectorTemplatePack.Pack, probe: (MoonDirectorTemplatePack.Asset) -> MoonPackPhotoInfo?): Boolean {
        if (pack.assets.size > 8) return false
        val decoded = pack.assets.mapValues { (path, asset) ->
            probe(asset)?.takeIf { accepted(path, it) } ?: return false
        }
        return pack.templates.all { template ->
            template.reference?.let { path -> decoded[path]?.let { sameAspect(template.aspect, it) } == true } ?: true
        }
    }
}
