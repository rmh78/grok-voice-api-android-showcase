import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.example.voiceapitest"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.example.voiceapitest"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            buildConfigField("String", "XAI_API_KEY", javaStringLiteral(debugXaiApiKey()))
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            buildConfigField("String", "XAI_API_KEY", javaStringLiteral(""))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    kotlin {
        compilerOptions {
            jvmTarget = JvmTarget.JVM_11
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.serialization.json)
    implementation(libs.okhttp3)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

fun debugXaiApiKey(): String {
    val fromFile = localXaiApiKey()?.trim()
    if (!fromFile.isNullOrEmpty()) {
        return fromFile
    }
    val fromEnv = System.getenv("XAI_API_KEY")?.let(::stripCrLf)?.trim()
    if (!fromEnv.isNullOrEmpty()) {
        return fromEnv
    }
    return ""
}

fun localXaiApiKey(): String? {
    val propertiesFile = rootProject.file("local.properties")
    if (!propertiesFile.isFile) {
        return null
    }
    val properties = Properties()
    propertiesFile.inputStream().use { input -> properties.load(input) }
    val raw = properties.getProperty("XAI_API_KEY") ?: return null
    return stripCrLf(raw)
}

fun stripCrLf(value: String): String {
    val stripped = StringBuilder()
    for (character in value) {
        if (character != '\r' && character != '\n') {
            stripped.append(character)
        }
    }
    return stripped.toString()
}

fun javaStringLiteral(value: String): String {
    val literal = StringBuilder()
    literal.append('"')
    for (character in value) {
        when (character) {
            '\\' -> literal.append('\\').append('\\')
            '"' -> literal.append('\\').append('"')
            '\r', '\n' -> Unit
            else -> literal.append(character)
        }
    }
    literal.append('"')
    return literal.toString()
}
