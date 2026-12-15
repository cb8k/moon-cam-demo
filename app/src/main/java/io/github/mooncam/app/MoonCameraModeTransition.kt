package io.github.mooncam.app

/** Mode changes only rebuild the camera graph when a use case changes. */
internal data class MoonCameraModeTransition(
    val rebind: Boolean,
    val clearDirectorBeforeRebind: Boolean,
) {
    companion object {
        fun resolve(from: Int, to: Int, directorEnabled: Boolean): MoonCameraModeTransition {
            require(from in -1..1 && to in -1..1)
            val analyzerWasActive = directorEnabled && from == 0
            val analyzerWillBeActive = directorEnabled && to == 0
            val recorderChanged = (from == -1) != (to == -1)
            return MoonCameraModeTransition(
                rebind = recorderChanged || analyzerWasActive != analyzerWillBeActive,
                clearDirectorBeforeRebind = analyzerWasActive && !analyzerWillBeActive,
            )
        }
    }
}
