plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val permanentStorePath = System.getenv("ANDROID_KEYSTORE_PATH")?.trim()
val permanentStorePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")?.trim()
val permanentKeyAlias = System.getenv("ANDROID_KEY_ALIAS")?.trim()
val permanentKeyPassword = System.getenv("ANDROID_KEY_PASSWORD")?.trim()
val hasPermanentSigning = !permanentStorePath.isNullOrBlank() &&
    !permanentStorePassword.isNullOrBlank() &&
    !permanentKeyAlias.isNullOrBlank() &&
    !permanentKeyPassword.isNullOrBlank()

android {
    namespace = "com.alaseelpro.medicalquality"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.alaseelpro.medicalquality"
        minSdk = 26
        targetSdk = 35
        versionCode = 24
        versionName = "0.1.27"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasPermanentSigning) {
            create("permanent") {
                storeFile = file(permanentStorePath!!)
                storePassword = permanentStorePassword
                keyAlias = permanentKeyAlias
                keyPassword = permanentKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            if (hasPermanentSigning) signingConfig = signingConfigs.getByName("permanent")
        }
        release {
            isMinifyEnabled = false
            if (hasPermanentSigning) signingConfig = signingConfigs.getByName("permanent")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.fragment:fragment-ktx:1.8.6")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.activity:activity-ktx:1.10.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
