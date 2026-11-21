plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Live tests hit YouTube; they only run with `./gradlew :innertube:test -Dplak.live=true`.
// Add `-Dplak.hl=tr -Dplak.gl=TR` to run them in another language and region.
val liveTests: Provider<String> = providers.systemProperty("plak.live").orElse("false")
val liveHl: Provider<String> = providers.systemProperty("plak.hl").orElse("en")
val liveGl: Provider<String> = providers.systemProperty("plak.gl").orElse("US")

tasks.test {
    val live = liveTests.get().toBoolean()
    systemProperty("plak.live", live.toString())
    systemProperty("plak.hl", liveHl.get())
    systemProperty("plak.gl", liveGl.get())
    // A live run must always execute against the network, never come from cache.
    if (live) {
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }
    }
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = live
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
