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

// New recipes are separate requests; an existing active job or an ambiguous
// old recipe still blocks repeats. Only the recovery menu can retry that job.
internal fun blocksPhotoDevelopRequest(
    paused: Boolean,
    previousPresetId: String?,
    requestedPresetId: String?,
    previousRecipe: String?,
    requestedRecipe: String,
    isTextEdit: Boolean
): Boolean {
    if (!paused || isTextEdit) return true
    if (!previousPresetId.isNullOrBlank() && !requestedPresetId.isNullOrBlank()) {
        return previousPresetId == requestedPresetId || previousRecipe == requestedRecipe
    }
    return previousRecipe.isNullOrBlank() || previousRecipe == requestedRecipe
}
