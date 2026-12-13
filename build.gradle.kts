plugins {
    // Support writing the extension in Groovy (remove this if you don't want to)
    groovy
    // To optionally create a shadow/fat jar that bundle up any non-core dependencies
    id("com.gradleup.shadow") version "8.3.5"
    // QuPath Gradle extension convention plugin
    id("qupath-conventions")
    // Code formatting (like Black for Python)
    id("com.diffplug.spotless") version "7.0.2"
    // Static bug detection
    id("com.github.spotbugs") version "6.5.4"
    // Publish to local Maven for dependent extensions (e.g., qupath-extension-ppm)
    id("maven-publish")
    // Render-test support (StyleAudit, FxSupport, PaletteForTests) shared with dependent
    // extensions' tests: testImplementation(testFixtures("io.github.uw-loci:qupath-extension-qpsc:<v>"))
    `java-test-fixtures`
}

// Configure your extension here
qupathExtension {
    name = "qupath-extension-qpsc"
    group = "io.github.uw-loci"
    version = "0.14.0"
    description = "A QuPath extension to allow interaction with a microscope through PycroManager and MicroManager."
    automaticModule = "io.github.uw-loci.extension.qpsc"
}

// Publish to local Maven so dependent extensions (e.g., qupath-extension-ppm) can compile against QPSC
publishing {
    publications {
        create<MavenPublication>("maven") {
            groupId = "io.github.uw-loci"
            artifactId = "qupath-extension-qpsc"
            version = "0.14.0"
            from(components["java"])
        }
    }
}

allprojects {
    repositories {
        // tiles-to-pyramid is ONLY available from local Maven (publishToMavenLocal).
        // It is not hosted on any remote repository.
        mavenLocal()
        mavenCentral()
        // SciJava repository - mirrors many OME/Bio-Formats artifacts
        maven {
            name = "SciJava"
            url = uri("https://maven.scijava.org/content/repositories/releases")
            content {
                excludeGroup("io.github.uw-loci")
            }
        }
        // Alternative OME repository URL
        maven {
            name = "OME-Artifacts"
            url = uri("https://artifacts.openmicroscopy.org/artifactory/maven/")
            content {
                excludeGroup("io.github.uw-loci")
            }
        }
        // Original OME repository (may be unreliable)
        maven {
            name = "OME"
            url = uri("https://repo.openmicroscopy.org/artifactory/ome-releases")
            content {
                excludeGroup("io.github.uw-loci")
            }
        }
    }
}
val javafxVersion = "17.0.2"
// TODO: Define your dependencies here
// One place for the tiles-to-pyramid version: the provided dependency, the test classpath, and --
// by hand -- the `ref:` tag in .github/workflows/ci.yml and release.yml must all agree.
val tilesToPyramid = "io.github.uw-loci:qupath-extension-tiles-to-pyramid:0.7.1"

dependencies {

    // Main dependencies for most QuPath extensions
    shadow(libs.bundles.qupath)
    // QuPath ships this at runtime but does not export it; used to watch for in-session updates
    shadow(libs.extensionmanager)
    shadow(libs.bundles.logging)
    shadow(libs.qupath.fxtras)
    // Ionicons font icons for the modality cue and the shared UI kit (ui/style); provided by QuPath.
    shadow(libs.bundles.ikonli)

    // QuPath's log-viewer API (provided at runtime by QuPath) -- lets the bug
    // reporter capture the live log in memory when file logging is disabled.
    shadow("io.github.qupath:logviewer-api:0.2.0")
    //shadow(libs.slf4j)
    shadow(libs.snakeyaml)
    shadow(libs.gson)

    // tiles-to-pyramid is a SEPARATE extension, deliberately NOT bundled into our
    // shadow JAR. Like the other shadow(...) entries (qupath core, gson, snakeyaml),
    // it is "provided": present at compile time and expected to be installed
    // alongside QPSC at runtime (via the QPSC extension catalog). QPSC loads and runs
    // without it -- analysis, utilities and the offline placeholder all work -- but
    // stitching tiles into a final image needs it (QPSC warns at startup if absent).
    // Do NOT switch this to implementation()/api(): bundling would add ~170 MB and
    // risk duplicate-class conflicts when the standalone extension is also installed.
    // 0.6.0 adds the RegistrationMode API that StitchingHelper drives to correct tile positions
    // against image content. QPSC only sets the mode; the algorithm lives in tiles-to-pyramid so it
    // is usable outside QPSC too. 0.7.0 adds RegistrationReference and solveRegistration, which the
    // channel "Align" choice uses (ChannelRegistrationSupport; older jars fall back, see there).
    shadow(tilesToPyramid)
    // CompileOnly - QuPath provides bioformats at runtime, we just compile against it
    // This avoids trying to resolve OME transitive dependencies during build
    compileOnly("io.github.qupath:qupath-extension-bioformats:0.7.0")
    // LiveViewerWindow.showAcquiredTile uses loci.formats.gui.BufferedImageReader
    // to read 16-bit mono OME-TIFFs that ImageIO can't handle. BufferedImageReader
    // lives in formats-bsd, which is a transitive runtime dep of the BioFormats
    // extension above but not present on the compile classpath. Pull it in as
    // compileOnly so the compiler sees the symbol; at runtime QuPath's bioformats
    // extension supplies it.
    compileOnly("ome:formats-bsd:8.2.0")
    compileOnly("ome:formats-api:8.2.0")
    // If you aren't using Groovy, this can be removed
    shadow(libs.bundles.groovy)

    // For testing
    testImplementation(libs.bundles.qupath)
    testImplementation("io.github.qupath:logviewer-api:0.2.0")
    testImplementation("io.github.qupath:qupath-app:0.7.0")
    // snakeyaml is shadow(provided) for main; tests that parse YAML directly
    // (e.g. ConfigYamlEditorAppendTest) need it on the test compile classpath.
    testImplementation(libs.snakeyaml)
    //testImplementation(libs.junit)
    // Tests that exercise the stitch record and registration wiring need the real classes.
    testImplementation(tilesToPyramid)
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.13.4")
    testImplementation("org.assertj:assertj-core:3.24.2")
    testImplementation(libs.bundles.logging)
    testImplementation(libs.qupath.fxtras)
    testImplementation(libs.bundles.ikonli)
    testImplementation("org.openjfx:javafx-base:$javafxVersion")
    testImplementation("org.openjfx:javafx-graphics:$javafxVersion")
    testImplementation("org.openjfx:javafx-controls:$javafxVersion")
    testImplementation("org.mockito:mockito-core:5.21.0")
    // Bioformats is compileOnly for main (QuPath provides it at runtime, and pulling the OME
    // transitives into the build was worth avoiding). Tests that touch the stitching gate load
    // OMEPyramidWriter$CompressionType through the compression preference, so they need it on the
    // test runtime classpath specifically -- testRuntimeOnly keeps it out of test compilation and
    // out of the shipped jar.
    testRuntimeOnly("io.github.qupath:qupath-extension-bioformats:0.7.0")
    testImplementation("org.mockito:mockito-junit-jupiter:5.21.0")

    // Test fixtures (src/testFixtures): the window render audit and its JavaFX plumbing.
    testFixturesImplementation(libs.bundles.qupath)
    testFixturesImplementation(libs.bundles.ikonli)
    testFixturesImplementation("org.junit.jupiter:junit-jupiter-api:5.13.4")
    testFixturesImplementation("org.openjfx:javafx-base:$javafxVersion")
    testFixturesImplementation("org.openjfx:javafx-graphics:$javafxVersion")
    testFixturesImplementation("org.openjfx:javafx-controls:$javafxVersion")
}

//TODO remove before release
//For troubleshooting deprecation warnings,
tasks.withType<JavaCompile> {
    // Emit Java 21 bytecode (class 65) so the jar loads on QuPath 0.7's Java 21 runtime.
    options.release.set(21)
    options.compilerArgs.add("-Xlint:deprecation")
    options.compilerArgs.add("-Xlint:unchecked")
}

// QuPath 0.7.0's maven artifacts are published as requiring JVM 25 (org.gradle.jvm.version=25),
// even though the QuPath app runs on Java 21. options.release=21 makes Gradle resolve a
// JVM-21-compatible classpath, which then rejects those JVM-25 artifacts on a clean build. Force
// the resolvable classpaths to request JVM 25 so the deps resolve; the bytecode target (21) is
// unaffected, so the jar still loads on Java 21. (Upstream QuPath metadata bug; remove if fixed.)
configurations.configureEach {
    if (isCanBeResolved) {
        attributes {
            attribute(org.gradle.api.attributes.java.TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
        }
    }
}
tasks.test {
    useJUnitPlatform()
    // Show a failed assertion's message in the build log: the render audits put every finding
    // there, and CI keeps no test reports.
    testLogging {
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
    // Tests read and write QuPath preferences (the acquisition dialog render test sets the
    // microscope config); keep them out of the preferences of the QuPath used by hand.
    systemProperty("java.util.prefs.userRoot", layout.buildDirectory.dir("test-prefs").get().asFile.absolutePath)
    // Move JavaFX JARs from classpath to module path so --add-modules can find them.
    // Temurin JDK (used in CI) does not bundle JavaFX, so the modules are only available
    // as dependency JARs which Gradle places on the classpath by default.
    doFirst {
        val cp = classpath.files
        val fxJars = cp.filter { it.name.startsWith("javafx-") }
        if (fxJars.isNotEmpty()) {
            classpath = files(cp - fxJars)
            jvmArgs(
                "--module-path", fxJars.joinToString(File.pathSeparator),
                "--add-modules", "javafx.base,javafx.graphics,javafx.controls",
                "--add-opens", "javafx.graphics/javafx.stage=ALL-UNNAMED"
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Spotless -- auto-formatting
// ---------------------------------------------------------------------------
spotless {
    java {
        target("src/**/*.java")
        palantirJavaFormat("2.90.0")
        trimTrailingWhitespace()
        endWithNewline()
    }
}

// ---------------------------------------------------------------------------
// ASCII-only enforcement (CLAUDE.md policy: no chars > 0x7F in Java sources).
// Prevents the recurring Windows cp1252 encoding failures.
// Runs as part of "check" so it gates the build just like spotlessCheck.
// ---------------------------------------------------------------------------
tasks.register("checkAsciiOnly") {
    description = "Fails if any Java source file contains non-ASCII characters (> 0x7F)"
    group = "verification"
    val srcDirs = fileTree("src") { include("**/*.java") }
    inputs.files(srcDirs)
    doLast {
        val violations = mutableListOf<String>()
        srcDirs.forEach { file ->
            file.readText().lines().forEachIndexed { idx, line ->
                line.forEachIndexed { col, ch ->
                    if (ch.code > 0x7F) {
                        violations.add(
                            "${file.relativeTo(projectDir)}:${idx + 1}:${col + 1}  " +
                            "'$ch' (U+${"%04X".format(ch.code)})"
                        )
                    }
                }
            }
        }
        if (violations.isNotEmpty()) {
            throw GradleException(
                "Non-ASCII characters found (will break on Windows cp1252):\n" +
                violations.joinToString("\n")
            )
        }
        logger.lifecycle("checkAsciiOnly: all Java sources are ASCII-clean")
    }
}
tasks.named("check") { dependsOn("checkAsciiOnly") }

// ---------------------------------------------------------------------------
// SpotBugs -- static bug detection
// ---------------------------------------------------------------------------
spotbugs {
    effort.set(com.github.spotbugs.snom.Effort.MAX)
    reportLevel.set(com.github.spotbugs.snom.Confidence.HIGH)
    excludeFilter.set(file("config/spotbugs/exclude.xml"))
}

tasks.withType<com.github.spotbugs.snom.SpotBugsTask>().configureEach {
    reports.create("html") { required.set(true) }
}