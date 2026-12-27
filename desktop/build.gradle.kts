import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.multiplatform)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

compose.desktop {
    application {
        mainClass = "dev.huecoder.md3agent.desktop.MainKt"

        nativeDistributions {
            modules("java.instrument", "jdk.unsupported", "jdk.crypto.ec")
            targetFormats(
                TargetFormat.Msi,
                TargetFormat.Exe,
                TargetFormat.Deb,
                TargetFormat.AppImage,
            )
            packageName = "MD3 Agent"
            packageVersion = "0.9.13"
            description = "MD3 Agent Desktop (Windows & Linux)"
            vendor = "AntikFull"
            copyright = "MD3 Agent"

            windows {
                menuGroup = "MD3 Agent"
                shortcut = true
                perUserInstall = true
                dirChooser = true
            }
            linux {
                packageName = "md3-agent"
                menuGroup = "Utility"
                shortcut = true
            }
        }
    }
}
