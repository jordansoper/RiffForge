import java.time.Duration
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.desktop)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// The app itself is the Android one's sources. Only its folder "android" is replaced, by src/main/kotlin here.
val shared = rootProject.layout.projectDirectory.dir("app/src/main")
val appVersion = providers.gradleProperty("riffforge.version").get()
val os = System.getProperty("os.name").lowercase()

/** The parts of Android's generated code that the shared sources use: icons by number, and the version. */
val generate = tasks.register("generateSources") {
    val icons = shared.dir("res/drawable").asFileTree.matching { include("ic_*.xml") }
    val version = appVersion
    val out = layout.buildDirectory.dir("generated/kotlin")
    inputs.files(icons).withPathSensitivity(PathSensitivity.NAME_ONLY); inputs.property("version", version); outputs.dir(out)
    doLast {
        val names = icons.files.map { it.nameWithoutExtension }.sorted()
        out.get().file("Generated.kt").asFile.writeText(
            "package com.riffforge\n\nobject Build { const val VERSION = \"$version\" }\n\nobject R {\n    val names = listOf(${names.joinToString { "\"$it\"" }})\n    object drawable {\n" +
                names.withIndex().joinToString("") { (i, n) -> "        const val $n = $i\n" } + "    }\n}\n",
        )
    }
}

kotlin { jvmToolchain(21) }
sourceSets.main {
    kotlin.srcDir(shared.dir("java")); kotlin.exclude("com/riffforge/android/**"); kotlin.srcDir(generate)
}
tasks.processResources { from(shared.dir("res/drawable")) { include("ic_*.xml"); into("drawable") } }

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(libs.material3.desktop)
    implementation(libs.lifecycle.desktop)
    implementation(libs.coroutines.swing)
    implementation(libs.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.ui.test.desktop)
}

// --- The sound engine ------------------------------------------------------------------------------------------

val engineDir = layout.buildDirectory.dir("engine")
val javaHome: String = System.getProperty("java.home")
val configureEngine = tasks.register<Exec>("configureEngine") {
    inputs.file("cpp/CMakeLists.txt"); outputs.file(engineDir.map { it.file("CMakeCache.txt") })
    commandLine(
        buildList {
            addAll(listOf("cmake", "-G", "Ninja", "-S", file("cpp").path, "-B", engineDir.get().asFile.path, "-DCMAKE_BUILD_TYPE=Release", "-DJNI_INCLUDE=${javaHome.replace('\\', '/')}/include"))
            // Microsoft's compiler does not take what the engine is built with.
            if ("windows" in os) addAll(listOf("-DCMAKE_C_COMPILER=gcc", "-DCMAKE_CXX_COMPILER=g++"))
            if ("mac" in os) add("-DCMAKE_OSX_DEPLOYMENT_TARGET=12.0")
        },
    )
}
val buildEngine = tasks.register<Exec>("buildEngine") {
    dependsOn(configureEngine)
    inputs.files(fileTree("cpp"), shared.dir("cpp").asFileTree.matching { exclude("tests/**", ".cxx/**") })
    outputs.file(engineDir.map { it.file(System.mapLibraryName("riffforge")) })
    outputs.file(engineDir.map { it.file(if ("windows" in os) "riffforge-plugin.exe" else "riffforge-plugin") })
    commandLine("cmake", "--build", engineDir.get().asFile.path)
}
/** What is installed next to the app: the engine, what runs plug-ins, and the instruments, captures and licences. */
val gather = tasks.register<Sync>("gatherResources") {
    from(buildEngine) { into("common") }
    from(shared.dir("assets")) { into("common/assets") }
    into(layout.buildDirectory.dir("appResources"))
}
val resources = layout.buildDirectory.dir("appResources/common").get().asFile.path

tasks.test {
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    timeout = Duration.ofMinutes(5)  // about one alone, more beside the app's tests
    dependsOn(gather)
    systemProperty("compose.application.resources.dir", resources)
    val homes = layout.buildDirectory.dir("test-home").get().asFile; doFirst { homes.deleteRecursively() }  // several hundred MB each time
    systemProperty("riffforge.tests", homes.path); environment("LC_ALL", "C.UTF-8")
    systemProperty("riffforge.plugins", engineDir.get().dir("plugins").asFile.path)  // only those made to test with
    systemProperty("riffforge.pictures", layout.buildDirectory.dir("screens").get().asFile.path)
}

compose.desktop.application {
    mainClass = "com.riffforge.desktop.MainKt"
    jvmArgs += listOf("-Xmx1g", "-XX:+UseZGC", "-XX:+ZGenerational", "--enable-native-access=ALL-UNNAMED") // short pauses, for smooth meters
    buildTypes.release.proguard.isEnabled = false
    nativeDistributions {
        targetFormats(TargetFormat.Msi, TargetFormat.Dmg, TargetFormat.Deb)
        modules("java.instrument", "jdk.unsupported")
        appResourcesRootDir = layout.buildDirectory.dir("appResources")
        packageName = "RiffForge"
        packageVersion = appVersion
        description = "A music studio"
        vendor = "RiffForge"
        licenseFile = rootProject.file("LICENSE")
        windows {
            iconFile = file("icons/icon.ico")
            menu = true; shortcut = true; dirChooser = true; perUserInstall = true
            upgradeUuid = "6f0e2d0b-3f0a-4c55-9b8e-5b6f3a1f7c21" // the same for ever, so that a new version replaces the old
        }
        macOS {
            iconFile = file("icons/icon.icns")
            bundleID = "com.riffforge"
            packageVersion = appVersion.replace(Regex("^0\\."), "1.") // Java's packager refuses a version that begins with 0: put right below
            infoPlist { extraKeysRawXml = "<key>NSMicrophoneUsageDescription</key><string>RiffForge records your voice and instruments on audio tracks.</string><key>NSLocalNetworkUsageDescription</key><string>RiffForge shares projects with your other devices on the same network.</string>" }
        }
        linux {
            iconFile = file("icons/icon.png")
            packageName = "riffforge"
            appCategory = "AudioVideo"; menuGroup = "AudioVideo;Audio"; shortcut = true
        }
    }
}
tasks.matching { it.name.startsWith("prepareAppResources") || it.name == "run" }.configureEach { dependsOn(gather) }
// The Mac app says its real version. What is signed has changed then, so it is signed again, as it was.
if ("mac" in os) tasks.withType<AbstractJPackageTask>().matching { it.targetFormat == TargetFormat.AppImage }.configureEach {
    val version = appVersion; val app = destinationDir.map { it.dir("RiffForge.app").asFile.path }
    inputs.property("shownVersion", version)
    doLast {
        val plist = "${app.get()}/Contents/Info.plist"
        listOf(
            listOf("plutil", "-replace", "CFBundleShortVersionString", "-string", version, plist),
            listOf("plutil", "-replace", "CFBundleVersion", "-string", version, plist),
            listOf("codesign", "--force", "--sign", "-", "--preserve-metadata=identifier,entitlements,flags,runtime", app.get()),
        ).forEach { check(ProcessBuilder(it).inheritIO().start().waitFor() == 0) { "Failed: $it" } }
    }
}
