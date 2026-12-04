plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.universal.paymentgateway"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.universal.paymentgateway"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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

tasks.register("copyRootAssetsToDrawable") {
    doLast {
        val drawableDir = file("src/main/res/drawable")
        drawableDir.mkdirs()

        val rootAppIcon = rootProject.file("app_icon.jpg")
        if (rootAppIcon.exists()) {
            rootAppIcon.copyTo(file("src/main/res/drawable/app_icon.jpg"), overwrite = true)
        }

        val rootLoadingScreen = rootProject.file("loading_screen.jpg")
        if (rootLoadingScreen.exists()) {
            rootLoadingScreen.copyTo(file("src/main/res/drawable/loading_screen.jpg"), overwrite = true)
        }

        val headerCandidates = listOf("header_logo.png", "header_logo.jpg", "header_logo.webp")
        val foundHeader = headerCandidates.map { rootProject.file(it) }.firstOrNull { it.exists() }
        if (foundHeader != null) {
            headerCandidates.forEach { name ->
                val oldFile = file("src/main/res/drawable/$name")
                if (oldFile.exists()) oldFile.delete()
            }
            foundHeader.copyTo(file("src/main/res/drawable/${foundHeader.name}"), overwrite = true)
        }
    }
}

tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn("copyRootAssetsToDrawable")
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.cardview:cardview:1.0.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
