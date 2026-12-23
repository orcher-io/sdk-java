description = "Runs the scenarios that every ORCHER SDK shares against an engine"

plugins { application }

dependencies {
    implementation(project(":sdk"))
    annotationProcessor(project(":processor"))
}

application {
    mainClass = "io.orcher.contract.Contract"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

tasks.named<JavaExec>("run") {
    // The Java to run on, when it is not the one that runs Gradle.
    providers.environmentVariable("ORCHER_TEST_JAVA").orNull?.let { setExecutable(it) }
}
