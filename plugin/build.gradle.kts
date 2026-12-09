plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// ---------------------------------------------------------------------------
// Single source of truth for versions. The export plugin (GDScript) declares
// the same Maven coordinates so Godot adds them to the game's Gradle build;
// `syncExportScripts` substitutes them into the script when packaging.
// ---------------------------------------------------------------------------
val pluginName = "DunkBlastAdMob"
val pluginPackageName = "com.belialgames.dunkblast.admob"
val godotVersion = "4.7.2.stable"
val playServicesAdsVersion = "25.5.0"
val umpVersion = "4.0.0"
val firebaseAnalyticsVersion = "24.0.0"

android {
    namespace = pluginPackageName
    compileSdk = 36

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        minSdk = 24
        manifestPlaceholders["godotPluginName"] = pluginName
        manifestPlaceholders["godotPluginPackageName"] = pluginPackageName
        buildConfigField("String", "GODOT_PLUGIN_NAME", "\"$pluginName\"")
        setProperty("archivesBaseName", pluginName)
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    // Provided by the Godot app at runtime: never bundle it.
    compileOnly("org.godotengine:godot:$godotVersion")

    // compileOnly as well: AARs do not carry transitive dependencies, so the
    // export plugin injects these into the game's Gradle build instead.
    compileOnly("com.google.android.gms:play-services-ads:$playServicesAdsVersion")
    compileOnly("com.google.android.ump:user-messaging-platform:$umpVersion")
    compileOnly("com.google.firebase:firebase-analytics:$firebaseAnalyticsVersion")
}

// ---------------------------------------------------------------------------
// Packaging: builds dist/addons/DunkBlastAdMob/ ready to copy into a Godot project.
// ---------------------------------------------------------------------------
val addonDir = rootProject.layout.projectDirectory.dir("dist/addons/$pluginName")

val copyDebugAARToAddons by tasks.registering(Copy::class) {
    description = "Copies the debug AAR into the addon folder"
    from("build/outputs/aar")
    include("$pluginName-debug.aar")
    into(addonDir.dir("bin/debug"))
}

val copyReleaseAARToAddons by tasks.registering(Copy::class) {
    description = "Copies the release AAR into the addon folder"
    from("build/outputs/aar")
    include("$pluginName-release.aar")
    into(addonDir.dir("bin/release"))
}

val syncExportScripts by tasks.registering(Copy::class) {
    description = "Copies the editor/export scripts into the addon folder, filling in versions"
    from("export_scripts_template")
    into(addonDir)
    val tokens = mapOf(
        "PLUGIN_NAME" to pluginName,
        "PLAY_SERVICES_ADS_VERSION" to playServicesAdsVersion,
        "UMP_VERSION" to umpVersion,
        "FIREBASE_ANALYTICS_VERSION" to firebaseAnalyticsVersion,
    )
    inputs.properties(tokens)
    filesMatching("**/*.gd") {
        filter { line -> tokens.entries.fold(line) { acc, (k, v) -> acc.replace("@$k@", v) } }
    }
}

tasks.named("assemble").configure {
    finalizedBy(copyDebugAARToAddons, copyReleaseAARToAddons, syncExportScripts)
}

tasks.named<Delete>("clean").configure {
    delete(addonDir)
}
