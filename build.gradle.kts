plugins {
    id("com.android.application") version "9.4.0" apply false
}

// Surface build failures as GitHub Actions annotations so the root cause
// is visible via the check-runs API without opening the full log.
gradle.buildFinished {
    failure?.let { f ->
        val msg = generateSequence(f) { it.cause }
            .mapNotNull { it.message }
            .distinct()
            .joinToString(" | ")
            .take(3000)
            .replace("%", "%25").replace("\n", "%0A").replace("\r", "")
        println("::error title=Gradle build failed::$msg")
    }
}
