plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}
android {
    namespace = "com.sebas.acompanante"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.sebas.acompanante"
        minSdk = 26   // Android 8: canales de notificación y AudioFocusRequest; cubre >95 % de móviles
        targetSdk = 35
        versionCode = 200
        versionName = "2.0.0-debug"
    }
    buildFeatures { compose = true; buildConfig = true }
    // Supabase compartido «Hablamos» (jmsibppfxgotrokgeorm), esquema «acompanante». La clave publicable es PÚBLICA por diseño (RLS protege los datos).
    defaultConfig {
        buildConfigField("String", "SUPABASE_URL", "\"https://jmsibppfxgotrokgeorm.supabase.co\"")
        buildConfigField("String", "SUPABASE_KEY", "\"sb_publishable_0miMq1N3bHRIZBWjs2ZLQw_mPUDjTsQ\"")
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    val canal = "https://35-209-151-232.sslip.io/acompanante"  // URL FIJA (revisión de seguridad): no es editable en Ajustes
    buildTypes {
        debug {
            buildConfigField("String", "CHANNEL_URL", "\"$canal\"")
            manifestPlaceholders["cleartext"] = "false"
        }
        release {
            isMinifyEnabled = false
            buildConfigField("String", "CHANNEL_URL", "\"$canal\"")
            manifestPlaceholders["cleartext"] = "false"
        }
        // SOLO para pruebas con el emulador contra un relé local (http://10.0.2.2). No es un APK para el móvil.
        create("local") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".local"
            buildConfigField("String", "CHANNEL_URL", "\"http://10.0.2.2:8790\"")
            manifestPlaceholders["cleartext"] = "true"
        }
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}
dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    implementation("net.zetetic:sqlcipher-android:4.6.1@aar")
    implementation("androidx.sqlite:sqlite-ktx:2.4.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("androidx.car.app:app:1.7.0")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("org.osmdroid:osmdroid-android:6.1.20")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}
