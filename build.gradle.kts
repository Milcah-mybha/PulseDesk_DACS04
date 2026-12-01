import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.0.21"
    id("org.jetbrains.compose") version "1.7.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.8.1")
    implementation("org.json:json:20240303")
    implementation("org.xerial:sqlite-jdbc:3.45.1.0")
    implementation(platform("org.springframework.boot:spring-boot-dependencies:3.2.5"))
    implementation(project(":server"))

    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}

compose.desktop {
    application {
        mainClass = "com.pulsedesk.MainKt"
        jvmArgs(
            "-Dawt.useSystemAAFontSettings=on",
            "-Dswing.aatext=true"
        )
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb, TargetFormat.Rpm)
            packageName = "PulseDesk"
            packageVersion = "1.0.0"
            description = "PulseDesk - Enterprise Support Hub"
            copyright = "© 2026 PulseDesk"
        }
    }
}
