// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
import java.net.URI
import java.security.MessageDigest
import java.time.Year
import java.time.ZoneOffset
import java.util.HexFormat
import java.util.Properties
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.androidx.baselineprofile)
}

android {
    // The code's package, from before the app's id changed: only applicationId is what Android and people know.
    namespace = "com.nubusoft.replayer"
    // Pinned NDK for the Rust libdovi binding (native/dovi, built by cargoNdk below).
    ndkVersion = "30.0.16248370"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.nubusoft.replayer"
        // Android 7.0: old TV boxes. MPV needs Android 8, so below it ExoPlayer is the only engine (mpvAvailable).
        minSdk = 24
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        targetSdk = 37
        versionCode = 26
        versionName = "1.1.0"
        // libmpv ships four ABIs (~25 MB each). Release: ARM only (every TV and phone); debug adds x86_64 below.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        // The copyright line in Settings, About.
        buildConfigField("int", "BUILD_YEAR", "${Year.now(ZoneOffset.UTC)}")
        // What the info panel says of the app: the version of the shared standard it follows.
        buildConfigField("String", "STANDARD", "\"${rootProject.file("STANDARD").readText().trim()}\"")
        manifestPlaceholders["appName"] = "Replayer"
        manifestPlaceholders["icon"] = "@mipmap/ic_launcher"
        manifestPlaceholders["roundIcon"] = "@mipmap/ic_launcher_round"
        manifestPlaceholders["banner"] = "@drawable/banner"
        // The previous Replayer, whose data this one takes over (handover/Handover.kt).
        manifestPlaceholders["previous"] = "com.replayer.app"
    }

    // Release key lives outside the repo: path and password come from ~/.gradle/gradle.properties
    // (TRVL_KEYSTORE, TRVL_KEYSTORE_PASSWORD, TRVL_KEY_ALIAS).
    val keystore = providers.gradleProperty("TRVL_KEYSTORE").orNull
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = file(keystore)
            storePassword = providers.gradleProperty("TRVL_KEYSTORE_PASSWORD").get()
            keyAlias = providers.gradleProperty("TRVL_KEY_ALIAS").get()
            keyPassword = storePassword
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    // Values for testing on your own devices, from local.properties (gitignored): debug and perf builds carry all of them,
    // a release build none. Never committed.
    val localProps = Properties().apply {
        rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
    }
    fun quoted(v: String) = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    fun com.android.build.api.dsl.ApplicationBuildType.testValues(carried: Boolean) {
        fun value(key: String) = if (carried) localProps.getProperty("trvl.$key", "").trim() else ""
        fun field(name: String, value: String) = buildConfigField("String", name, quoted(value))
        // Each is saved once, on first launch, as if typed in Settings (ReplayerApp).
        field("RESOLVER_URL", value("resolver.url"))
        field("RESOLVER_SECRET", value("resolver.secret"))
        field("DEBUG_ALLDEBRID_KEY", value("alldebrid.key"))
        field("DEBUG_TMDB_KEY", value("tmdb.key"))
        field("DEBUG_ORIGIN_URL", value("origin.url").trimEnd('/'))
        field("DEBUG_ORIGIN_KEY", value("origin.key"))
        // The Kodi addon's site or ZIP.
        field("DEBUG_CATALOG_ZIP", value("catalog.zip"))
        val servers = (1..50).filter { carried && localProps.containsKey("trvl.usenet.$it.host") }.map { index ->
            listOf("host", "port", "user", "password", "connections", "role").associateWith { key ->
                val v = localProps.getProperty("trvl.usenet.$index.$key") ?: error("Missing Usenet field $index.$key")
                if (key == "port" || key == "connections") v.toIntOrNull() ?: error("Invalid Usenet number") else v
            }
        }
        field("DEBUG_USENET", groovy.json.JsonOutput.toJson(servers))
    }

    // Standard F8: a development build (debug, perf) is another app beside the released one, with its own data,
    // and its icon and banner (src/dev/res) are the released ones with a band that says DEV.
    fun com.android.build.api.dsl.ApplicationBuildType.development() {
        applicationIdSuffix = ".dev"
        manifestPlaceholders["appName"] = "Replayer dev"
        manifestPlaceholders["icon"] = "@mipmap/ic_launcher_dev"
        manifestPlaceholders["roundIcon"] = "@mipmap/ic_launcher_dev"
        manifestPlaceholders["banner"] = "@drawable/banner_dev"
        manifestPlaceholders["previous"] = "com.replayer.app.dev"
        sourceSets.getByName(name).res.directories.add("src/dev/res")
    }

    buildTypes {
        debug {
            development()
            buildConfigField("boolean", "SELF_UPDATE", "false")
            testValues(carried = true)
            // The x86_64 phone emulator, so MPV can be tried there.
            ndk { abiFilters += "x86_64" }
        }
        release {
            // -Preplayer.perf=true: a release-speed build (R8, not debuggable, Baseline Profile) for measuring on your own
            // devices. It is signed with the debug key and carries the same test values, so it installs over the
            // debug build with the data kept and plays. Never distribute it.
            val perf = providers.gradleProperty("replayer.perf").orNull == "true"
            if (perf) development()
            // A release's APK only installs over one signed with the production key.
            buildConfigField("boolean", "SELF_UPDATE", "${!perf}")
            testValues(carried = perf)
            // Without the key the release APK comes out unsigned (not installable), never debug-signed (unless perf).
            signingConfig = if (perf) signingConfigs.getByName("debug") else signingConfigs.findByName("release")
            vcsInfo.include = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    testOptions.unitTests {
        isReturnDefaultValues = true
        isIncludeAndroidResources = true // ScreensTest draws the real screens
        all { it.maxHeapSize = "1g" } // Gradle's 512 MB isn't enough for the films of 50 MB that MissingIndexTest makes in memory
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // The three BouncyCastle jars (bcprov/bcutil/bcpkix, added for remote-config's self-signed TLS) ship the
    // same META-INF docs; none of it is needed at runtime.
    packaging.resources.excludes += setOf("META-INF/LICENSE.md", "META-INF/LICENSE-notice.md", "META-INF/*.RSA", "META-INF/*.SF", "META-INF/*.DSA")
    // libmpv and ass-kt both ship libc++_shared.so. One copy per ABI is loaded for the whole process; libmpv lists
    // first in the dependencies, so its copy (the newer NDK, a superset) is the one packaged. Checked in the APK.
    packaging.jniLibs.pickFirsts += "lib/*/libc++_shared.so"
    // libmpv's FFmpeg is Replayer's own (native/ffmpeg): what the project gives goes before what its dependencies bring. checkFfmpeg looks.
    packaging.jniLibs.pickFirsts += listOf("lib/*/libav*.so", "lib/*/libsw*.so")
}

/**
 * Builds a Rust crate under native/ (libdovi for Dolby Vision RPU conversion; the mpv stream shim) from source for every ABI the app ships, with cargo-ndk
 * and the pinned NDK. Cargo.lock is committed and used with --locked, so the build is reproducible; Gradle skips the
 * task when the crate's sources are unchanged. Requires cargo, cargo-ndk and the three Rust Android targets
 * (README.md, Building).
 */
abstract class CargoNdk : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val crateSources: DirectoryProperty
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val manifests: ConfigurableFileCollection
    @get:Input abstract val ndkDir: Property<String>
    @get:Input abstract val minSdk: Property<Int>
    @get:Internal abstract val crateDir: DirectoryProperty
    @get:Internal abstract val targetDir: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val exec: ExecOperations

    @TaskAction fun build() {
        val out = outputDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        exec.exec {
            workingDir = crateDir.get().asFile
            environment("ANDROID_NDK_HOME", ndkDir.get())
            environment("CARGO_TARGET_DIR", targetDir.get().asFile.absolutePath)
            // rustc writes where each source was into the library, and that path has the name of whoever builds (checkPaths).
            environment("RUSTFLAGS", "--remap-path-prefix=${System.getProperty("user.home")}=/build")
            commandLine("cargo", "ndk", "-t", "arm64-v8a", "-t", "armeabi-v7a", "-t", "x86_64", "-P", minSdk.get().toString(),
                "-o", out.absolutePath, "build", "--release", "--locked")
        }
    }
}

/** One cargo-ndk task per crate: native/dovi (libdovi) and native/mpvstream (mpv's `replayer://` protocol). */
fun cargoNdk(name: String, crateName: String) = tasks.register<CargoNdk>(name) {
    val crate = rootProject.layout.projectDirectory.dir("native/$crateName")
    crateDir.set(crate)
    crateSources.set(crate.dir("src"))
    manifests.from(crate.file("Cargo.toml"), crate.file("Cargo.lock"))
    ndkDir.set(androidComponents.sdkComponents.ndkDirectory.map { it.asFile.absolutePath })
    minSdk.set(provider { android.defaultConfig.minSdk!! })
    targetDir.set(layout.buildDirectory.dir("cargo/$crateName"))
    outputDir.set(layout.buildDirectory.dir("rustJniLibs/$crateName"))
}
val cargoNdkDovi = cargoNdk("cargoNdk", "dovi")
val cargoNdkMpvStream = cargoNdk("cargoNdkMpvStream", "mpvstream")

/**
 * Builds a C library (LGPL-2.1, a library of its own) and the app's wrapper of it, in native, for the same ABIs with the same NDK. Its
 * source isn't in the repository: it is GitHub's archive of the commit of the release, used only if its SHA-256 is the one below.
 */
abstract class NdkLibrary : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val sources: ConfigurableFileCollection
    /** Its folder's name; in capitals, what Android.mk calls it. */
    @get:Input abstract val library: Property<String>
    @get:Input abstract val archiveUrl: Property<String>
    @get:Input abstract val archiveSha256: Property<String>
    @get:Input abstract val ndkDir: Property<String>
    @get:Input abstract val minSdk: Property<Int>
    @get:Internal abstract val nativeDir: DirectoryProperty
    @get:Internal abstract val workDir: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val exec: ExecOperations
    @get:Inject abstract val files: FileSystemOperations
    @get:Inject abstract val archives: ArchiveOperations

    @TaskAction fun build() {
        val work = workDir.get().asFile.apply { mkdirs() }
        val archive = work.resolve("${library.get()}.tar.gz")
        fun matches() = archive.isFile &&
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(archive.readBytes())) == archiveSha256.get()
        if (!matches()) {
            val connection = URI(archiveUrl.get()).toURL().openConnection().apply { connectTimeout = 30_000; readTimeout = 30_000 }
            connection.getInputStream().use { from -> archive.outputStream().use { from.copyTo(it) } }
            if (!matches()) { archive.delete(); throw GradleException("${library.get()}'s source is not the one pinned in app/build.gradle.kts") }
        }
        val source = work.resolve(library.get())
        files.sync {
            from(archives.tarTree(archive)) { eachFile { path = path.substringAfter('/') }; includeEmptyDirs = false }
            into(source)
        }
        val native = nativeDir.get().asFile
        exec.exec {
            commandLine("${ndkDir.get()}/ndk-build", "-C", work.path, "NDK_PROJECT_PATH=${work.path}", "APP_BUILD_SCRIPT=$native/Android.mk",
                "NDK_APPLICATION_MK=$native/Application.mk", "APP_PLATFORM=android-${minSdk.get()}", "NDK_OUT=${work.path}/obj",
                "NDK_LIBS_OUT=${outputDir.get().asFile}", "${library.get().uppercase()}=$source", "-j${Runtime.getRuntime().availableProcessors()}")
        }
    }
}
val ndkNfs = tasks.register<NdkLibrary>("ndkNfs") {
    val native = rootProject.layout.projectDirectory.dir("native/nfs")
    nativeDir.set(native)
    sources.from(native)
    library.set("libnfs")
    // libnfs 8.1.0 (tag libnfs-8.1.0, 2026-11-19), checked on GitHub 2026-12-26. It has the fixes of CVE-2026-53689 and CVE-2026-108985.
    archiveUrl.set("https://github.com/sahlberg/libnfs/archive/5c48d277783073a1be5aa3ce8ff1ca9a690c20a0.tar.gz")
    archiveSha256.set("e3036ddbadefac08b526b77588dc7a099b86d84ab77a26da3f353e0c099fd9df")
    ndkDir.set(androidComponents.sdkComponents.ndkDirectory.map { it.asFile.absolutePath })
    minSdk.set(provider { android.defaultConfig.minSdk!! })
    workDir.set(layout.buildDirectory.dir("nfs"))
    outputDir.set(layout.buildDirectory.dir("nfsJniLibs"))
}

val ndkSmb = tasks.register<NdkLibrary>("ndkSmb") {
    val native = rootProject.layout.projectDirectory.dir("native/smb")
    nativeDir.set(native)
    sources.from(native)
    library.set("libsmb2")
    // libsmb2 7.0.0 (tag libsmb2-7.0.0, 2026-11-19), checked on GitHub 2026-12-26.
    archiveUrl.set("https://github.com/sahlberg/libsmb2/archive/62a861a043fadb69ee375464efb17e94099f8f76.tar.gz")
    archiveSha256.set("b5a55dd1597f1de81f927015cf4cb865fe58ea48d80a0a6006f74c94eb915e29")
    ndkDir.set(androidComponents.sdkComponents.ndkDirectory.map { it.asFile.absolutePath })
    minSdk.set(provider { android.defaultConfig.minSdk!! })
    workDir.set(layout.buildDirectory.dir("smb"))
    outputDir.set(layout.buildDirectory.dir("smbJniLibs"))
}

/**
 * Replayer's own FFmpeg for libmpv, built by native/ffmpeg/build.sh into a folder outside git, which another machine or checkout has to run
 * too. [libs] (one folder per ABI) has to hold exactly the files in SHA256SUMS; then they go to [outputDir], if there is one.
 */
abstract class OwnFfmpeg : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val libs: ConfigurableFileCollection
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val sums: RegularFileProperty
    @get:Input abstract val abis: ListProperty<String>
    @get:Internal abstract val libsDir: DirectoryProperty
    @get:Optional @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction fun check() {
        val out = outputDir.orNull?.asFile?.apply { deleteRecursively() }
        val wanted = sums.get().asFile.readLines().map { it.split(Regex("\\s+"), limit = 2) }.filter { (_, name) -> name.substringBefore('/') in abis.get() }
        for ((sum, name) in wanted) {
            val lib = libsDir.get().file(name).asFile
            if (!lib.isFile) throw GradleException("$lib isn't there: run native/ffmpeg/build.sh (docs/release.md)")
            if (HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(lib.readBytes())) != sum) throw GradleException("$lib is not the one in native/ffmpeg/SHA256SUMS")
            out?.let { lib.copyTo(it.resolve(name)) }
        }
        if (wanted.isEmpty()) throw GradleException("No FFmpeg for ${abis.get()} in native/ffmpeg/SHA256SUMS")
    }
}
/**
 * Stops the build if a file of the APK holds a path of a person's home folder, which has their name: the builder's own, or any like it that
 * came in a library. `/home/runner/` is no person's: it is GitHub's build machines, where libmpv-android and libass-android were built.
 */
abstract class CheckPaths : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val apks: DirectoryProperty
    @get:Input abstract val home: Property<String>

    @TaskAction fun check() {
        val own = String(home.get().toByteArray(), Charsets.ISO_8859_1)
        val personal = Regex(Regex.escape(own) + "|/(?:Users/|home/(?!runner/)[\\w.-]+/)")
        val found = apks.get().asFile.walkTopDown().filter { it.extension == "apk" }.flatMap { apk ->
            ZipFile(apk).use { zip ->
                // Without the zeros, a text in UTF-16, as compiled resources may have, reads as the others.
                zip.entries().asSequence().filter { personal in zip.getInputStream(it).readBytes().toString(Charsets.ISO_8859_1).replace("\u0000", "") }
                    .map { it.name }.toList()
            }
        }.toList()
        // Never the path itself: this output may be shared too.
        if (found.isNotEmpty()) throw GradleException("A path of someone's home folder is in the APK, in ${found.joinToString()}")
    }
}

val ffmpegSums = rootProject.layout.projectDirectory.file("native/ffmpeg/SHA256SUMS")
val ownFfmpeg = tasks.register<OwnFfmpeg>("ownFfmpeg") {
    val built = rootProject.layout.projectDirectory.dir("native/ffmpeg/out")
    libs.from(built)
    libsDir.set(built)
    sums.set(ffmpegSums)
    abis.set(listOf("arm64-v8a", "armeabi-v7a", "x86_64"))
    outputDir.set(layout.buildDirectory.dir("ffmpegJniLibs"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(ownFfmpeg, OwnFfmpeg::outputDir)
        // What goes in the APK: the same files, not libmpv-android's.
        val capital = variant.name.replaceFirstChar(Char::uppercase)
        val merged = variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.MERGED_NATIVE_LIBS)
        val checkFfmpeg = tasks.register<OwnFfmpeg>("checkFfmpeg$capital") {
            libs.from(merged)
            libsDir.set(merged.map { it.dir("lib") })
            sums.set(ffmpegSums)
            abis.set(if (variant.buildType == "debug") listOf("arm64-v8a", "armeabi-v7a", "x86_64") else listOf("arm64-v8a", "armeabi-v7a"))
        }
        val checkPaths = tasks.register<CheckPaths>("checkPaths$capital") {
            apks.set(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.APK))
            home.set(providers.systemProperty("user.home"))
        }
        tasks.configureEach { if (name == "assemble$capital") dependsOn(checkFfmpeg, checkPaths) }
        variant.sources.jniLibs?.addGeneratedSourceDirectory(ndkNfs, NdkLibrary::outputDir)
        variant.sources.jniLibs?.addGeneratedSourceDirectory(ndkSmb, NdkLibrary::outputDir)
        variant.sources.jniLibs?.addGeneratedSourceDirectory(cargoNdkDovi, CargoNdk::outputDir)
        variant.sources.jniLibs?.addGeneratedSourceDirectory(cargoNdkMpvStream, CargoNdk::outputDir)
    }
}

// SharedTextsTest and SharedThemesTest compare the app with the shared standard, when it is beside this folder: a change there runs them again.
tasks.withType<Test>().configureEach {
    // The builds of native/nfs and native/smb for this machine (their mac.sh), for NfsServerTest and SmbServerTest.
    listOfNotNull(System.getenv("REPLAYER_NFS_NATIVE"), System.getenv("REPLAYER_SMB_NATIVE")).ifEmpty { null }?.let { systemProperty("java.library.path", it.joinToString(File.pathSeparator)) }
    for (name in listOf("texts", "themes")) {
        val shared = rootDir.resolve("../replayer-standard/$name")
        if (shared.isDirectory) inputs.dir(shared).withPropertyName("standard-$name").withPathSensitivity(PathSensitivity.RELATIVE)
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.nio)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.coroutines.android)
    implementation(libs.androidx.work)
    implementation(libs.sqlite.bundled)
    implementation(libs.bouncycastle)
    implementation(libs.bouncycastle.pkix)
    implementation(libs.sshj)
    implementation(libs.nanohttpd)
    implementation(libs.commons.net)
    implementation(libs.zxing.core)
    implementation(libs.jackson.core)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.session)
    implementation(libs.media3.ffmpeg)
    implementation(libs.libmpv)
    implementation(libs.libass.media)
    implementation(libs.libass.kt)
    implementation(libs.media3.effect)
    implementation(libs.coil.compose)
    implementation(libs.coil.network)
    implementation(libs.androidx.profileinstaller)
    baselineProfile(project(":baselineprofile"))

    androidTestImplementation(libs.androidx.test.runner)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    // The empty activity ScreensTest draws in; debug builds only, never in a release.
    debugImplementation(libs.compose.ui.test.manifest)
    // org.json is part of Android; plain JVM unit tests need it from Maven.
    testImplementation(libs.org.json)
    // Host build of the bundled SQLite (ships macOS/Linux/Windows natives), so the sync is tested on real SQLite.
    testImplementation(libs.sqlite.bundled.jvm)
}