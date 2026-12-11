plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.devbao.folioagent.todo"
    compileSdk {
        version = release(37)
    }
    defaultConfig {
        // pluginId 必须等于 applicationId，Host 用它作插件的主键。
        applicationId = "com.devbao.folioagent.todo"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }
    buildFeatures {
        aidl = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(libs.json)
}
