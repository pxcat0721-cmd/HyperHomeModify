plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

abstract class LicenseAssets : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val license: RegularFileProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun copyLicense() {
        license.get().asFile.copyTo(output.file("LICENSE").get().asFile, overwrite = true)
    }
}

val localIdentity = File(
    System.getProperty("user.home"),
    "Library/Application Support/OpenMiuiHome/signing/OpenMiuiHome-Release.p12",
)
val configuredStore = providers.environmentVariable("OPENMIUIHOME_KEYSTORE").orNull
val signingStore = when {
    // Actions signs in a separate step after the build and tests succeed.
    providers.environmentVariable("GITHUB_ACTIONS").orNull == "true" -> null
    configuredStore != null -> rootProject.file(configuredStore)
    else -> localIdentity.takeIf { it.isFile }
}

android {
    namespace = "com.miui.home"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.miui.home"
        minSdk = 35
        targetSdk = 36
        versionCode = providers.gradleProperty("home.versionCode").orNull?.toInt() ?: 801031675
        versionName = "8.01.03.1675-open"
    }

    flavorDimensions += "installation"
    productFlavors {
        create("standalone") {
            dimension = "installation"
            applicationId = "io.github.neoruaa.openhome"
            manifestPlaceholders["paletteAuthority"] = "io.github.neoruaa.openhome.wallpaper.palette"
        }
        create("system") {
            isDefault = true
            dimension = "installation"
            manifestPlaceholders["paletteAuthority"] = "com.miui.launcher.wallpaper.palette"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
        create("benchmark") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            proguardFiles("benchmark.pro")
        }
    }

    if (signingStore != null) {
        require(signingStore.isFile) { "OPENMIUIHOME_KEYSTORE must point to an existing keystore" }
        val password = if (configuredStore == null) {
            providers.exec {
                commandLine(
                    "/usr/bin/security", "find-generic-password", "-s", "local.openmiuihome.github-release",
                    "-a", "OpenMiuiHome", "-w",
                )
            }.standardOutput.asText.get().trimEnd()
        } else {
            providers.environmentVariable("OPENMIUIHOME_STORE_PASSWORD").get()
        }
        val projectKey = signingConfigs.create("projectRelease") {
            storeFile = signingStore
            storeType = "PKCS12"
            storePassword = password
            keyAlias = providers.environmentVariable("OPENMIUIHOME_KEY_ALIAS").orElse("OpenMiuiHome").get()
            keyPassword = providers.environmentVariable("OPENMIUIHOME_KEY_PASSWORD").orElse(password).get()
        }
        buildTypes.named("release") { signingConfig = projectKey }
        buildTypes.named("benchmark") { signingConfig = projectKey }
        buildTypes.named("debug") { signingConfig = projectKey }
    }

    buildFeatures {
        aidl = true
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

abstract class FixtureAssets : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val apks: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun bundle() {
        val dir = output.dir("fixtures").get().asFile.apply { mkdirs() }
        val packages = apks.asFileTree.matching { include("**/*.apk") }.files
        check(packages.size == 4)
        for (apk in packages) apk.copyTo(dir.resolve(apk.name), overwrite = true)
    }
}

val benchmarkFixtures = configurations.create("benchmarkFixtures")
val fixtureAssets = tasks.register<FixtureAssets>("bundleBenchmarkFixtures") {
    apks.from(benchmarkFixtures)
}
androidComponents.beforeVariants(androidComponents.selector().withBuildType("benchmark")) {
    if (it.flavorName != "system") it.enable = false
}
androidComponents.onVariants { variant ->
    if (variant.buildType == "benchmark") {
        variant.sources.assets?.addGeneratedSourceDirectory(fixtureAssets, FixtureAssets::output)
    }
    val assets = tasks.register<LicenseAssets>("bundle${variant.name.replaceFirstChar { it.uppercase() }}License") {
        license.set(rootProject.layout.projectDirectory.file("LICENSE"))
    }
    variant.sources.assets?.addGeneratedSourceDirectory(assets, LicenseAssets::output)
}

dependencies {
    add(benchmarkFixtures.name, project(mapOf("path" to ":fixtures", "configuration" to "fixtureApks")))
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.palette:palette:1.1.0")
    val miuix = "0.9.5-rc06"
    implementation("top.yukonga.miuix.kmp:miuix-ui-android:$miuix")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:$miuix")
    implementation("top.yukonga.miuix.kmp:miuix-glass-android:$miuix")
    implementation("top.yukonga.miuix.kmp:miuix-icons-symbol-android:$miuix")
    implementation("io.github.kyant0:shapes:1.2.1")
    implementation("io.github.kyant0:capsule:2.1.4")
    implementation("com.airbnb.android:lottie-compose:6.7.1")
    implementation("com.caverock:androidsvg-aar:1.4")
    implementation("io.grpc:grpc-binder:1.86.0")
    implementation("com.google.protobuf:protobuf-javalite:3.25.8")
    testImplementation("junit:junit:4.13.2")
}
