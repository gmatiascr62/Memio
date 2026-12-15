plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("com.google.gms.google-services") }
android { namespace = "com.memio.notes"; compileSdk = 35
 defaultConfig { applicationId = "com.memio.notes"; minSdk = 26; targetSdk = 35; versionCode = 1; versionName = "1.0" } }
kotlin { jvmToolchain(17) }
dependencies {
    implementation("androidx.core:core:1.13.1")
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-firestore")
    implementation("com.google.firebase:firebase-auth")
}
