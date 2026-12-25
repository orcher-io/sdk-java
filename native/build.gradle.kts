description = "The ORCHER core library for one platform, which the ORCHER SDK for Java loads"

// The library's own version, not the SDK's: most SDK releases hold no new
// library, and scripts/publish.sh then leaves these packages out.
version = providers.gradleProperty("coreVersion").get()

val platforms: Map<String, String> by rootProject.extra

// scripts/native.sh puts each platform's library here.
val libraries = rootProject.layout.buildDirectory.dir("native")

// Maven Central asks for both. The library's source is in orcher-io/sdk-core.
val note by tasks.registering(WriteProperties::class) {
    destinationFile = layout.buildDirectory.file("note/source.properties")
    property("source", "https://github.com/orcher-io/sdk-core")
}

publishing {
    for ((platform, file) in platforms) {
        val jar =
            tasks.register<Jar>("jar-$platform") {
                archiveBaseName = "orcher-native-$platform"
                val library = libraries.map { it.dir(platform).file(file) }
                from(library) { into("io/orcher/native/$platform") }
                from(rootProject.file("LICENSE")) { into("META-INF") }
                // Java can't make a module name of the file's: "native" is a keyword.
                val module = "io.orcher.core." + platform.replace('-', '.')
                manifest { attributes("Automatic-Module-Name" to module) }
                doFirst {
                    check(library.get().asFile.isFile) { "${library.get()} is missing: run scripts/native.sh" }
                }
            }
        publications.create<MavenPublication>(platform) {
            artifactId = "orcher-native-$platform"
            artifact(jar)
            for (kind in listOf("sources", "javadoc")) {
                artifact(
                    tasks.register<Jar>("$kind-$platform") {
                        archiveBaseName = "orcher-native-$platform"
                        archiveClassifier = kind
                        from(note)
                    },
                )
            }
        }
    }
}
