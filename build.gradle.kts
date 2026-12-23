plugins {
    id("com.diffplug.spotless") version "8.12.0" apply false
}

subprojects {
    group = "io.orcher"
    version = "0.0.0"

    apply(plugin = "java-library")
    apply(plugin = "com.diffplug.spotless")

    repositories { mavenCentral() }

    dependencies {
        "testImplementation"(platform("org.junit:junit-bom:6.1.3"))
        "testImplementation"("org.junit.jupiter:junit-jupiter")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    tasks.withType<JavaCompile>().configureEach {
        // The oldest Java the SDK runs on, whichever one builds it.
        options.release = 21
        options.encoding = "UTF-8"
        // "processing" warns of every annotation that no processor takes.
        options.compilerArgs.addAll(listOf("-Xlint:all,-processing", "-Werror"))
    }

    configure<com.diffplug.gradle.spotless.SpotlessExtension> {
        java { googleJavaFormat("1.35.0").aosp() }
    }
}
