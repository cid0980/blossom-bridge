plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.cid0980.workspacechat"
    compileSdk = 35
    defaultConfig { applicationId = "com.cid0980.workspacechat"; minSdk = 30; targetSdk = 34; versionCode = 1; versionName = "0.1.0"; ndk { abiFilters += "arm64-v8a" } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging { jniLibs { useLegacyPackaging = true } }
}
dependencies { implementation("org.nanohttpd:nanohttpd:2.3.1") }
