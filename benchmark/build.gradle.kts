plugins {
    alias(libs.plugins.android.test)
}

android {
    namespace = "io.github.hagosalema.lazycanvas.benchmark"
    compileSdk = 37

    defaultConfig {
        // Macrobenchmark needs a profileable/debuggable target, which means API 24+
        // here and API 29+ for the most useful trace data.
        minSdk = 24
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        // Only the benchmark build type is meaningful; it must match the
        // build type of the same name in :sample.
        create("benchmark") {
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    targetProjectPath = ":sample"
    experimentalProperties["android.experimental.self-instrumenting"] = true
}

dependencies {
    implementation(libs.androidx.benchmark.macro.junit4)
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.uiautomator)
    implementation(libs.junit)
}

androidComponents {
    beforeVariants(selector().all()) {
        // Keep only the benchmark variant; debug/release variants of a test
        // module have nothing to measure.
        it.enable = it.buildType == "benchmark"
    }
}
