import java.util.Base64

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Keystore debug FIXA (Fase 1 — instalar por cima).
//
// Sem ela, cada runner do GitHub gera uma ~/.android/debug.keystore nova
// e o APK muda de assinatura a cada build: o Android recusa instalar por
// cima do APK anterior (INSTALL_FAILED_UPDATE_INCOMPATIBLE) e só aceita
// desinstalando antes. Com a keystore fixa, toda build assina igual.
//
// O binário não vai para o repositório (o conector do GitHub só envia
// arquivos UTF-8): ele está como base64 em app/debug.keystore.b64 e é
// decodificado aqui, em tempo de build, para app/build/debug.keystore
// (pasta de build, fora do repo). Credenciais padrão de debug
// (android/androiddebugkey/android) — keystore de debug não é segredo.
// Fingerprint SHA-256 do certificado: CE:26:21:A5:41:7A:96:4E:DF:FE:89:0A:72:84:9B:59:AA:3E:C4:50:AB:E9:B8:AE:6A:74:0E:DA:D7:A6:EB:F4
val debugKeystoreFile = layout.buildDirectory.file("debug.keystore").get().asFile.apply {
    parentFile.mkdirs()
    if (!exists()) {
        val b64 = file("debug.keystore.b64").readText().replace("\\s".toRegex(), "")
        writeBytes(Base64.getDecoder().decode(b64))
    }
}

android {
    namespace = "br.dev.cleilton.upscaler"
    compileSdk = 35

    defaultConfig {
        applicationId = "br.dev.cleilton.upscaler"
        minSdk = 26
        targetSdk = 35
        // versionCode NÃO usa o número da run do GitHub: isso causou
        // problema de downgrade no HakuX. Sobe manualmente a cada
        // entrega (builds instaladas até aqui têm versionCode <= 4).
        versionCode = 6
        versionName = "0.4.0-recomendado"

        ndk {
            // Fase 0: somente arm64-v8a (aparelho-alvo Red Magic 11 Air).
            abiFilters += "arm64-v8a"
        }

        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
                arguments += "-DANDROID_STL=c++_shared"
            }
        }
    }

    signingConfigs {
        getByName("debug") {
            storeFile = debugKeystoreFile
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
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

    buildFeatures {
        compose = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    ndkVersion = "27.2.12479018"
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.documentfile)

    val bom = libs.androidx.compose.bom
    implementation(platform(bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
}
