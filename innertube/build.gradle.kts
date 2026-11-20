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
val liveTests: Provider<String> = providers.systemProperty("plak.live").orElse("false")

tasks.test {
    val live = liveTests.get().toBoolean()
    systemProperty("plak.live", live.toString())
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
