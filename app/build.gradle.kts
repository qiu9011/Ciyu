import org.jetbrains.kotlin.gradle.dsl.JvmTarget
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace="io.github.qiu9011.ciyu"
    compileSdk=37
    compileSdkMinor=1
    defaultConfig {
        applicationId="io.github.qiu9011.ciyu"
        minSdk=31
        targetSdk=37
        versionCode=4
        versionName="0.3.1-alpha"
        testInstrumentationRunner="io.github.qiu9011.ciyu.DeviceCheck"
        ndk { abiFilters += listOf("arm64-v8a","x86_64") }
    }
    buildTypes {
        debug { applicationIdSuffix=if(providers.gradleProperty("probe").isPresent) ".probe" else ".debug" }
        release {
            isMinifyEnabled=true
            isShrinkResources=true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"),"proguard-rules.pro")
        }
        // Local installable alpha builds. Release signing remains separate.
        val preview=create("preview"){
            initWith(getByName("release"))
            signingConfig=signingConfigs.getByName("debug")
            matchingFallbacks+=listOf("release")
        }
        create("salt"){
            initWith(preview)
            matchingFallbacks+=listOf("release")
        }
    }
    buildFeatures { compose=true; buildConfig=true }
    compileOptions {
        sourceCompatibility=JavaVersion.VERSION_21
        targetCompatibility=JavaVersion.VERSION_21
    }
}
// Local build only, for a player that insists on this legacy package and component.
androidComponents {
    onVariants(selector().withBuildType("salt")) {
        it.applicationId.set("com.xjcheng.musictageditor")
    }
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_21) } }
dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("androidx.collection:collection-ktx:1.7.0")
    implementation("androidx.tracing:tracing:2.0.5")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.13.0")
    implementation("io.github.kyant0:taglib:1.0.6")
    testImplementation("junit:junit:4.13.2")
}
