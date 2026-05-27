import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

application {
    mainClass.set("su.spyme.madieasy.server.MainKt")
}

dependencies {
    implementation(projects.shared)

    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.datetime)
    implementation(libs.kotlinx.coroutines.core)

    // Ktor-сервер
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.server.cors)
    implementation(libs.ktor.server.compression)
    implementation(libs.ktor.server.call.logging)
    implementation(libs.ktor.server.default.headers)
    implementation(libs.ktor.server.cache.headers)
    implementation(libs.ktor.server.metrics.micrometer)
    implementation(libs.ktor.server.rate.limit)
    implementation(libs.ktor.serialization.json)

    // Метрики
    implementation(libs.micrometer.registry.prometheus)

    // Ktor client (для MADI + Telegram-бота)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.cio)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.client.logging)

    // Логирование — JSON-line энкодер, чтобы Loki разбирали структурированные поля
    // без regex. Формат STDOUT переключается по env LOG_FORMAT (text|json).
    implementation(libs.logback.classic)
    implementation(libs.logstash.logback.encoder)

    testImplementation(libs.kotlin.test)
}

// ---- Генерация ассетов webapp на этапе сборки ----
val webappGeneratedDir = layout.projectDirectory.dir("../webapp/assets/generated")

val generateWebappAssets = tasks.register<JavaExec>("generateWebappAssets") {
    group = "build"
    description = "Generate i18n.json, theme.json, version.json from shared Kotlin sources"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("su.spyme.madieasy.server.tools.GenerateWebappAssetsKt")
    args = listOf(webappGeneratedDir.asFile.absolutePath)
    dependsOn(tasks.named("classes"))
    outputs.dir(webappGeneratedDir)
}

tasks.named("processResources") {
    finalizedBy(generateWebappAssets)
}

tasks.named("run") {
    dependsOn(generateWebappAssets)
}

tasks.named("installDist") {
    dependsOn(generateWebappAssets)
}
