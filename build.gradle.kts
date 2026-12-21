plugins {
    kotlin("jvm") version "2.3.21"
    id("org.springframework.boot") version "4.1.3"
    id("com.google.cloud.tools.jib") version "3.5.4"
    id("com.diffplug.spotless") version "8.12.0"
    id("dev.detekt") version "2.0.0-alpha.3"
}

group = "com.acme"

version = "0.0.1-SNAPSHOT"

val ciImage = providers.environmentVariable("WATCH_COLLECTOR_CI_IMAGE")
val browserFetcherEnabled = providers.gradleProperty("browserFetcher").orNull == "true"
val browserFetcherGo = providers.environmentVariable("WATCH_GO_EXECUTABLE").orElse("go")
val browserFetcherDirectory = layout.projectDirectory.dir("tools/browser-fetch")
val browserFetcherBinary = layout.buildDirectory.file("browser-fetch/watch-browser-fetch")

val browserFetcherTest by
    tasks.registering(Exec::class) {
        onlyIf { browserFetcherEnabled || ciImage.isPresent }
        workingDir(browserFetcherDirectory)
        environment("CGO_ENABLED", "0")
        environment("GOTOOLCHAIN", "local")
        commandLine(browserFetcherGo.get(), "test", "./...")
    }

val browserFetcherBuild by
    tasks.registering(Exec::class) {
        dependsOn(browserFetcherTest)
        onlyIf { browserFetcherEnabled }
        workingDir(browserFetcherDirectory)
        environment("CGO_ENABLED", "0")
        environment("GOTOOLCHAIN", "local")
        doFirst { browserFetcherBinary.get().asFile.parentFile.mkdirs() }
        commandLine(
            browserFetcherGo.get(),
            "build",
            "-trimpath",
            "-o",
            browserFetcherBinary.get().asFile.absolutePath,
            ".",
        )
    }

val linuxHelper = layout.buildDirectory.file("image-tools/watch-browser-fetch")

val linuxHelperBuild by
    tasks.registering(Exec::class) {
        dependsOn(browserFetcherTest)
        workingDir(browserFetcherDirectory)
        environment("CGO_ENABLED", "0")
        environment("GOTOOLCHAIN", "local")
        environment("GOOS", "linux")
        environment("GOARCH", "amd64")
        doFirst { linuxHelper.get().asFile.parentFile.mkdirs() }
        commandLine(
            browserFetcherGo.get(),
            "build",
            "-trimpath",
            "-buildvcs=false",
            "-o",
            linuxHelper.get().asFile.absolutePath,
            ".",
        )
    }

val nativeDirectory = layout.buildDirectory.dir("image-native")

// Load JNI from the read-only image. The worker's temporary volume may be noexec.
val stageZstd by
    tasks.registering(Sync::class) {
        val runtime = configurations.runtimeClasspath.get()
        from(provider { zipTree(runtime.single { it.name.startsWith("zstd-jni-") }) }) {
            include("linux/amd64/libzstd-jni-*.so")
            eachFile { path = "libzstd-jni.so" }
            includeEmptyDirs = false
        }
        into(nativeDirectory)
    }

jib {
    from {
        image =
            "eclipse-temurin:25-jre-alpine@sha256:69c2a26e9894016e274c880fa542956d005b3755f84db765145185e87405bd89"
        platforms {
            platform {
                architecture = "amd64"
                os = "linux"
            }
        }
    }
    to { image = ciImage.getOrElse("${project.name}:${project.version}") }
    container {
        mainClass = "com.acme.watchindex.application.ingestion.WorkerMain"
        jvmFlags =
            listOf(
                "--enable-native-access=ALL-UNNAMED",
                "-DZstdNativePath=/app/native/libzstd-jni.so",
            )
        user = "10001:10001"
        workingDirectory = "/app"
        environment = mapOf("WATCH_INGESTION_BROWSER_COMMAND" to "/app/bin/watch-browser-fetch")
    }
    extraDirectories {
        paths {
            path {
                setFrom(nativeDirectory.get().asFile)
                into = "/app/native"
            }
            path {
                setFrom(linuxHelper.get().asFile.parentFile)
                into = "/app/bin"
                includes = listOf("watch-browser-fetch")
            }
        }
        permissions = mapOf("/app/bin/watch-browser-fetch" to "755")
    }
}

tasks.named("jibBuildTar") { dependsOn(linuxHelperBuild, stageZstd) }

tasks.named("jib") { dependsOn(linuxHelperBuild, stageZstd) }

tasks.named("jibDockerBuild") { dependsOn(linuxHelperBuild, stageZstd) }

tasks.named("check") {
    dependsOn(browserFetcherTest, stageZstd)
    doLast { check(nativeDirectory.get().file("libzstd-jni.so").asFile.isFile) }
}

tasks.named("bootJar") {
    dependsOn(browserFetcherBuild)
    if (ciImage.isPresent) dependsOn("jibDockerBuild")
}

repositories { mavenCentral() }

kotlin {
    jvmToolchain(25)
    compilerOptions { freeCompilerArgs.add("-Xjsr305=strict") }
}

springBoot { mainClass.set("com.acme.watchindex.application.ingestion.WorkerMain") }

val signatureRules by configurations.creating

dependencies {
    implementation(
        platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES)
    )
    implementation("com.github.luben:zstd-jni:1.5.7-6")
    implementation("org.jsoup:jsoup:1.24.1")
    implementation("org.jspecify:jspecify:1.0.0")
    implementation("tools.jackson.module:jackson-module-kotlin")
    implementation("org.slf4j:slf4j-api")
    runtimeOnly("ch.qos.logback:logback-classic")
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    signatureRules("dev.detekt:detekt-rules-ktlint-wrapper:2.0.0-alpha.3")
}

spotless {
    kotlin {
        target("src/**/*.kt")
        ktfmt("0.64").kotlinlangStyle().configure {
            it.setTrailingCommaManagementStrategy(
                com.diffplug.spotless.kotlin.KtfmtStep.TrailingCommaManagementStrategy.ONLY_ADD
            )
        }
    }
    kotlinGradle {
        target("*.gradle.kts")
        ktfmt("0.64").kotlinlangStyle()
    }
    flexmark {
        flexmark("0.64.8")
        target("*.md", "docs/**/*.md")
    }
    format("misc") {
        target(
            ".gitignore",
            ".gitattributes",
            ".editorconfig",
            "src/**/*.yml",
            "src/**/*.sql",
            ".github/**/*.yml",
            "scripts/**/*.sh",
        )
        trimTrailingWhitespace()
        endWithNewline()
    }
}

detekt { buildUponDefaultConfig = true }

tasks
    .withType<dev.detekt.gradle.Detekt>()
    .matching {
        it.name == "detektMain" || it.name == "detektTest"
    }
    .configureEach {
        buildUponDefaultConfig.set(false)
        config.setFrom(files("config/detekt.yml"))
    }

val checkFunctionSignatures by
    tasks.registering(dev.detekt.gradle.Detekt::class) {
        description = "함수 매개변수가 하나여도 여러 줄 선언을 검사"
        group = "verification"
        setSource(fileTree("src") { include("**/*.kt") })
        config.setFrom(files("config/function-signatures.yml"))
        buildUponDefaultConfig.set(false)
        disableDefaultRuleSets.set(true)
        pluginClasspath.setFrom(signatureRules)
    }

tasks.named("detekt") { dependsOn(checkFunctionSignatures, "detektMain", "detektTest") }

tasks.named("check") { dependsOn(checkFunctionSignatures) }

tasks.withType<Test>().configureEach { useJUnitPlatform() }
