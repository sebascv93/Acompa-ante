// app/build.gradle.kts (fragmentos)
android {
    compileSdk = 35
    defaultConfig {
        minSdk = 26          // AudioFocusRequest y NotificationChannel; si Byte usa <26 hay que usar androidx.media
        targetSdk = 35       // (34+ activa las reglas de foregroundServiceType)
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isReturnDefaultValues = true }
}
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.core:core-ktx:1.13.1")   // NotificationCompat, ServiceCompat, ContextCompat

    testImplementation("junit:junit:4.13.2")
    // opcional si se añaden tests de corrutinas:
    // testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}
