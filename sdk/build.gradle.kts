description = "The ORCHER SDK for Java"

base { archivesName = "orcher-sdk" }

dependencies {
    // Its JsonMapper is part of the API: a worker or a client can be given one.
    val jackson = "tools.jackson.core:jackson-databind:3.3.1"
    api(jackson)
    "publishedLibraries"(jackson)
    "bundled"(project(":proto"))
    // The core library, for every platform. A program can leave out what it
    // doesn't run on.
    val platforms: Map<String, String> by rootProject.extra
    val coreVersion = providers.gradleProperty("coreVersion").get()
    for (platform in platforms.keys) "publishedRuntime"("io.orcher:orcher-native-$platform:$coreVersion")
    implementation(project(":proto"))

    testImplementation(project(":proto"))
    testAnnotationProcessor(project(":processor"))
}

// Workers tell the engine this version.
tasks.processResources {
    val version = project.version.toString()
    inputs.property("version", version)
    filesMatching("io/orcher/version.txt") { expand("version" to version) }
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
    systemProperty("orcher.test.version", project.version)
    systemProperty("orcher.test.library", testLibrary.get())
    systemProperty("orcher.test.soakSeconds", providers.gradleProperty("soakSeconds").getOrElse("2"))
    inputs.file(testLibrary)
    // What else the tests run on, so that a change of it runs them again.
    for (name in listOf("ORCHER_TEST_JAVA", "ORCHER_TEST_SERVER")) {
        inputs.property(name, providers.environmentVariable(name)).optional(true)
    }
    for (name in listOf("ORCHER_CORE_LIBRARY", "ORCHER_VERIFY")) {
        inputs.files(providers.environmentVariable(name).map { listOf(it) }.orElse(listOf()))
    }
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
