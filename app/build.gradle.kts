plugins {
id("com.android.application")
id("org.jetbrains.kotlin.android")
}
val ksFile = file(System.getenv("KEYSTORE_PATH") ?: "release.keystore")
val ksPassword = System.getenv("KEYSTORE_PASSWORD") ?: ""
val ksAlias = System.getenv("KEY_ALIAS") ?: ""
val ksKeyPassword = System.getenv("KEY_PASSWORD") ?: ""
val hasKeystore = ksFile.exists()
android {
namespace = "com.dsa.test02"
compileSdk = 34
defaultConfig {
applicationId = "com.dsa.test02"
minSdk = 26
targetSdk = 34
versionCode = 142
versionName = "1.42"
}
signingConfigs {
if (hasKeystore) {
create("release") {
storeFile = ksFile
storePassword = ksPassword
storeType = "PKCS12"
keyAlias = ksAlias
keyPassword = ksKeyPassword
}
}
}
buildTypes {
debug { if (hasKeystore) signingConfig = signingConfigs.getByName("release") }
release {
isMinifyEnabled = false
if (hasKeystore) signingConfig = signingConfigs.getByName("release")
}
}
compileOptions {
sourceCompatibility = JavaVersion.VERSION_17
targetCompatibility = JavaVersion.VERSION_17
}
kotlinOptions { jvmTarget = "17" }
// 단위 테스트에서 android.graphics.Rect 같은 프레임워크 객체를 값만 담는 용도로 만들 수 있게 합니다.
testOptions { unitTests.isReturnDefaultValues = true }
}
// unit 테스트(순수 코틀린 로직)를 APK 빌드에 묶어 CI에서도 항상 돌게 합니다.
tasks.withType(org.gradle.api.tasks.testing.Test::class.java).configureEach {
    testLogging {
        events("passed", "failed", "skipped")
    }
}

tasks.matching { it.name == "assembleDebug" }.configureEach {
    dependsOn(tasks.matching { it.name == "testDebugUnitTest" })
}

dependencies {
implementation("androidx.core:core-ktx:1.12.0")
implementation("androidx.activity:activity-ktx:1.8.2")
implementation("androidx.appcompat:appcompat:1.7.0")
implementation("com.google.android.material:material:1.12.0")
implementation("com.google.mlkit:text-recognition:16.0.1")
implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
implementation("com.google.mlkit:text-recognition-korean:16.0.1")
implementation("com.google.mlkit:text-recognition-japanese:16.0.1")
implementation("com.google.mlkit:translate:17.0.3")
// v1.40: 오버레이 창을 화면 캡처에서 제외(SKIP_SCREENSHOT)하기 위한 숨은 API 우회 (Apache-2.0)
implementation("org.lsposed.hiddenapibypass:hiddenapibypass:5.1")
    testImplementation("junit:junit:4.13.2")
}
