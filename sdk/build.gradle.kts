description = "The ORCHER SDK for Java"

base { archivesName = "orcher-sdk" }

dependencies {
    // Its JsonMapper is part of the API: a worker or a client can be given one.
    val jackson = "tools.jackson.core:jackson-databind:3.3.1"
    api(jackson)
    "publishedLibraries"(jackson)
    "bundled"(project(":proto"))
    implementation(project(":proto"))

    testImplementation(project(":proto"))
    testAnnotationProcessor(project(":processor"))
}

// The library the tests load. testlib/ builds one for this machine.
val testLibrary =
    providers.environmentVariable("ORCHER_TEST_LIBRARY").orElse(
        rootProject.layout.projectDirectory
            .file("testlib/target/release/" + System.mapLibraryName("orcher_core"))
            .asFile.path,
    )

tasks.test {
    useJUnitPlatform()
    systemProperty("orcher.test.library", testLibrary.get())
    systemProperty("orcher.test.soakSeconds", providers.gradleProperty("soakSeconds").getOrElse("2"))
    inputs.file(testLibrary)
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    // The Java to test on, when it is not the one that runs Gradle.
    providers.environmentVariable("ORCHER_TEST_JAVA").orNull?.let { executable = it }
    // The engine tests load the real library, and a JVM holds one.
    if (providers.environmentVariable("ORCHER_TEST_SERVER").isPresent) forkEvery = 1
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = true
    }
}
