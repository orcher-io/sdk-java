description = "Tests ORCHER workflows, tasks and actors in memory"

base { archivesName = "orcher-testing" }

dependencies {
    api(project(":sdk"))
    "publishedLibraries"(project(":sdk"))
    implementation(project(":proto"))

    testAnnotationProcessor(project(":processor"))
}

tasks.test {
    useJUnitPlatform()
    // The Java to test on, when it is not the one that runs Gradle.
    providers.environmentVariable("ORCHER_TEST_JAVA").orNull?.let { executable = it }
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
