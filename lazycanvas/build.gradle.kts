import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.dokka)
    alias(libs.plugins.maven.publish)
}

android {
    namespace = "io.github.hagosalema.lazycanvas"
    // 37 is the floor imposed by androidx.core 1.19+, which Compose depends on.
    compileSdk = 37

    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // Required by Robolectric, which runs the Compose UI tests host-side so
        // culling behaviour is verified in CI without a device.
        unitTests.isIncludeAndroidResources = true
    }
}

// AGP 9 compiles Kotlin itself, but the KGP `kotlin` extension is still the
// place to configure it — the plugin just must not be applied explicitly.
kotlin {
    // Every public declaration needs an explicit visibility modifier and return
    // type. Non-negotiable for a library: it makes accidental public API
    // impossible to add by omission.
    explicitApi()

    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }

    // TODO(M6): wire up public-ABI tracking before the API freeze. Neither
    //  option works today under AGP 9's built-in Kotlin: the standalone
    //  binary-compatibility-validator plugin registers no tasks (it keys off the
    //  Kotlin plugin being applied), and KGP's experimental `abiValidation`
    //  fails with "provider has no value" because its Android variant wiring is
    //  incomplete. Re-evaluate both when the API surface actually needs freezing.
}

dependencies {
    api(platform(libs.androidx.compose.bom))
    api(libs.androidx.compose.foundation)
    api(libs.androidx.compose.ui)
    // Declared explicitly rather than leaned on transitively through foundation:
    // the camera animation API exposes AnimationSpec in its public signature.
    api(libs.androidx.compose.animation.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.robolectric)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

mavenPublishing {
    publishToMavenCentral()

    // Signing is only wired up when the key is actually present, so
    // `publishToMavenLocal` works on a machine with no GPG setup.
    if (providers.gradleProperty("signingInMemoryKey").isPresent) {
        signAllPublications()
    }

    coordinates(
        groupId = providers.gradleProperty("GROUP").get(),
        artifactId = "lazycanvas",
        version = providers.gradleProperty("VERSION_NAME").get(),
    )

    pom {
        name.set("LazyCanvas")
        description.set(
            "A virtualized, infinitely pannable and zoomable 2D canvas for " +
                "Jetpack Compose. Renders arbitrary composable content with " +
                "viewport culling, level-of-detail, and node connections.",
        )
        inceptionYear.set("2026")
        url.set("https://github.com/HagosAlema/LazyCanvas")

        licenses {
            license {
                name.set("The Apache License, Version 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
            }
        }
        developers {
            developer {
                id.set("hagosalema")
                name.set("Hagos Alema")
                url.set("https://github.com/HagosAlema")
            }
        }
        scm {
            url.set("https://github.com/HagosAlema/LazyCanvas")
            connection.set("scm:git:git://github.com/HagosAlema/LazyCanvas.git")
            developerConnection.set("scm:git:ssh://git@github.com/HagosAlema/LazyCanvas.git")
        }
    }
}
