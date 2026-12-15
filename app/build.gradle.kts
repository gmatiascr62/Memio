plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("com.google.gms.google-services") }

// La clave de firma llega por variables de entorno (secretos de GitHub); nunca se guarda en el repo.
val keystorePath: String? = System.getenv("NOOTI_KEYSTORE")

android {
    namespace = "com.memio.notes"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.memio.notes"
        minSdk = 26
        targetSdk = 36
        // Google Play exige un número de versión mayor en cada subida.
        versionCode = System.getenv("NOOTI_VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = System.getenv("NOOTI_VERSION_NAME") ?: "1.0"
    }
    signingConfigs {
        if (keystorePath != null) {
            create("upload") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("NOOTI_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("NOOTI_KEY_ALIAS")
                keyPassword = System.getenv("NOOTI_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            if (keystorePath != null) signingConfig = signingConfigs.getByName("upload")
        }
    }
}
kotlin { jvmToolchain(17) }
dependencies {
    implementation("androidx.core:core:1.13.1")
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-firestore")
    implementation("com.google.firebase:firebase-auth")
}
