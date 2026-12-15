package io.github.mooncam.app

/** The shutter and the camera controls must agree about what leaves the device. */
internal data class CaptureFlow private constructor(
    val kind: Kind,
    val film: LocalFilmRecipe? = null,
    val autoProvider: ImageProvider? = null,
) {
    enum class Kind(val heading: String, val noUpload: Boolean) {
        ULTRA("200 MP 原片", true),
        LOCAL("本地滤镜", true),
        ORIGINAL("仅拍照", true),
        MANUAL("选片后冲洗", false),
        AUTO("拍完自动冲洗", false),
        LIMIT("达到旧限额", true),
    }

    val aiCaption: String
        get() = when (kind) {
            Kind.AUTO -> "AI 自动"
            Kind.ULTRA, Kind.LOCAL -> "AI 冲洗 · 暂停"
            else -> "AI 冲洗"
        }

    companion object {
        fun resolve(ultra: Boolean, film: LocalFilmRecipe?, provider: () -> ImageProvider?,
                    auto: () -> Boolean, canReserve: (ImageProvider) -> Boolean): CaptureFlow {
            if (ultra) return CaptureFlow(Kind.ULTRA)
            if (film != null) return CaptureFlow(Kind.LOCAL, film = film)
            val service = provider() ?: return CaptureFlow(Kind.ORIGINAL)
            if (!auto()) return CaptureFlow(Kind.MANUAL)
            return if (canReserve(service)) CaptureFlow(Kind.AUTO, autoProvider = service)
            else CaptureFlow(Kind.LIMIT)
        }
    }
}
