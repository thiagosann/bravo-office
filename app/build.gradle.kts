import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "br.bravo.leitordocs"
    // A edição de PDF usa a API do Android 17 (API 37) por reflexão: o AGP 8.7 não compila contra a 37.
    compileSdk = 35
    defaultConfig {
        applicationId = "br.bravo.office"
        minSdk = 25
        targetSdk = 35
        versionCode = 3
        versionName = "0.2.1"
        buildConfigField("String", "UPDATE_URL", "\"https://github.com/thiagosann/bravo-office/releases/latest/download/version.json\"")
    }
    // Chave fixa (fora do repo): sem ela, a atualização automática não instala por cima.
    val signProps = Properties().apply {
        val f = file(System.getProperty("user.home") + "/.android/leitor-docs-signing.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    signingConfigs {
        if (signProps.isNotEmpty()) create("app") {
            storeFile = file(signProps.getProperty("storeFile"))
            storePassword = signProps.getProperty("storePassword")
            keyAlias = signProps.getProperty("keyAlias")
            keyPassword = signProps.getProperty("keyPassword")
        }
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("app")?.let { signingConfig = it }
        }
        getByName("debug") { signingConfigs.findByName("app")?.let { signingConfig = it } }
    }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.core:core:1.15.0")
}
