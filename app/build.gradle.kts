plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.cid0980.workspacechat"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.cid0980.workspacechat"
        minSdk = 30
        targetSdk = 34
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionName = "1.0.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"
        ndk { abiFilters += "arm64-v8a" }
    }
    signingConfigs {
        create("production") {
            val keyPath = System.getenv("SIGNING_KEYSTORE_PATH") ?: error("Release signing key not configured")
            storeFile = file(keyPath)
            storePassword = System.getenv("SIGNING_STORE_PASS") ?: error("Release signing password not configured")
            keyAlias = "workspace-chat"
            keyPassword = storePassword
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("production")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging { jniLibs { useLegacyPackaging = true } }
}
dependencies { implementation("org.nanohttpd:nanohttpd:2.3.1"); implementation("androidx.core:core:1.13.1"); implementation("androidx.documentfile:documentfile:1.0.1") }
