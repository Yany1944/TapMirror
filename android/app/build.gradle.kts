import java.util.Properties

plugins {
    id("com.android.application")
}

// Release signing is read from android/keystore.properties (not in git):
//   storeFile=C:/path/to/release.jks
//   storePassword=...
//   keyAlias=...
//   keyPassword=...
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "io.github.yany1944.tapmirror"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.yany1944.tapmirror"
        minSdk = 30
        targetSdk = 35
        versionCode = 13
        versionName = "0.6.0"
    }

    signingConfigs {
        if (keystoreProps.containsKey("storeFile")) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // SSH to the home router, to wake the PC from any network (Wake-on-LAN through ether-wake)
    implementation("com.github.mwiede:jsch:2.28.4")
}
