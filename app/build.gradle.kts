plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

val signingKeyPath = System.getenv("SIGNING_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
val signingStorePass = System.getenv("SIGNING_STORE_PASS")?.takeIf { it.isNotBlank() }
val releaseSigningConfigured = signingKeyPath != null && signingStorePass != null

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
        if (releaseSigningConfigured) {
            create("production") {
                storeFile = file(signingKeyPath!!)
                storePassword = signingStorePass!!
                keyAlias = "workspace-chat"
                keyPassword = storePassword
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            if (releaseSigningConfigured) signingConfig = signingConfigs.getByName("production")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isIncludeAndroidResources = true }
    packaging { jniLibs { useLegacyPackaging = true } }
}

gradle.taskGraph.whenReady {
    val releasePackagingRequested = allTasks.any { task ->
        task.name.contains("Release", ignoreCase = true) &&
            (task.name.startsWith("assemble", ignoreCase = true) ||
                task.name.startsWith("bundle", ignoreCase = true) ||
                task.name.startsWith("package", ignoreCase = true))
    }
    if (releasePackagingRequested && !releaseSigningConfigured) {
        throw GradleException("Release signing is required. Configure SIGNING_KEYSTORE_PATH and SIGNING_STORE_PASS; debug builds do not require them.")
    }
}

dependencies {
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("androidx.core:core:1.13.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    // SSH for the second route (localhost.run). Used only when its switch in Settings is on.
    implementation("com.github.mwiede:jsch:2.28.9")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}

// Robolectric's built-in downloader is refused by Maven Central on some CI runners, which failed every
// Android test. Gradle fetches (and caches) the Android runtime jar instead and Robolectric runs offline.
// These are the Android 14 and 15 runtimes Robolectric 4.14.1 asks for with targetSdk 34 / compileSdk 35;
// update them together with Robolectric or the SDK levels.
// Each jar gets its own configuration: in a shared one Gradle would keep only the newest version.
val robolectricRuntimes = listOf("14-robolectric-10818077-i7", "15-robolectric-12650502-i7").map { version ->
    configurations.detachedConfiguration(dependencies.create("org.robolectric:android-all-instrumented:$version"))
        .apply { isTransitive = false }
}
val robolectricRuntimeDir = layout.buildDirectory.dir("robolectric-runtime")
val copyRobolectricRuntime by tasks.registering(Sync::class) {
    from(robolectricRuntimes)
    into(robolectricRuntimeDir)
}

tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    useJUnit()
    dependsOn(copyRobolectricRuntime)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricRuntimeDir.get().asFile.absolutePath)
}
