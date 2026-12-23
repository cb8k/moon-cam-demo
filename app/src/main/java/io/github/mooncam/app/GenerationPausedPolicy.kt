package io.github.mooncam.app

/** Persisted opt-in evidence. Older or unknown values never imply an unsent request. */
enum class GenerationPauseEvidence { NOT_SENT, SEND_UNCERTAIN, OUTPUT_MISSING }

internal enum class GenerationPausedAction { RETRY_LOCAL_SAVE, RETRY_UNSENT, REVIEW_CHARGES, OUTPUT_MISSING }

internal fun decodeGenerationPauseEvidence(value: String): GenerationPauseEvidence? =
    GenerationPauseEvidence.entries.firstOrNull { it.name == value }

internal fun generationPausedAction(hasLocalSaveWork: Boolean, evidence: GenerationPauseEvidence?): GenerationPausedAction =
    when {
        evidence == GenerationPauseEvidence.OUTPUT_MISSING -> GenerationPausedAction.OUTPUT_MISSING
        hasLocalSaveWork -> GenerationPausedAction.RETRY_LOCAL_SAVE
        evidence == GenerationPauseEvidence.NOT_SENT -> GenerationPausedAction.RETRY_UNSENT
        else -> GenerationPausedAction.REVIEW_CHARGES
    }

// New recipes are separate requests and queue behind an active job; only a
// repeat of the same recipe (or an ambiguous old recipe) blocks. Only the
// recovery menu can retry a paused job.
internal fun blocksPhotoDevelopRequest(
    paused: Boolean,
    previousPresetId: String?,
    requestedPresetId: String?,
    previousRecipe: String?,
    requestedRecipe: String,
    isTextEdit: Boolean
): Boolean {
    if (!previousPresetId.isNullOrBlank() && !requestedPresetId.isNullOrBlank()) {
        return previousPresetId == requestedPresetId || previousRecipe == requestedRecipe
    }
    // Ambiguous old recipe: a paused job may already have been charged, so it
    // still blocks; an active job with no recipe identity cannot be a repeat
    // of a named request, so the new order queues behind it.
    if (previousRecipe.isNullOrBlank()) return paused
    return previousRecipe == requestedRecipe
}
