description = "An example program"

plugins { application }

dependencies {
    implementation(project(":sdk"))
    annotationProcessor(project(":processor"))

    testImplementation(project(":testing"))
}

application {
    mainClass = "io.orcher.examples.Orders"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

tasks.test {
    useJUnitPlatform()
    // The Java to test on, when it is not the one that runs Gradle.
    providers.environmentVariable("ORCHER_TEST_JAVA").orNull?.let { executable = it }
}
