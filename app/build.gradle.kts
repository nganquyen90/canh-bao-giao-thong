import java.util.Base64

plugins { id("com.android.application") }

// Địa chỉ gói dữ liệu: mặc định là bản phát hành "data" của chính kho GitHub đang build.
val dataUrl: String = System.getenv("DATA_URL")
    ?: System.getenv("GITHUB_REPOSITORY")?.let { "https://github.com/$it/releases/download/data" }
    ?: ""
val keystore: String? = System.getenv("KEYSTORE_BASE64")?.ifBlank { null }

android {
    namespace = "vn.canhbao"
    compileSdk = 36

    defaultConfig {
        applicationId = "vn.canhbao"
        minSdk = 28 // Android Auto cần Android 9 trở lên
        targetSdk = 36
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0.$versionCode"
        buildConfigField("String", "DATA_URL", "\"$dataUrl\"")
    }
    buildFeatures { buildConfig = true }

    signingConfigs {
        if (keystore != null) create("own") {
            val f = layout.buildDirectory.file("own.jks").get().asFile
            f.parentFile.mkdirs()
            f.writeBytes(Base64.getMimeDecoder().decode(keystore))
            storeFile = f
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEY_PASSWORD") ?: System.getenv("KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        debug { if (keystore != null) signingConfig = signingConfigs.getByName("own") }
        release {
            isMinifyEnabled = false
            if (keystore != null) signingConfig = signingConfigs.getByName("own")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    androidResources { noCompress += "zip" }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "2g"
            // Máy GitHub hay tải lỗi từ Maven Central, nên lấy Android giả lập từ bản sao của Google.
            it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
            it.systemProperty("dataZip", rootProject.file("dist/vn-data.zip").path)
            it.systemProperty("roadsZip", rootProject.file("dist/vn-roads.zip").path)
            it.systemProperty("shots", layout.buildDirectory.dir("shots").get().asFile.path)
        }
    }
}

dependencies {
    implementation("androidx.car.app:app:1.8.0")
    implementation("androidx.car.app:app-projected:1.8.0")
    implementation("androidx.core:core:1.17.0")
    implementation("androidx.work:work-runtime:2.11.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1") // bản mà app-testing 1.8.0 dùng
    testImplementation("androidx.car.app:app-testing:1.8.0")
}
