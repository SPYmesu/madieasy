import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeLink
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties

fun generateBuildNumber(): String {
    val timestamp = SimpleDateFormat("ddMMyyyyHHmm", Locale.US).format(Date())
    val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
    val random = (1..6).map { chars.random() }.joinToString("")
    return "$timestamp-$random"
}

val buildNumber: String = generateBuildNumber()

// Единый источник версии для versionName, BuildInfo и version.json webapp'а.
val appVersionName: String = providers.gradleProperty("madieasyVersion").get()

// URL вебаппа indoor-навигации. По умолчанию — продакшен; для тестов
// на телефоне через локальную сеть положи `nav.url=http://192.168.x.x:8080`
// в `local.properties` (или передай `-Pnav.url=…` на gradle).
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) FileInputStream(f).use { load(it) }
}
val navWebappUrl: String = localProps.getProperty("nav.url")?.takeIf { it.isNotBlank() }
    ?: (project.findProperty("nav.url") as? String)?.takeIf { it.isNotBlank() }
    ?: "https://madieasy.spyme.su"

// Release-сборка уходит студентам: локальный сервер из `nav.url` им
// недоступен, и навигация в приложении просто не появится.
gradle.taskGraph.whenReady {
    if (!navWebappUrl.startsWith("https://") && allTasks.any { it.project == project && it.name.contains("Release") }) {
        throw GradleException("nav.url=$navWebappUrl — в release-сборку нужен https-адрес. Закомментируй nav.url в local.properties.")
    }
}

// URL основного вебаппа (новости и прочие webapp-фичи в WebView). Всегда
// продакшен по умолчанию — НЕ завязан на `nav.url`, иначе локальный
// dev-адрес навигации ломает новости на телефоне. Свой override —
// `webapp.url` в local.properties, только если реально нужно гонять весь
// вебапп локально.
val webappUrl: String = localProps.getProperty("webapp.url")?.takeIf { it.isNotBlank() }
    ?: (project.findProperty("webapp.url") as? String)?.takeIf { it.isNotBlank() }
    ?: "https://madieasy.spyme.su"

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

kotlin {
    androidTarget {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
    }

    listOf(
        iosX64(),
        iosArm64(),
        iosSimulatorArm64()
    ).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "ComposeApp"
            isStatic = false
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.shared)

            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(libs.compose.material.icons.core)
            implementation(compose.ui)
            implementation(compose.components.resources)

            implementation(libs.lifecycle.viewmodel.compose)
            implementation(libs.navigation.compose)
            implementation(libs.androidx.datastore.preferences)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.datetime)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.logging)
        }

        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }

        androidMain.dependencies {
            implementation(libs.androidx.core.ktx)
            implementation(libs.androidx.activity.compose)
            implementation(libs.androidx.appcompat)
            implementation(libs.androidx.glance.appwidget)
            // Функции приложения для системного ассистента (Gemini), assistant/MadiAppFunctions.kt.
            implementation(libs.androidx.appfunctions)
            implementation(libs.ktor.client.okhttp)
            // Направляет вывод SLF4J (Ktor client, OkHttp, kotlinx) в android.util.Log
            // чтобы запросы/ответы HttpClient и трейсы исключений были видны в logcat
            // с именем логгера в качестве тега. Без этого Ktor откатывается на свой
            // NO-OP-провайдер, и ошибки TLS/подключения не видны при отладке.
            implementation(libs.slf4j.android)
        }

        androidUnitTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
        }

        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
    }
}

// Читаем конфиг подписи релиза из keystore.properties (не хранится в VCS).
// Откатывается на null, если файла нет — релизные задачи тогда падают явно,
// а debug-сборки продолжают работать с дефолтным debug-keystore.
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        FileInputStream(keystorePropertiesFile).use { load(it) }
    }
}

android {
    namespace = "su.spyme.madieasy"
    // 37 – минимум для androidx.appfunctions; targetSdk поднимается отдельно.
    compileSdk = 37

    defaultConfig {
        applicationId = "su.spyme.madieasy"
        minSdk = 28
        targetSdk = 35
        versionCode = 27
        versionName = appVersionName
    }

    signingConfigs {
        create("release") {
            val storeFilePath = keystoreProperties.getProperty("storeFile")
            if (storeFilePath != null) {
                storeFile = rootProject.file(storeFilePath)
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Используем подпись релиза только когда есть keystore.properties.
            // Без него ./gradlew assembleDebug всё равно работает; bundleRelease упадёт явно.
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
}

// KSP генерирует из @AppFunctionServiceEntryPoint сервис и XML-схему функций.
dependencies {
    add("kspAndroid", libs.androidx.appfunctions.compiler)
}

// Генерируем номер сборки как Kotlin-файл, доступный из commonMain
val generatedDir = layout.buildDirectory.dir("generated/buildinfo/kotlin")
val generateBuildInfo = tasks.register("generateBuildInfo") {
    val outDir = generatedDir.get().asFile.resolve("su/spyme/madieasy")
    outputs.dir(generatedDir)
    inputs.property("appVersionName", appVersionName)
    inputs.property("navWebappUrl", navWebappUrl)
    inputs.property("webappUrl", webappUrl)
    doLast {
        outDir.mkdirs()
        outDir.resolve("BuildInfo.kt").writeText(
            """
            package su.spyme.madieasy

            object BuildInfo {
                const val VERSION_NAME = "$appVersionName"
                const val BUILD_NUMBER = "$buildNumber"
                const val NAV_WEBAPP_URL = "$navWebappUrl"
                const val WEBAPP_URL = "$webappUrl"
            }
            """.trimIndent()
        )
    }
}
// srcDir от задачи, а не от папки: Gradle сам ставит её перед всеми, кто читает
// исходники commonMain (компиляция, KSP).
kotlin.sourceSets.commonMain {
    kotlin.srcDir(generateBuildInfo)
}

compose.resources {
    packageOfResClass = "su.spyme.madieasy.resources"
}

// ==========================================
// Задачи для iOS Simulator (без Xcode-проекта)
// ==========================================

val iosBundleId = "su.spyme.madieasy"
val iosAppName = "MadiEasy"
val iosBuildDir = layout.buildDirectory.dir("ios-app").get().asFile

tasks.register("iosSimulatorApp") {
    group = "ios"
    description = "Build .app bundle for iOS Simulator"
    val linkTaskName = "linkDebugFrameworkIosSimulatorArm64"
    dependsOn(linkTaskName)

    doLast {
        if (!org.gradle.internal.os.OperatingSystem.current().isMacOsX) {
            throw GradleException("iOS builds and simulators are only supported on macOS. You are currently on ${System.getProperty("os.name")}.")
        }

        val linkTask = tasks.named<KotlinNativeLink>(linkTaskName).get()
        val frameworkDir = linkTask.outputFile.get()

        if (!frameworkDir.exists()) {
            throw GradleException("Framework not found at ${frameworkDir.absolutePath}. Ensure the build succeeded.")
        }

        val appDir = File(iosBuildDir, "$iosAppName.app")
        appDir.deleteRecursively()
        appDir.mkdirs()

        // Копируем framework в app bundle
        val fwDest = File(appDir, "Frameworks/ComposeApp.framework")
        fwDest.parentFile.mkdirs()
        frameworkDir.copyRecursively(fwDest, overwrite = true)

        // Копируем ресурсы Compose Multiplatform в app bundle
        val resourcesSource = layout.buildDirectory
            .dir("generated/compose/resourceGenerator/preparedResources/commonMain/composeResources")
            .get().asFile
        if (resourcesSource.exists()) {
            val resDest = File(appDir, "compose-resources/composeResources/su.spyme.madieasy.resources")
            resDest.mkdirs()
            resourcesSource.copyRecursively(resDest, overwrite = true)
        }

        // Генерируем минимальный исполняемый файл, загружающий framework
        val mainSwift = File(iosBuildDir, "main.swift")
        mainSwift.writeText(
            """
            import UIKit
            import ComposeApp

            class AppDelegate: UIResponder, UIApplicationDelegate {
                var window: UIWindow?
                func application(
                    _ application: UIApplication,
                    didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?
                ) -> Bool {
                    window = UIWindow(frame: UIScreen.main.bounds)
                    window?.rootViewController = MainViewControllerKt.MainViewController()
                    window?.makeKeyAndVisible()
                    return true
                }
            }

            UIApplicationMain(
                CommandLine.argc,
                CommandLine.unsafeArgv,
                nil,
                NSStringFromClass(AppDelegate.self)
            )
            """.trimIndent()
        )

        // Генерируем Info.plist
        val plist = File(appDir, "Info.plist")
        plist.writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            <plist version="1.0">
            <dict>
                <key>CFBundleExecutable</key>
                <string>$iosAppName</string>
                <key>CFBundleIdentifier</key>
                <string>$iosBundleId</string>
                <key>CFBundleName</key>
                <string>$iosAppName</string>
                <key>CFBundleVersion</key>
                <string>1</string>
                <key>CFBundleShortVersionString</key>
                <string>1.0</string>
                <key>CFBundlePackageType</key>
                <string>APPL</string>
                <key>LSRequiresIPhoneOS</key>
                <true/>
                <key>UILaunchScreen</key>
                <dict/>
                <key>CADisableMinimumFrameDurationOnPhone</key>
                <true/>
                <key>UISupportedInterfaceOrientations</key>
                <array>
                    <string>UIInterfaceOrientationPortrait</string>
                </array>
            </dict>
            </plist>
            """.trimIndent()
        )

        // Компилируем main.swift и линкуем с framework
        val sdk = "iphonesimulator"
        val sdkPath = Runtime.getRuntime()
            .exec(arrayOf("xcrun", "--sdk", sdk, "--show-sdk-path"))
            .inputStream.bufferedReader().readText().trim()
        val arch = System.getProperty("os.arch").let {
            if (it == "aarch64" || it == "arm64") "arm64" else "x86_64"
        }

        val target = "${arch}-apple-ios17.0-simulator"

        val swiftc = ProcessBuilder(
            "xcrun", "--sdk", sdk, "swiftc",
            "-target", target,
            "-sdk", sdkPath,
            "-F", fwDest.parentFile.absolutePath,
            "-framework", "ComposeApp",
            "-framework", "UIKit",
            "-lsqlite3",
            "-Xlinker", "-rpath", "-Xlinker", "@executable_path/Frameworks",
            "-o", File(appDir, iosAppName).absolutePath,
            mainSwift.absolutePath
        ).redirectErrorStream(true).start()

        val output = swiftc.inputStream.bufferedReader().readText()
        val exitCode = swiftc.waitFor()
        if (exitCode != 0) {
            throw GradleException("swiftc failed ($exitCode):\n$output")
        }

        // Ad-hoc подпись приложения
        ProcessBuilder("codesign", "--force", "--sign", "-",
            appDir.absolutePath
        ).redirectErrorStream(true).start().waitFor()

        println("Built: ${appDir.absolutePath}")
    }
}

tasks.register("iosSimulatorRun") {
    group = "ios"
    description = "Build and run on iOS Simulator (use -PiosDevice=<name> to select device, default: iPhone 16 Pro)"
    dependsOn("iosSimulatorApp")

    doLast {
        val appDir = File(iosBuildDir, "$iosAppName.app")
        val deviceName = project.findProperty("iosDevice")?.toString() ?: "iPhone 16 Pro"

        // Находим UDID устройства
        val listProc = ProcessBuilder("xcrun", "simctl", "list", "devices", "available", "-j")
            .redirectErrorStream(true).start()
        val listJson = listProc.inputStream.bufferedReader().readText()
        listProc.waitFor()

        val devicePattern = Regex(""""udid"\s*:\s*"([A-F0-9-]+)"[^}]*"name"\s*:\s*"${Regex.escape(deviceName)}"""")
        val nameFirstPattern = Regex(""""name"\s*:\s*"${Regex.escape(deviceName)}"[^}]*"udid"\s*:\s*"([A-F0-9-]+)"""")
        val udid = devicePattern.find(listJson)?.groupValues?.get(1)
            ?: nameFirstPattern.find(listJson)?.groupValues?.get(1)
            ?: throw GradleException("Simulator '$deviceName' not found. Use -PiosDevice=\"iPhone 16\" to specify.")

        println("Using simulator: $deviceName ($udid)")

        ProcessBuilder("xcrun", "simctl", "boot", udid)
            .redirectErrorStream(true).start().waitFor()

        Runtime.getRuntime().exec(arrayOf("open", "-a", "Simulator"))
        Thread.sleep(2000)

        val install = ProcessBuilder("xcrun", "simctl", "install", udid, appDir.absolutePath)
            .redirectErrorStream(true).start()
        val installOut = install.inputStream.bufferedReader().readText()
        val installCode = install.waitFor()
        if (installCode != 0) {
            throw GradleException("simctl install failed ($installCode):\n$installOut")
        }

        val launch = ProcessBuilder("xcrun", "simctl", "launch", udid, iosBundleId)
            .redirectErrorStream(true).start()
        val launchOut = launch.inputStream.bufferedReader().readText()
        val launchCode = launch.waitFor()
        if (launchCode != 0) {
            throw GradleException("simctl launch failed ($launchCode):\n$launchOut")
        }

        println("Launched $iosBundleId on $deviceName")
    }
}
