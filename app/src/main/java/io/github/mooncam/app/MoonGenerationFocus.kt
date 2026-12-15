package io.github.mooncam.app

/** Follow a completed edit only if the viewer is still on the job or precisely its input. */
internal object MoonGenerationFocus {
    fun followsCompletion(
        visible: Boolean,
        completed: Boolean,
        jobId: String?,
        resultInput: String?,
        shownJobId: String?,
        shownPhoto: String?
    ): Boolean = visible && completed && (
        (jobId != null && jobId == shownJobId) ||
            (resultInput != null && resultInput == shownPhoto)
        )
}
