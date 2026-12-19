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
    // Summarize the lint report as an annotation (report itself is not uploaded).
    try {
        val report = file("app/build/reports/lint-results-debug.xml")
        if (report.exists()) {
            val text = report.readText()
            val errors = Regex("severity=\"(Error|Fatal)\"").findAll(text).count()
            val warnings = Regex("severity=\"Warning\"").findAll(text).count()
            val ids = Regex("id=\"([^\"]+)\"[^>]*severity=\"(Error|Fatal)\"")
                .findAll(text).map { it.groupValues[1] }.distinct().take(20)
                .joinToString(",")
            println("::notice title=Lint summary::errors=$errors warnings=$warnings errorIds=$ids")
        } else {
            println("::notice title=Lint summary::no lint report found")
        }
    } catch (e: Exception) {
        println("::notice title=Lint summary::failed to read lint report: ${e.message}")
    }
}
