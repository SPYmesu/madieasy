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
    // При OOM JVM живёт дальше с мёртвыми потоками, а docker перезапускает
    // контейнер только по выходу процесса: бот висел бы unhealthy до ручного
    // рестарта. С флагом процесс выходит, и restart: unless-stopped поднимает его.
    applicationDefaultJvmArgs = listOf("-XX:+ExitOnOutOfMemoryError")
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

    // Рендер Markdown → HTML для новостей
    implementation(libs.commonmark)
    implementation(libs.commonmark.ext.gfm.tables)

    // Настройки уведомлений бота – Postgres
    implementation(libs.postgresql)

    // Ktor client (для MADI + Telegram-бота)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.logging)

    // Модель эмбеддингов помощника и поиска по базе знаний
    implementation(libs.onnxruntime)

    // Логирование – JSON-line энкодер, чтобы сборщики логов разбирали структурированные поля
    // без regex.
    implementation(libs.logback.classic)
    implementation(libs.logstash.logback.encoder)

    testImplementation(libs.kotlin.test)
    // Настоящий Postgres без Docker: переклички держатся на блокировках и уникальном индексе, подменой их не проверить.
    testImplementation(libs.embedded.postgres)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.client.content.negotiation)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.ktor.serialization.json)
}

// ---- Генерация ассетов webapp на этапе сборки ----
val webappGeneratedDir = layout.projectDirectory.dir("../webapp/assets/generated")

val generateWebappAssets = tasks.register<JavaExec>("generateWebappAssets") {
    group = "build"
    description = "Generate i18n.json, theme.json, version.json from shared Kotlin sources"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("su.spyme.madieasy.server.tools.GenerateWebappAssetsKt")
    args = listOf(
        webappGeneratedDir.asFile.absolutePath,
        providers.gradleProperty("madieasyVersion").get(),
    )
    dependsOn(tasks.named("classes"))
    outputs.dir(webappGeneratedDir)
}

tasks.named("processResources") {
    finalizedBy(generateWebappAssets)
}

// ---- Инструменты для indoor-навигации ----
tasks.register<JavaExec>("dumpRoomNames") {
    group = "navigation"
    description = "Качает расписания всех групп МАДИ и пишет уникальные lesson.room с разбивкой по статусу резолва"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("su.spyme.madieasy.server.tools.DumpRoomNamesKt")
    args = listOf(layout.buildDirectory.dir("room-inventory").get().asFile.absolutePath)
    dependsOn(tasks.named("classes"))
}

tasks.register<JavaExec>("navCheckData") {
    group = "navigation"
    description = "Проверяет согласованность данных indoor-навигации (graphs/*.json, campus.json, aliases.json, SVG)"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("su.spyme.madieasy.server.tools.NavCheckDataKt")
    val defaultSvg = rootProject.layout.projectDirectory.dir("webapp/assets/floors").asFile.absolutePath
    val dataPath = providers.gradleProperty("navData")
    val svgPath = providers.gradleProperty("navSvg").orElse(defaultSvg)
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(dataPath.orNull ?: throw GradleException("Укажи -PnavData=<каталог nav-data>"), svgPath.get())
    })
    dependsOn(tasks.named("classes"))
    // Чтобы CI мог завалить сборку при невалидных данных.
    isIgnoreExitValue = false
}

// ---- Помощник: модель эмбеддингов лежит вне git, см. tools/assistant-model ----
val assistantModel = providers.gradleProperty("assistantModel")

tasks.register<JavaExec>("knowledgeEval") {
    group = "verification"
    description = "Сравнивает поиск по базе знаний с моделью и без неё: -Pkb=<каталог> -PassistantModel=<каталог>"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("su.spyme.madieasy.server.tools.KnowledgeEvalKt")
    val kb = providers.gradleProperty("kb")
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(kb.orNull ?: throw GradleException("Укажи -Pkb"), assistantModel.orNull ?: throw GradleException("Укажи -PassistantModel"))
    })
    dependsOn(tasks.named("classes"))
}

tasks.test {
    // Без модели тесты смысла пропускаются, остальное проверяется всегда.
    systemProperty("assistant.model", assistantModel.getOrElse(""))
}

tasks.named("run") {
    dependsOn(generateWebappAssets)
}

tasks.named("installDist") {
    dependsOn(generateWebappAssets)
}
