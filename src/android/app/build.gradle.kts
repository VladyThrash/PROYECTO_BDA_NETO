plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.example.neto_android"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.neto_android"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Pruebas en teléfono físico por Wi-Fi: "http://<IP_DE_TU_LAPTOP>:8080/"
        // buildConfigField("String", "BASE_URL", "\"http://172.26.127.7:8080/\"")
        buildConfigField("String", "BASE_URL", "\"http://localhost:8080/\"")
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.swiperefreshlayout)
    implementation(libs.material)

    // Corrutinas y cliente REST (Retrofit + Gson + OkHttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.retrofit)
    implementation(libs.retrofit.converter.gson)
    implementation(libs.okhttp.logging)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}