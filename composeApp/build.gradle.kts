import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The library's modules, as coordinates the composite build substitutes with giza-kmp's projects
// (settings.gradle.kts). The version is giza-kmp's own, `giza.version`; a published build will name a
// release here instead (giza-kmp's docs/library/adopting.md, "Which route").
val gizaVersion = providers.gradleProperty("giza.version").get()
val gizaCore = "mobi.giza:giza-core:$gizaVersion"
val gizaUi = "mobi.giza:giza-ui:$gizaVersion"

plugins {
    alias(libs.plugins.androidApplication)
    // civil.ist's own database, CivilistProductDatabase: the register of assets
    // (docs/asset-management.md). The library's database takes no host tables (D4).
    alias(libs.plugins.androidx.room3)
    alias(libs.plugins.ksp)
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.composeHotReload)
    alias(libs.plugins.kotlinPluginSerialization)
    // No sqldelight plugin here on purpose. The fr.acinq.phoenix.db.sqldelight databases this
    // module used to generate are the same three lightning-kmp-app's :library generates from an
    // identical copy of the .sq sources, and nothing under mobi.giza touches them. Generating
    // them on both sides put every generated class in the apk twice, which debug tolerates and
    // mergeDexRelease rejects as duplicate types. The library's copies are the ones that count.
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    androidTarget {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
    }
    
    // Declared only on a mac, mirroring the gate lightning-kmp-app's :library applies to its own ios
    // targets. Down the composite chain secp256k1-kmp declares a libsecp256k1 cinterop, which makes
    // gradle switch off klib cross compilation for apple targets, so on a linux/windows host nothing
    // in the build tree offers an ios variant of fr.acinq.phoenix:lightning-kmp-app. Declaring these
    // targets anyway leaves every ios compilation unable to resolve it and fails the build outright.
    // Building an ios binary needs a mac regardless.
    if (org.gradle.internal.os.OperatingSystem.current().isMacOsX) {
        listOf(
            iosArm64(),
            iosSimulatorArm64()
        ).forEach { iosTarget ->
            iosTarget.binaries.framework {
                baseName = "ComposeApp"
                isStatic = true
                // iOSApp.swift calls PlatformNotifier_iosKt, BackgroundSync_iosKt and
                // NostrConnectDeepLinks_iosKt, which live in giza-core (giza-kmp's
                // docs/library/adopting.md, step 3).
                export(gizaCore)
                export(gizaUi)
            }
            if (iosTarget.name == "iosSimulatorArm64") {
                val xcodeDevDir = runCatching {
                    ProcessBuilder("xcode-select", "-p")
                        .redirectErrorStream(true)
                        .start()
                        .let { proc ->
                            val out = proc.inputStream.bufferedReader().readText().trim()
                            if (proc.waitFor() == 0 && out.isNotEmpty()) out else null
                        }
                }.getOrNull() ?: System.getenv("DEVELOPER_DIR") ?: "/Applications/Xcode.app/Contents/Developer"
                val swiftSimLibDir = file("$xcodeDevDir/Toolchains/XcodeDefault.xctoolchain/usr/lib/swift/iphonesimulator")
                if (swiftSimLibDir.isDirectory) {
                    iosTarget.binaries.getTest("DEBUG").linkerOpts("-L${swiftSimLibDir.absolutePath}")
                }
            }
        }
    }
    
    jvm()
    
    sourceSets {
        androidMain.dependencies {
            // The android secp256k1 natives must still be named by the app that packages them.
            implementation("fr.acinq.secp256k1:secp256k1-kmp-jni-android:0.24.0")
            implementation(libs.androidx.activity.compose)
            implementation(libs.androidx.work.runtime)
            implementation(libs.compose.uiToolingPreview)
        }
        commonMain.dependencies {
            // The library, from the giza-kmp submodule by the substitution in settings.gradle.kts:
            // giza-ui, and giza-core through it. What is left here is the app -- launchers,
            // CivilistHost, the blue schemes, release identity.
            implementation(gizaUi)
            implementation(gizaCore)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.compose.components.resources)
            implementation(libs.navigation.compose)
            // Back steps out of a goal's block before it leaves the page (docs/harada-method.md, Phase 4a).
            implementation(libs.navigationevent.compose)
            implementation(libs.androidx.room3.runtime)
            implementation(libs.androidx.sqlite.bundled)
            implementation(libs.androidx.lifecycle.viewmodelCompose)
            implementation(libs.androidx.lifecycle.runtimeCompose)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.compose.material.icons.extended)
            implementation(libs.coil.compose)
            implementation(libs.coil.network.ktor3)
            implementation(libs.kermit)
            // the launchers still build PhoenixGlobal until giza-library Phase 1
            implementation("fr.acinq.phoenix:lightning-kmp-app:1.0.0")
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            // runTest: the DAO, model and relay layers are all suspending, and there is no
            // runBlocking in a common source set — so anything worth asserting about them
            // needs a coroutine, and a scheduler, to assert it in.
            implementation(libs.kotlinx.coroutinesTest)
        }
        jvmTest.dependencies {
            // A layout modifier cannot be asserted by reading it. `readableContent()` is
            // three modifiers whose order decides whether the content is capped, centred,
            // both or neither, and every ordering compiles and renders something -- so the
            // check has to be a measurement of a real composition. Pinned to the same
            // version as the rest of Compose Multiplatform; test-only.
            implementation(compose.desktop.uiTestJUnit4)
            implementation(libs.kotlin.testJunit)
            // CivilistDatabaseUpgradeJvmTest builds civil.ist's v65 aux.db on a bare connection.
            implementation(libs.androidx.sqlite.bundled)
            // The asset tests' preferences, as the engine's own tests make them.
            implementation(libs.androidx.datastore.preferences)
        }
        jvmMain.dependencies {
            implementation(compose.desktop.currentOs)
            implementation(libs.kotlinx.coroutinesSwing)
        }
        // Only exists when the ios targets above were declared; the default hierarchy template
        // creates this source set from them.
        if (org.gradle.internal.os.OperatingSystem.current().isMacOsX) {
            iosMain.dependencies {
                api(gizaCore)
                api(gizaUi)
                implementation(libs.sqldelight.native.driver)

                // CIO has no TLS implementation on native ("TLS sessions are not
                // supported on Native platform"), so every wss/https call it makes on
                // a device fails at the handshake. Darwin (NSURLSession) is the engine
                // apple targets must use.
                implementation(libs.ktor.client.darwin)
            }
        }
        androidInstrumentedTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlin.testJunit)
            implementation(libs.androidx.test.runner)
            implementation(libs.androidx.test.ext.junit)
            implementation(libs.androidx.test.espresso.core)
            implementation(libs.compose.uiTestJunit4)
        }
    }
}

/**
 * Kotlin 2.4.10's release backend crashes linking this module's ios binaries:
 *
 *     e: java.lang.IndexOutOfBoundsException: Index 0 out of bounds for length 0
 *         at org.jetbrains.kotlin.backend.konan.optimizations.StaticInitializersOptimization
 *            $InterproceduralAnalysis.getCalledInitializer(StaticInitializersOptimization.kt:244)
 *
 * `RemoveRedundantCallsToStaticInitializersPhase` -- an LTO pass, so only optimized links hit
 * it, which is why the debug test binary links fine -- assumes every function in the call
 * graph has at least one statement in its body, and something in this module's graph arrives
 * with an empty one. The pass is an optimization only; disabling it costs the redundant
 * initializer calls it would have removed and nothing else.
 *
 * Seen on 2.4.10. The app is on 2.5.0 now, which has not yet been linked on a mac without
 * this flag; remove it only once a release link passes there (docs/dependency-update.md, C5).
 */
// Local Android unit tests use the JVM loader, not the Android loader's System.loadLibrary
// fallback. This keeps the custom ChillDKG fork and its native test library intact.
afterEvaluate {
    configurations.matching { it.name.endsWith("UnitTestImplementation") }.forEach { config ->
        config.exclude(group = "fr.acinq.secp256k1", module = "secp256k1-kmp-jni-android")
        dependencies.add(config.name, "fr.acinq.secp256k1:secp256k1-kmp-jni-jvm:0.24.0")
    }
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinNativeLink>().configureEach {
    if (name.startsWith("linkRelease")) {
        toolOptions.freeCompilerArgs.add("-Xdisable-phases=RemoveRedundantCallsToStaticInitializersPhase")
    }
}

android {
    namespace = "ist.civil.android"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    buildFeatures {
        buildConfig = true
    }
    defaultConfig {
        // The store identity and the namespace are one value, `ist.civil.android`
        // (docs/civilist-fork.md, Phases 2 and 3). Never change it: it is what an installed
        // civil.ist upgrades over.
        applicationId = "ist.civil.android"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        // civil.ist's own numbering, from the start (docs/civilist-fork.md, D6). A new
        // applicationId has no versions in the store to stay above. Giza restarted here too
        // (docs/giza-rebrand.md, D7), after Bennu's ran to 9, 0.1.5.
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Extra DM relays baked into a build (docs/civilist-fork.md, Phase 6), handed to the
        // library as CivilistHost's dmRelayOverrides by CivilistApplication.
        val dmRelays = providers.gradleProperty("civilist.dmRelays")
            .orElse(providers.environmentVariable("CIVILIST_DM_RELAYS"))
            .orElse("")
            .get()
            .trim()
        val escapedDmRelays = dmRelays
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", "")
            .replace("\n", "")
        buildConfigField("String", "CIVILIST_DM_RELAYS", "\"$escapedDmRelays\"")

    }
    // The upload key, from outside the repository: gradle properties (~/.gradle/gradle.properties,
    // or -P on the command line) or the environment, under the names below. Without them a
    // release build is unsigned, as Bennu's always were from this script, and is signed by hand.
    //
    // Never Giza's key, nor Bennu's. Two apps sharing a key is half of what Android needs to
    // let one read the other's data, and civil.ist must never be able to open either's
    // (docs/civilist-fork.md, Phase 0; giza-rebrand.md, Phase 0).
    val uploadStoreFile = providers.gradleProperty("civilist.upload.storeFile")
        .orElse(providers.environmentVariable("CIVILIST_UPLOAD_STORE_FILE"))
    signingConfigs {
        if (uploadStoreFile.isPresent) {
            create("upload") {
                storeFile = file(uploadStoreFile.get())
                storePassword = providers.gradleProperty("civilist.upload.storePassword")
                    .orElse(providers.environmentVariable("CIVILIST_UPLOAD_STORE_PASSWORD")).get()
                keyAlias = providers.gradleProperty("civilist.upload.keyAlias")
                    .orElse(providers.environmentVariable("CIVILIST_UPLOAD_KEY_ALIAS")).get()
                keyPassword = providers.gradleProperty("civilist.upload.keyPassword")
                    .orElse(providers.environmentVariable("CIVILIST_UPLOAD_KEY_PASSWORD")).get()
            }
        }
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfigs.findByName("upload")?.let { signingConfig = it }
        }
        getByName("debug") {
            // `-Pcivilist.debugApplicationIdSuffix=.p2p` builds a debug app that installs beside the
            // usual one, with its own storage, so a test can run on a phone without touching the
            // build and data already there (docs/p2p-media-webtorrent.md, Phase 9).
            applicationIdSuffix = providers.gradleProperty("civilist.debugApplicationIdSuffix").getOrElse(".debug")
            versionNameSuffix = "-DEBUG"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    testOptions {
        unitTests {
            // Quartz logs through android.util.Log on the error paths -- parsing a
            // malformed event, for one. Unmocked, those methods throw, so a test
            // covering such a path fails on the log line rather than on what it
            // came to check. Default values let the code under test carry on.
            isReturnDefaultValues = true
            // AGP 9.5 registers `generate<Variant>ComposePreviewRunfiles` on every variant with
            // Compose on, wires it under the unit tests, and refuses to configure it while they
            // exclude Android resources ("Compose Preview requires compiled Android resources").
            // Including them only adds the merged resources to the unit-test classpath; the
            // tests here read none (docs/dependency-update.md, Phase 5).
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    debugImplementation(libs.compose.uiTooling)
    debugImplementation(libs.compose.uiTestManifest)
    add("kspAndroid", libs.androidx.room3.compiler)
    // These configurations only exist when the ios targets are declared, which the kotlin block
    // above does only on a mac.
    if (org.gradle.internal.os.OperatingSystem.current().isMacOsX) {
        add("kspIosSimulatorArm64", libs.androidx.room3.compiler)
        add("kspIosArm64", libs.androidx.room3.compiler)
    }
    add("kspJvm", libs.androidx.room3.compiler)
}

room3 {
    schemaDirectory("$projectDir/schemas")
}

/**
 * The package of the generated `Res` class, pinned rather than derived.
 *
 * Left alone, compose-resources builds it from the root project's name --
 * `bennu.composeapp.generated.resources` while the project was Bennu -- so renaming the
 * project rewrote every one of a thousand imports, and the docs/scripts extractors that
 * write them. Pinned under the app's own package, a later rename of the root project
 * changes nothing here (docs/giza-rebrand.md, D6).
 */
compose.resources {
    // The library's catalogue is giza-ui's, under mobi.giza.compose.resources; the app's own --
    // the braces the desktop window and tray show -- is here.
    packageOfResClass = "ist.civil.app.resources"
}


/**
 * civil.ist's own name rules over civil.ist's own code (docs/scripts/brand-audit.sh): Bennu only in
 * comments, Giza only in a comment or a `brand-exempt:` block, after brand-audit-test.sh shows the
 * audit still reads its own regressions right. The library's code is giza-kmp's, and
 * its own brand audit -- which fails on any app's name in library code -- runs in its CI.
 */
val brandAudit = tasks.register("brandAudit") {
    group = "verification"
    description = "Checks that civil.ist's own code names the apps it was forked from only where allowed."
    bashCheck("docs/scripts/brand-audit-test.sh", "brand-audit.sh reads a case of its own regressions wrong. See the report above.")
    bashCheck("docs/scripts/brand-audit.sh", "civil.ist's code names an app it was forked from. See the report above.")
}
tasks.named("check") { dependsOn(brandAudit) }

/**
 * That this build resolves what the library was built and tested against: gradle/magpie.lock and
 * gradle/libs.versions.toml are the submodule's, byte for byte (giza-kmp's docs/library/adopting.md,
 * step 1). A submodule bump that leaves either behind fails here rather than as a link error.
 */
val librarySyncAudit = tasks.register("librarySyncAudit") {
    group = "verification"
    description = "Checks that the Magpie lock and the version catalogue match the giza-kmp submodule's."
    bashCheck("docs/scripts/library-sync-audit.sh", "The Magpie lock or the catalogue has drifted from giza-kmp's. See the report above.")
}
tasks.named("check") { dependsOn(librarySyncAudit) }

/**
 * That an asset attestation never leaves the device (docs/asset-management.md, Phase 3): no network
 * import under assets/, AssetAttestation named only where the register lives, and kind 30450 spelled
 * only in LocalOnlyKinds.
 */
val assetAudit = tasks.register("assetAudit") {
    group = "verification"
    description = "Checks that an asset attestation has no path off the device."
    bashCheck("docs/scripts/asset-audit.sh", "An asset attestation has a path off the device. See the report above.")
}
tasks.named("check") { dependsOn(assetAudit) }

fun Task.bashCheck(scriptPath: String, failure: String) {
    val script = rootProject.layout.projectDirectory.file(scriptPath).asFile
    val projectDirectory = rootProject.layout.projectDirectory.asFile
    // Fails closed: an audit that cannot run is a failed audit, never a skipped one.
    doLast {
        if (!script.isFile) throw GradleException("$name: missing audit script ${script.absolutePath}")
        val bash = listOf("/bin/bash", "/usr/bin/bash").firstOrNull { File(it).canExecute() }
            ?: throw GradleException("$name requires bash at /bin/bash or /usr/bin/bash")
        val result = providers.exec {
            commandLine(bash, script.absolutePath, "--check")
            workingDir = projectDirectory
            isIgnoreExitValue = true
        }
        logger.lifecycle(result.standardOutput.asText.get())
        val err = result.standardError.asText.get()
        if (err.isNotBlank()) logger.error(err)
        if (result.result.get().exitValue != 0) throw GradleException(failure)
    }
}

compose.desktop {
    application {
        mainClass = "ist.civil.desktop.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            // The installers' product name, which is what the OS shows. `Civilist`, not
            // `civil.ist`: macOS would name the bundle civil.ist.app, and Finder hiding
            // extensions treats `.ist` as one (docs/civilist-fork.md, D4). The window title and
            // every label say civil.ist. It was `Giza`, and before that the package name.
            packageName = "Civilist"
            packageVersion = "1.0.0"
            // The packaged app runs on a jlinked runtime holding only the modules named here
            // and the plugin's defaults, and nothing fails at build time when one is missing.
            // Without jdk.unsupported, protobuf-lite (under DataStore) cannot reach
            // sun.misc.Unsafe and every preference write throws, so creating a profile fails.
            // The rest are what `./gradlew :composeApp:suggestRuntimeModules` reports; rerun it
            // after adding a JVM dependency, and check a profile can be created in
            // `createDistributable`'s build, which is the only place a gap shows.
            modules("java.instrument", "java.management", "java.naming", "java.sql", "jdk.unsupported")
            // Generated from docs/brand/civilist-braces.svg by docs/scripts/app-icons.py
            // (docs/civilist-fork.md, Phase 5). Edit the master and rerun, not these.
            macOS {
                // Explicit, so the civil.ist and Giza .app bundles never share an identity or
                // their preferences (docs/civilist-fork.md, Phase 2).
                bundleID = "ist.civil.desktop"
                iconFile.set(project.file("desktop-icons/civilist.icns"))
            }
            // A package name of its own, so installing civil.ist's .deb never replaces Giza's
            // (docs/civilist-fork.md, Phase 2).
            linux {
                packageName = "civilist"
                iconFile.set(project.file("desktop-icons/civilist.png"))
            }
            windows {
                iconFile.set(project.file("desktop-icons/civilist.ico"))
                // Fixed, so one civil.ist MSI upgrades another, and its own, so it never
                // upgrades a Giza MSI (Giza's is 43e5b023-…) or a Bennu one
                // (docs/civilist-fork.md, Phase 2). Never change it: a new value makes the next
                // release install beside the old one instead of over it.
                upgradeUuid = "51b9ad52-2458-4029-a2bf-8bd1e839cb93"
            }
        }
    }
}

/**
 * Splits a shell-like argument string into tokens, preserving spaces inside `'...'` or `"..."`
 * and `\` escapes so paths such as `~/Library/Application Support/...` pass intact.
 */
private fun splitShellArgs(raw: String): List<String> {
    val tokens = mutableListOf<String>()
    val current = StringBuilder()
    var inSingle = false
    var inDouble = false
    var escaping = false
    var tokenStarted = false

    for (ch in raw.trim()) {
        when {
            escaping -> {
                current.append(ch)
                escaping = false
                tokenStarted = true
            }
            ch == '\\' && !inSingle -> {
                escaping = true
                tokenStarted = true
            }
            ch == '\'' && !inDouble -> {
                inSingle = !inSingle
                tokenStarted = true
            }
            ch == '"' && !inSingle -> {
                inDouble = !inDouble
                tokenStarted = true
            }
            ch.isWhitespace() && !inSingle && !inDouble -> {
                if (tokenStarted) {
                    tokens += current.toString()
                    current.setLength(0)
                    tokenStarted = false
                }
            }
            else -> {
                current.append(ch)
                tokenStarted = true
            }
        }
    }
    require(!escaping && !inSingle && !inDouble) {
        "Unterminated quote or escape in civilist.uiDriverArgs"
    }
    if (tokenStarted) {
        tokens += current.toString()
    }
    return tokens
}

tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    // The library's exported Room schemas, which CivilistDatabaseUpgradeJvmTest migrates up to.
    val librarySchemaDir = rootProject.layout.projectDirectory
        .dir("giza-kmp/giza-core/schemas/mobi.giza.compose.database.GizaDatabase")
    inputs.dir(librarySchemaDir).withPropertyName("librarySchemaDir").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("civilist.librarySchemaDir", librarySchemaDir.asFile.absolutePath)
    // Public GitHub Actions runners have 4 vCPUs / 16 GB RAM; private runners have 2 vCPUs / 7 GB RAM.
    // Halving availableProcessors() avoids CPU/IO oversubscription across concurrent Dispatchers.IO
    // and SQLite pools on 4-vCPU CI runners (2 forks on 4-vCPU runners, capped at 4 on 8+ core hosts).
    val defaultParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
    maxParallelForks = providers.gradleProperty("civilist.testMaxParallelForks")
        .map { it.toInt() }
        .orElse(defaultParallelForks)
        .get()
        .coerceAtLeast(1)
}

/**
 * Test-only desktop runner exposing the local Unix-socket UI driver (`jvmTest` source set,
 * never packaged in `jvmMain` or native distributions).
 */
tasks.register<JavaExec>("runUiDriver") {
    group = "verification"
    description = "Runs the test-only civil.ist desktop UI driver (windowed or --headless)."
    val jvmTestCompilation = kotlin.jvm().compilations.getByName("test")
    dependsOn(jvmTestCompilation.compileAllTaskName)
    classpath = files(jvmTestCompilation.output.allOutputs, jvmTestCompilation.runtimeDependencyFiles)
    mainClass.set("ist.civil.desktop.driver.DesktopUiDriverMainKt")
    providers.gradleProperty("civilist.uiDriverArgs").orNull?.let { raw ->
        args(splitShellArgs(raw))
    }
}

/**
 * giza-core's internals, for these tests only. CivilistDatabaseUpgradeJvmTest opens a file through the
 * library's own `getRoomDatabase` with the test key source, which is `internal` so that no launcher can
 * reach it. Kotlin's friend paths let this compilation see it without making it public API; they name
 * the classes the composite build hands this module from the submodule.
 */
val gizaCoreFriendPaths = provider {
    val core = rootProject.layout.projectDirectory.dir("giza-kmp/giza-core/build")
    listOf(
        core.dir("classes/kotlin/jvm/main").asFile,
        core.file("libs/giza-core-jvm-$gizaVersion.jar").asFile,
        core.file("libs/giza-core-jvm.jar").asFile,
    ).joinToString(",") { it.absolutePath }
}
kotlin.jvm().compilations.named("test") {
    compileTaskProvider.configure {
        compilerOptions.freeCompilerArgs.addAll(gizaCoreFriendPaths.map { listOf("-Xfriend-paths=$it") })
    }
}
