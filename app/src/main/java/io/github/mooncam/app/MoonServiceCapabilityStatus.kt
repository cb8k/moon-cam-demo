package io.github.mooncam.app

/** Evidence belongs to an individual capability, never inferred from another one. */
internal data class MoonServiceCapabilityStatus(
    val connection: Status,
    val vision: Status,
    val imageEdit: Status,
) {
    enum class Status {
        NOT_APPLICABLE, NOT_INTEGRATED, NOT_CONFIGURED, MISSING_WORKSPACE,
        CONNECTION_UNTESTED, OUTPUT_UNVERIFIED, CURRENT_CONFIG_SUCCEEDED, PAST_CONFIG_SUCCEEDED,
    }

    companion object {
        const val RECIPE_VISION_MODEL = "gpt-4.1-mini"

        fun assess(
            isLocal: Boolean, hasEditIntegration: Boolean, hasVisionIntegration: Boolean,
            hasKey: Boolean, missingWorkspace: Boolean,
            verifiedVision: Boolean, verifiedImageEdit: Boolean, historicalImageEdit: Boolean,
        ): MoonServiceCapabilityStatus {
            val gate = when {
                isLocal -> Status.NOT_APPLICABLE
                !hasEditIntegration -> Status.NOT_INTEGRATED
                !hasKey -> Status.NOT_CONFIGURED
                missingWorkspace -> Status.MISSING_WORKSPACE
                else -> null
            }
            return MoonServiceCapabilityStatus(
                connection = gate ?: Status.CONNECTION_UNTESTED,
                vision = when {
                    isLocal -> Status.NOT_APPLICABLE
                    !hasVisionIntegration -> Status.NOT_INTEGRATED
                    gate != null -> gate
                    verifiedVision -> Status.CURRENT_CONFIG_SUCCEEDED
                    else -> Status.OUTPUT_UNVERIFIED
                },
                imageEdit = gate ?: when {
                    verifiedImageEdit -> Status.CURRENT_CONFIG_SUCCEEDED
                    historicalImageEdit -> Status.PAST_CONFIG_SUCCEEDED
                    else -> Status.OUTPUT_UNVERIFIED
                },
            )
        }
    }
}
