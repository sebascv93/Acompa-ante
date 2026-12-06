import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}
android {
    namespace = "com.sebas.acompanante"
    compileSdk = 37   // Android 17 (plataforma android-37.0)
    defaultConfig {
        applicationId = "com.sebas.acompanante"
        minSdk = 26   // Android 8: canales de notificación y AudioFocusRequest; cubre >95 % de móviles
        targetSdk = 37   // Android 17 (móvil de pruebas: Galaxy Z Fold, One UI 9)
        versionCode = 220
        versionName = "2.2.1-onboarding"
    }
    buildFeatures { compose = true; buildConfig = true }
    // Supabase compartido «Hablamos» (jmsibppfxgotrokgeorm), esquema «acompanante». La clave publicable es PÚBLICA por diseño (RLS protege los datos).
    defaultConfig {
        buildConfigField("String", "SUPABASE_URL", "\"https://jmsibppfxgotrokgeorm.supabase.co\"")
        // Chat «Asistente» por Supabase (PR #1 del bot). false hasta que Sebas apruebe y se aplique la migración v3 del chat.
        buildConfigField("boolean", "ASISTENTE_SERVIDOR", (project.findProperty("asistenteServidor") ?: "false").toString())
        buildConfigField("String", "SUPABASE_KEY", "\"sb_publishable_0miMq1N3bHRIZBWjs2ZLQw_mPUDjTsQ\"")
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    // Firma de las APK de prueba: clave PROPIA y persistente, FUERA del repo (para instalar encima sin perder datos).
    // Se activa con la propiedad Gradle «acompananteFirma» (p. ej. en ~/.gradle/gradle.properties) que apunta a un
    // keystore.properties con storeFile, storePassword, keyAlias y keyPassword. Sin ella (CI), se usa la clave debug estándar.
    val firmaProps = (findProperty("acompananteFirma") as String?)?.let { file(it) }?.takeIf { it.isFile }
        ?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }
    signingConfigs {
        if (firmaProps != null) create("pruebas") {
            storeFile = file(firmaProps.getProperty("storeFile"))
            storePassword = firmaProps.getProperty("storePassword")
            keyAlias = firmaProps.getProperty("keyAlias")
            keyPassword = firmaProps.getProperty("keyPassword")
        }
    }
    val canal = "https://35-209-151-232.sslip.io/acompanante"  // URL FIJA (revisión de seguridad): no es editable en Ajustes
    buildTypes {
        debug {
            if (firmaProps != null) signingConfig = signingConfigs.getByName("pruebas")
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
    testOptions { unitTests.isReturnDefaultValues = true; unitTests.isIncludeAndroidResources = true }
}
tasks.withType<Test>().configureEach {
    // Las capturas solo se generan si se pide (-Pcapturas); así la CI y los tests normales no dependen de Robolectric nativo.
    if (!project.hasProperty("capturas")) exclude("**/CapturasTest*")
    systemProperty("capturas.dir", layout.buildDirectory.dir("capturas").get().asFile.absolutePath)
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
    implementation("androidx.fragment:fragment-ktx:1.8.5")   // FragmentActivity actual para BiometricPrompt
    implementation("androidx.compose.material3:material3-window-size-class")   // plegables: WindowSizeClass
    implementation("org.osmdroid:osmdroid-android:6.1.20")
    testImplementation("junit:junit:4.13.2")
    // Capturas de pantalla en la JVM (Robolectric, gráficos nativos): ./gradlew :app:testDebugUnitTest -Pcapturas
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}
