plugins { id("com.android.application") }
// The default is visible to Morphe builds that only recognize the upstream package.
val sideBySide = providers.gradleProperty("sideBySide").map(String::toBoolean).orElse(false).get()
android {
    namespace = "app.morphe.jam.companion"
    compileSdk = 36
    if (sideBySide) sourceSets["main"].java.srcDir("src/sideBySide/java")
    defaultConfig { applicationId = if (sideBySide) "io.github.anwarulislam.jamlayer" else "app.morphe.jam.companion"; minSdk = 26; targetSdk = 37; versionCode = 12; versionName = "1.3.0-internet"; testInstrumentationRunner = "app.morphe.jam.companion.DeviceScenario" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_11; targetCompatibility = JavaVersion.VERSION_11 }
    signingConfigs {
        create("release") {
            val storePath = System.getenv("JAM_KEYSTORE_PATH")
            if (!storePath.isNullOrBlank()) storeFile = file(storePath)
            storePassword = System.getenv("JAM_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("JAM_KEY_ALIAS")
            keyPassword = System.getenv("JAM_KEY_PASSWORD")
        }
    }
    buildTypes.getByName("release") { signingConfig = signingConfigs.getByName("release") }
    testOptions { unitTests.isReturnDefaultValues = true }
}
dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.83")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("org.json:json:20240303")
}
