package io.github.mooncam.app

/** Only expose exact, route-confirmed requests; do not imply a fallback records at the requested rate. */
internal object VideoLowRatePolicy {
    private val availableRates = listOf(30, 60, 15, 20)
    const val storedStandard = "标准"

    fun fixedRates(reportsFixed: (Int) -> Boolean, supportsConfig: (Int) -> Boolean) =
        availableRates.filter { reportsFixed(it) && supportsConfig(it) }

    fun needsReselection(requestedQuality: String?, requestedRate: Int?, actualIsStandard: Boolean, actualRate: Int?): Boolean =
        ((requestedRate == 15 || requestedRate == 20) && actualRate != requestedRate) ||
            (requestedQuality == storedStandard && !actualIsStandard)

    fun displayQuality(stored: String) = if (stored == storedStandard) "标清" else stored
}
