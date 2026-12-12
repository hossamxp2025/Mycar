plugins {
    id("com.android.library")
    kotlin("android")
}

android {
    namespace = "dev.mycaropen.obd.transport.android"
    compileSdk = 35

    defaultConfig {
        // API 26. BluetoothGatt, the USB host API and java.time are all present from here,
        // and it still covers the head units this is meant to run on.
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":obd:transport"))
}
