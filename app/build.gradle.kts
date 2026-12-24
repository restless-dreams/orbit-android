import com.android.build.api.variant.ResValue
import java.util.Timer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.timer

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.aboutlibraries)
    alias(libs.plugins.androidx.baselineprofile)
    alias(libs.plugins.roborazzi)
}

/**
 * The key store builds are signed with: the owner's upload key, from
 * ~/.gradle/gradle.properties or the environment, never from this
 * repository (see RELEASE.md):
 *
 *   orbit.signing.storeFile=/path/to/orbit-upload.jks   (ORBIT_SIGNING_STORE_FILE)
 *   orbit.signing.storePassword=…                       (ORBIT_SIGNING_STORE_PASSWORD)
 *   orbit.signing.keyAlias=orbit                        (ORBIT_SIGNING_KEY_ALIAS)
 *   orbit.signing.keyPassword=…                         (ORBIT_SIGNING_KEY_PASSWORD)
 *
 * Without one, release builds are left unsigned, never signed with the
 * debug key, which anyone could sign with: they install nowhere until
 * they're signed, as F-Droid builds them. The builds for a release pass
 * -Porbit.requireUploadKey=true, which stops them instead, so a mistyped
 * path can't make an APK no store or phone takes as an update.
 */
fun signing(name: String): String? =
    providers.gradleProperty("orbit.signing.$name").orNull
        ?: providers.environmentVariable("ORBIT_SIGNING_" + name.replace(Regex("([A-Z])"), "_$1").uppercase()).orNull
val uploadKey = signing("storeFile")?.let { file(it) }?.takeIf { it.exists() }

android {
    namespace = "com.hyuchia.orbit"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.hyuchia.orbit"
        minSdk = 29
        targetSdk = 36
        // One more with each release, whatever its name: stores and Android tie every update to it.
        versionCode = 8
        versionName = "0.6.0"
        // Big videos are made smaller only with an encoder in the phone's hardware, quick and kind to its battery
        // (media/VideoMaker.kt). Debug builds take the software one too, so emulators, which have no other, make them.
        buildConfigField("boolean", "SOFTWARE_VIDEO_ENCODING", "false")
        // The device tests in src/androidTest, on a phone or an emulator: scripts/device-tests.sh.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The languages the app speaks (see TRANSLATING.md): English, and each language with its strings
    // in res/. Android lists them in the app's language settings from the locale config made here,
    // and libraries' other languages are left out, so a phone in another language shows the whole app
    // in English rather than a mix.
    androidResources {
        generateLocaleConfig = true
        localeFilters += listOf("en") + translatedLanguages()
    }

    // Two builds of the same app. libre has no Google code at all, for F-Droid and anywhere else:
    // presentations reach TVs with Android's own screen casting. play, for Google Play, casts to
    // TVs with Google Cast where the phone has Google Play services.
    flavorDimensions += "distribution"

    productFlavors {
        create("libre") {
            dimension = "distribution"
            isDefault = true
            // Where About's "Support Orbit" goes: the donation page. -Porbit.supportUrl= leaves the
            // item out, for stores that may refuse apps with donation links, such as AppGallery.
            buildConfigField("String", "SUPPORT_URL", "\"${providers.gradleProperty("orbit.supportUrl").getOrElse("https://orbit.hyuchia.com/support")}\"")
            // Where About's "Orbit on the web" goes.
            buildConfigField("String", "WEBSITE_URL", "\"https://orbit.hyuchia.com\"")
            // The APK for the website and GitHub looks for new versions there, since no store updates it:
            // -Porbit.checkForUpdates=true (RELEASE.md). Every other build leaves updates to its store,
            // F-Droid's and AppGallery's included, and so does anyone else's build of this source.
            val checksForUpdates = providers.gradleProperty("orbit.checkForUpdates").orNull == "true"
            val releases = "https://api.github.com/repos/restless-dreams/orbit-android/releases/latest"
            buildConfigField("String", "UPDATES_URL", if (checksForUpdates) "\"$releases\"" else "\"\"")
        }

        create("play") {
            dimension = "distribution"
            // Google Play doesn't allow leading people to pay outside its billing, donations included,
            // so the play build never has "Support Orbit", whatever orbit.supportUrl says.
            buildConfigField("String", "SUPPORT_URL", "\"\"")
            // For the same reason About's "Orbit on the web" opens the app's own page, not the home page
            // with its section for supporting Orbit.
            buildConfigField("String", "WEBSITE_URL", "\"https://orbit.hyuchia.com/android\"")
            // Google Play updates the app, and doesn't allow it to be updated any other way.
            buildConfigField("String", "UPDATES_URL", "\"\"")
            // The Cast receiver TVs present maps with: the site web/build.ts makes, registered with Google
            // Cast (see CONTRIBUTING.md, "Casting to TVs"). Pass it as -Porbit.castReceiverId=… or in ~/.gradle/gradle.properties;
            // without one, the app presents on second screens, and casts the phone's screen.
            buildConfigField("String", "CAST_RECEIVER_ID", "\"${providers.gradleProperty("orbit.castReceiverId").getOrElse("")}\"")
            proguardFile("proguard-play.pro")
        }
    }

    signingConfigs {
        if (uploadKey != null) {
            create("upload") {
                storeFile = uploadKey
                storePassword = signing("storePassword")
                keyAlias = signing("keyAlias")
                keyPassword = signing("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "SOFTWARE_VIDEO_ENCODING", "true")
        }

        release {
            // -Porbit.softwareVideoEncoding=true makes a release that takes the software encoder too, to try it on an emulator.
            buildConfigField("boolean", "SOFTWARE_VIDEO_ENCODING", "${providers.gradleProperty("orbit.softwareVideoEncoding").orNull == "true"}")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")

            // Never the debug key, which anyone can sign with: without the upload key, a release is left unsigned, as
            // F-Droid builds it, and installs nowhere until it's signed.
            signingConfig = if (uploadKey != null) {
                signingConfigs.getByName("upload")
            } else if (providers.gradleProperty("orbit.requireUploadKey").orNull == "true") {
                throw GradleException("orbit: -Porbit.requireUploadKey=true, but there's no upload key at orbit.signing.storeFile (RELEASE.md, step 2).")
            } else {
                logger.warn("orbit: no upload key (orbit.signing.storeFile); release builds are left unsigned.")
                null
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        // For the app's id as a string, below.
        resValues = true
    }

    // Robolectric's tests read the app's merged resources and manifest: its strings, and the activities and receivers it declares.
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            // Robolectric reaches into file descriptors' internals, which JDK 17 and later keep closed without this.
            all { it.jvmArgs("--add-opens=java.base/jdk.internal.access=ALL-UNNAMED") }
        }
    }

    // The build tools add a list of the app's libraries, encrypted so that only Google Play can read it. The Play
    // bundle keeps it, for Play's warnings about libraries; APKs leave it out, since nobody else can read it, and
    // F-Droid can't check a developer's APK against its own build of the source while it's there.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = true
    }
}

// The app's id as a string resource, for what can't take the manifest's placeholder: the shortcuts' intents.
androidComponents {
    onVariants { variant ->
        variant.resValues.put(variant.makeResValueKey("string", "application_id"), variant.applicationId.map { ResValue(it) })
    }
}

// The open-source notices: every library the app ships, and Orbit and the font, which aren't libraries the plugin finds.
// Offline, the plugin takes every license text from config/licenses/ (CONTRIBUTING.md, "The licenses screen"). Online,
// it downloads the texts of the licenses libraries' POMs name, from spdx.org or SPDX's data on GitHub, whichever answers,
// as they are that day: two builds of one commit would differ (F-Droid publishes a version only when its build matches
// the release's APK byte for byte), and a build without a network would list those licenses without their texts.
aboutLibraries {
    offlineMode = true

    collect {
        configPath = file("config")
    }
}

// Both builds run the same code, so the profiles :baselineprofile records for each go into one, in src/main.
baselineProfile {
    mergeIntoMain = true
}

kotlin {
    compilerOptions {
        // Material 3 Expressive and the adaptive layouts are still marked experimental.
        optIn.addAll(
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
            "androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi",
            "androidx.compose.foundation.layout.ExperimentalLayoutApi",
        )
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.core)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.emoji.picker)
    // A sketch's ink drawn a frame or two ahead of the stylus or finger, where it's going, so it keeps up.
    implementation(libs.androidx.input.motionprediction)
    implementation(libs.androidx.glance.appwidget)
    // Glance runs on WorkManager. The version it asks for brings a Room whose rules don't keep
    // WorkManager's database in a minified build, which then can't start.
    implementation(libs.androidx.work.runtime)
    // Keeping maps in a folder follows the app into and out of the foreground.
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.webkit)
    implementation(libs.coil.compose)
    // Animated GIFs and WebPs, played with Android's own ImageDecoder.
    implementation(libs.coil.gif)
    // Pictures from the web, in the details and full screen.
    implementation(libs.coil.network.okhttp)
    // The assistant's requests to the AI makers: HTTPS, server-sent events, nothing else (assistant/MakerHttp.kt).
    implementation(libs.okhttp)
    // Pictures full screen, zoomed and flicked away.
    implementation(libs.telephoto.zoomable.image.coil3)
    implementation(libs.telephoto.flick)
    // Video files played in the app, from maps and the web.
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui.compose)
    implementation(libs.media3.ui.compose.material3)
    // Big videos made smaller on the phone as they come into a map: H.264 and AAC at 1080p, with the phone's own encoder.
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.compose.material3)
    implementation(libs.compose.material3.adaptive)
    implementation(libs.compose.material3.adaptive.layout)
    implementation(libs.compose.material3.adaptive.navigation3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.compose.ui)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.markdown.renderer.m3)
    implementation(libs.aboutlibraries.core)
    implementation(libs.markdown.renderer.coil)
    // QR codes for the address of a presentation in browsers.
    implementation(libs.zxing.core)
    // Installs the baseline profile on first launch when the store didn't, as for downloaded APKs.
    implementation(libs.androidx.profileinstaller)
    baselineProfile(project(":baselineprofile"))
    debugImplementation(libs.compose.ui.tooling)

    // Google Cast, in the play build only: its button and dialogs are built on AppCompat's themes,
    // and find TVs with the media router.
    "playImplementation"(libs.androidx.appcompat)
    "playImplementation"(libs.androidx.mediarouter)
    "playImplementation"(libs.play.services.cast.framework)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // A fake AI maker on the test's own machine: recorded answers, never the network.
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
    testImplementation(libs.icu4j)
    // Android's framework on the JVM, for the tests that need it (see robolectric.properties), and Glance's widget tests.
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.junit)
    testImplementation(libs.androidx.glance.appwidget.testing)
    // Pictures of Home and Settings on a phone and a tablet each way up (ScreensTest), compared with src/test/screenshots/.
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.compose.ui.test.junit4)
    // The empty activity Compose's tests draw in, in debug builds only.
    debugImplementation(libs.compose.ui.test.manifest)

    // The device tests (src/androidTest): the app on a phone, its maps drawn by the phone's own WebView, which
    // they reach through the screen as people do (UiAutomator) and through the app's own parts.
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.uiautomator)
}

// The screens' pictures (ScreensTest): ./gradlew recordRoborazziLibreDebug draws them again, and verifyRoborazziLibreDebug,
// which CI runs, compares the screens with them.
roborazzi {
    outputDir.set(file("src/test/screenshots"))
}

/**
 * Names a unit test still running `limitMinutes` after it started, instead of leaving CI's job to time out with a log
 * that says nothing: it logs the test, and what every thread of the test JVM running it is doing (`jcmd Thread.print`),
 * then stops that JVM, so the build fails there. It watches from the build's process, as Gradle reports each test's
 * start and end, so the tests run as they always did: Robolectric's keep their own thread, which JUnit's `Timeout`
 * would take from them.
 */
class HangingTestWatch(private val limitMinutes: Long) : TestListener {
    @Transient
    private var running: MutableMap<String, Long>? = null

    @Transient
    private var watch: Timer? = null

    override fun beforeSuite(suite: TestDescriptor) {
        if (suite.parent == null) {
            val started = ConcurrentHashMap<String, Long>()
            running = started
            watch = timer("Hanging unit tests", daemon = true, period = 15_000L) { look(started) }
        }
    }

    override fun afterSuite(suite: TestDescriptor, result: TestResult) {
        if (suite.parent == null) {
            watch?.cancel()
        }
    }

    override fun beforeTest(test: TestDescriptor) {
        running?.put("${test.className}.${test.name}", System.nanoTime())
    }

    override fun afterTest(test: TestDescriptor, result: TestResult) {
        running?.remove("${test.className}.${test.name}")
    }

    private fun look(started: MutableMap<String, Long>) {
        val now = System.nanoTime()

        for ((test, start) in started) {
            if (now - start > TimeUnit.MINUTES.toNanos(limitMinutes) && started.remove(test) != null) {
                stop(test)
            }
        }
    }

    // The test JVM is one of this build's own processes; the one running the test names its class in a thread's stack.
    private fun stop(test: String) {
        val log = Logging.getLogger(HangingTestWatch::class.java)
        val className = test.substringBeforeLast('.').substringBefore('[')
        val executors = ProcessHandle.current().descendants().toList().filter { "Gradle Test Executor" in it.info().commandLine().orElse("") }
        val dumps = executors.associateWith { executor -> threads(executor) }
        val hanging = if (executors.size == 1) dumps else dumps.filterValues { className in it }

        if (hanging.isEmpty()) {
            log.error("$test is still running after $limitMinutes min, and no test JVM's threads name it, so none is stopped. Their threads:")
            dumps.values.forEach(log::error)
            return
        }

        log.error("$test is still running after $limitMinutes min: stopping its test JVM. Its threads:")

        for ((executor, dump) in hanging) {
            log.error(dump)
            executor.destroyForcibly()
        }
    }

    private fun threads(executor: ProcessHandle): String {
        val java = File(executor.info().command().orElse("java"))
        val jcmd = java.resolveSibling("jcmd").takeIf { it.exists() }?.path ?: "jcmd"
        val output = File.createTempFile("threads", ".txt")

        try {
            val process = ProcessBuilder(jcmd, executor.pid().toString(), "Thread.print").redirectErrorStream(true).redirectOutput(output).start()

            // A JVM that never reaches a safepoint never answers: its threads go unsaid, and it's stopped all the same.
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return "jcmd ${executor.pid()} Thread.print didn't answer in 30 seconds."
            }

            return output.readText()
        } finally {
            output.delete()
        }
    }
}

// A unit test that hangs fails the build with its name and its threads, after ten minutes, or orbit.unitTestMinutes;
// not with --debug-jvm, where a test waits at a breakpoint as long as it's looked at.
val unitTestMinutes = providers.gradleProperty("orbit.unitTestMinutes").map(String::toLong).orElse(10L)

tasks.withType<Test>().configureEach {
    val minutes = unitTestMinutes

    doFirst {
        val test = this as Test

        if (!test.debugOptions.enabled.get()) {
            test.addTestListener(HangingTestWatch(minutes.get()))
        }
    }
}

// The libraries the release builds ship are locked (gradle.lockfile), so one that's new or changes shows in review as
// a change to the lockfile: the sign to try the release builds on a device, since R8 can break a library that works
// in a debug build (AGENTS.md). After changing a library: ./gradlew :app:dependencies --write-locks
configurations.matching { it.name == "libreReleaseRuntimeClasspath" || it.name == "playReleaseRuntimeClasspath" }.configureEach {
    resolutionStrategy.activateDependencyLocking()
}

/**
 * The languages the app's strings are translated into: each `values-<language>/` in res/ with
 * strings in it, as its qualifier (`es`, `pt-rBR`, `b+sr+Latn`), so adding the folder is all it takes
 * for the build to keep them. `LanguagesTest` checks each has every other part of a language too.
 */
fun translatedLanguages(): List<String> = file("src/main/res").listFiles().orEmpty()
    .filter { folder -> folder.listFiles().orEmpty().any { it.name.startsWith("strings") && it.extension == "xml" } }
    .mapNotNull { Regex("values-([a-z]{2,3}(-r[A-Z]{2})?|b\\+[A-Za-z0-9+]+)").matchEntire(it.name)?.groupValues?.get(1) }
    .sorted()
