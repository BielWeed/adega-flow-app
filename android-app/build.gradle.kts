import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.security.interfaces.ECPublicKey
import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

fun publicBuildValue(name: String): String = providers.environmentVariable(name).orElse("").get()
fun javaLiteral(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\""
val publicSupabaseKey = publicBuildValue("BARBER_FLOW_PUBLIC_SUPABASE_KEY")
require(publicSupabaseKey.isEmpty() || (publicSupabaseKey.startsWith("sb_publishable_") && publicSupabaseKey.length in 16..1024 && publicSupabaseKey.none { it.isWhitespace() })) {
    "BARBER_FLOW_PUBLIC_SUPABASE_KEY must be a public sb_publishable_ key."
}
val publicLicenseKeys = publicBuildValue("BARBER_FLOW_LICENSE_KEYS_JSON").let { raw ->
    if (raw.isEmpty()) "" else try {
        require(raw.length <= 16_384)
        val values = groovy.json.JsonSlurper().parseText(raw) as Map<*, *>
        require(values.size in 1..16)
        val curve = AlgorithmParameters.getInstance("EC").apply {
            init(ECGenParameterSpec("secp256r1"))
        }.getParameterSpec(ECParameterSpec::class.java)
        val canonical = values.entries.associate { (id, value) ->
            require(id is String && id.length in 1..128 && value is String)
            val key = KeyFactory.getInstance("EC").generatePublic(
                X509EncodedKeySpec(Base64.getDecoder().decode(value))) as ECPublicKey
            require(key.params.curve == curve.curve && key.params.generator == curve.generator && key.params.order == curve.order && key.params.cofactor == curve.cofactor)
            id to Base64.getEncoder().encodeToString(key.encoded)
        }
        groovy.json.JsonOutput.toJson(canonical)
    } catch (_: Exception) {
        throw GradleException("BARBER_FLOW_LICENSE_KEYS_JSON must contain only kid -> base64 SPKI public EC P-256 keys.")
    }
}

android {
    namespace = "com.barberflow.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.barberflow.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "SUPABASE_URL", javaLiteral(publicBuildValue("BARBER_FLOW_SUPABASE_URL")))
        buildConfigField("String", "SUPABASE_PUBLIC_KEY", javaLiteral(publicSupabaseKey))
        buildConfigField("String", "LICENSE_KEYS_JSON", javaLiteral(publicLicenseKeys))
    }
    buildFeatures { compose = true; buildConfig = true }
    buildTypes {
        release { isMinifyEnabled = false; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}
