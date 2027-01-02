import com.android.build.api.artifact.SingleArtifact

plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.neoruaa.fixture"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        minSdk = 35
        targetSdk = 36
    }
    // Keep per-build SDK reporting metadata out of these local-only inputs.
    dependenciesInfo { includeInApk = false }
    flavorDimensions += "slot"
    productFlavors {
        for (slot in listOf("a", "b", "c", "d")) {
            create(slot) {
                dimension = "slot"
                applicationId = "io.github.neoruaa.fixture.$slot"
            }
        }
    }
    buildTypes.named("release") {
        signingConfig = signingConfigs.getByName("debug")
        // The launcher records the revision. Identical fixtures must match across commits.
        vcsInfo.include = false
    }
}

val fixtureApks = configurations.create("fixtureApks") {
    isCanBeConsumed = true
    isCanBeResolved = false
}
androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    artifacts.add(fixtureApks.name, variant.artifacts.get(SingleArtifact.APK))
}
