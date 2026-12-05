plugins {
    kotlin("jvm") version "2.0.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
    id("org.jetbrains.compose") version "1.7.3"
}

group = "com.alaseelpro.amani"
version = "1.0.0"

val appRole = providers.gradleProperty("appRole").orElse("mainHub").get()
require(appRole == "mainHub" || appRole == "branchPos") {
    "appRole must be mainHub or branchPos"
}
val roomSchemaIdentityHash = providers.gradleProperty("roomSchemaIdentityHash").orElse("").get()


val generatedRoleDir = layout.buildDirectory.dir("generated/role/kotlin")
val generateRoleConfig by tasks.registering {
    val outputDir = generatedRoleDir
    inputs.property("appRole", appRole)
    inputs.property("roomSchemaIdentityHash", roomSchemaIdentityHash)
    outputs.dir(outputDir)
    doLast {
        val packageDir = outputDir.get().dir("com/alaseelpro/amani/windows").asFile
        packageDir.mkdirs()
        packageDir.resolve("RoleConfig.kt").writeText(
            """
            package com.alaseelpro.amani.windows

            internal object RoleConfig {
                const val APP_ROLE: String = "$appRole"
                const val ROOM_SCHEMA_IDENTITY_HASH: String = "$roomSchemaIdentityHash"
                val IS_BRANCH_APP: Boolean = APP_ROLE == "branchPos"
                val APP_NAME: String = if (IS_BRANCH_APP) "فرع ارجوان الخير" else "ارجوان الخير"
            }
            """.trimIndent()
        )
    }
}

kotlin {
    jvmToolchain(17)
    sourceSets.named("main") {
        kotlin.srcDir(generatedRoleDir)
    }
}

tasks.named("compileKotlin") {
    dependsOn(generateRoleConfig)
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("org.xerial:sqlite-jdbc:3.47.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.apache.pdfbox:pdfbox:3.0.4")
    @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
    testImplementation(compose.uiTest)
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

compose.desktop {
    application {
        mainClass = "com.alaseelpro.amani.windows.MainKt"

        nativeDistributions {
            targetFormats(org.jetbrains.compose.desktop.application.dsl.TargetFormat.Exe)
            packageName = if (appRole == "branchPos") "ArjwanAlkhairBranch" else "ArjwanAlkhair"
            packageVersion = "1.0.0"

            windows {
                menuGroup = if (appRole == "branchPos") "ArjwanAlkhairBranch" else "ArjwanAlkhair"
                shortcut = true
            }
        }
    }
}
