description = "Checks and registers the workflows and tasks of a program that uses the ORCHER SDK"

base { archivesName = "orcher-processor" }

dependencies { testImplementation(project(":sdk")) }

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
