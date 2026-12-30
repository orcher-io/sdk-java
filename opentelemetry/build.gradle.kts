description = "Traces and measures what an ORCHER worker runs, with OpenTelemetry"

base { archivesName = "orcher-opentelemetry" }

dependencies {
    // An old one, because Gradle takes the newest that anything asks for: a program
    // whose other OpenTelemetry libraries are older would get ones that don't fit.
    val opentelemetry = "1.50.0"
    api(project(":sdk"))
    api("io.opentelemetry:opentelemetry-api:$opentelemetry")
    // Only for RunIdGenerator, which is for a program that has it.
    compileOnly("io.opentelemetry:opentelemetry-sdk-trace:$opentelemetry")

    testImplementation("io.opentelemetry:opentelemetry-sdk-testing:$opentelemetry")
    testAnnotationProcessor(project(":processor"))
}

tasks.test {
    useJUnitPlatform()
    // What else the tests run on, so that a change of it runs them again.
    for (name in listOf("ORCHER_TEST_JAVA", "ORCHER_TEST_SERVER")) {
        inputs.property(name, providers.environmentVariable(name)).optional(true)
    }
    inputs.files(providers.environmentVariable("ORCHER_CORE_LIBRARY").map { listOf(it) }.orElse(listOf()))
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    // The Java to test on, when it is not the one that runs Gradle.
    providers.environmentVariable("ORCHER_TEST_JAVA").orNull?.let { executable = it }
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
