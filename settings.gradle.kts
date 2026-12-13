pluginManagement {
    repositories {
        mavenLocal()
        gradlePluginPortal()
        maven {
            url = uri("https://maven.scijava.org/content/repositories/releases")
        }
    }
}

//Specify which version of QuPath the extension is targeting here
qupath {
    version = "0.7.0"
}

// Apply QuPath Gradle settings plugin to handle configuration
plugins {
    id("io.github.qupath.qupath-extension-settings") version "0.2.1"
}
// Fixed, so the published test-fixtures capability (qupath-extension-qpsc-test-fixtures) does not
// take the name of whatever folder the repo was cloned into.
rootProject.name = "qupath-extension-qpsc"
