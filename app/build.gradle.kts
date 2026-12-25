plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
// build n (0-based): 1.0.0..1.0.10, 1.1.0..1.2.10, 2.0.0 ...
val run = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
val n = run - 1
android {
    namespace = "go.visitor.uno"
    compileSdk = 35
    defaultConfig {
        applicationId = "go.visitor.uno"
        minSdk = 26
        targetSdk = 35
        versionCode = run
        versionName = "${1 + n / 33}.${n / 11 % 3}.${n % 11}"
    }
    signingConfigs { create("v") { storeFile = file("visitor.p12"); storeType = "pkcs12"; storePassword = "visitor123"; keyAlias = "v"; keyPassword = "visitor123" } }
    buildTypes {
        debug { signingConfig = signingConfigs["v"] }
        release { signingConfig = signingConfigs["v"] }
    }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("io.getstream:stream-webrtc-android:1.3.8")
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
}
