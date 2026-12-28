import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.KotlinJvm
import com.vanniktech.maven.publish.SourcesJar
import groovy.json.JsonSlurper
import org.gradle.api.tasks.testing.Test
import org.gradle.testing.jacoco.tasks.JacocoCoverageVerification
import org.gradle.testing.jacoco.tasks.JacocoReport
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation
import java.math.BigDecimal

plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
    `java-library`
    jacoco
    id("com.diffplug.spotless") version "8.12.0"
    id("com.vanniktech.maven.publish") version "0.37.0"
}

// Reverse DNS of put.io; the Kotlin package stays io.putdotio.sdk.
group = "io.put"
// semantic-release sets the version: `./gradlew publishToMavenCentral -Pversion=1.0.0`. Local builds stay SNAPSHOT.
version = providers.gradleProperty("version").orNull?.takeUnless { it == "unspecified" } ?: "0.1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

jacoco {
    toolVersion = "0.8.16"
}

spotless {
    kotlin {
        ktlint()
    }
    kotlinGradle {
        ktlint()
    }
}

kotlin {
    explicitApi()
    jvmToolchain(21)

    @OptIn(ExperimentalAbiValidation::class)
    abiValidation()

    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_1_8)
        freeCompilerArgs.add("-Xjsr305=strict")
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

val liveTestSourceSet =
    sourceSets.create("liveTest") {
        compileClasspath += sourceSets["main"].output + configurations.testRuntimeClasspath.get()
        runtimeClasspath += output + compileClasspath
    }

configurations[liveTestSourceSet.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[liveTestSourceSet.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())

dependencies {
    // `api`: OkHttpClient is exposed in PutioClient's constructor.
    api(platform("com.squareup.okhttp3:okhttp-bom:5.5.1"))
    api("com.squareup.okhttp3:okhttp")
    // `api`: Flow is part of the public surface (DeviceCodeAuth.link) and suspend functions need it on consumers.
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")

    testImplementation(kotlin("test"))
    testImplementation("com.squareup.okhttp3:mockwebserver3")

    add(liveTestSourceSet.implementationConfigurationName, kotlin("test"))
    add(liveTestSourceSet.implementationConfigurationName, "org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
}

tasks.test {
    useJUnitPlatform()
    finalizedBy(tasks.named("jacocoTestReport"))
}

tasks.named<JacocoReport>("jacocoTestReport") {
    dependsOn(tasks.test)

    reports {
        xml.required.set(true)
        html.required.set(true)
    }
}

tasks.named<JacocoCoverageVerification>("jacocoTestCoverageVerification") {
    dependsOn(tasks.test)

    violationRules {
        rule {
            limit {
                counter = "LINE"
                value = "COVEREDRATIO"
                minimum = BigDecimal("0.90")
            }
        }
    }
}

tasks.register<Test>("putemuTest") {
    description = "Run selected SDK tests against a local putemu"
    group = "verification"
    testClassesDirs = liveTestSourceSet.output.classesDirs
    classpath = liveTestSourceSet.runtimeClasspath
    useJUnitPlatform { includeTags("putemu") }
    systemProperty("putemu", "true")
    outputs.upToDateWhen { false }
}

tasks.register<Test>("liveTest") {
    description = "Run safe live SDK verification against the real put.io API (excludes error-path probes)"
    group = "verification"
    testClassesDirs = liveTestSourceSet.output.classesDirs
    classpath = liveTestSourceSet.runtimeClasspath
    useJUnitPlatform {
        excludeTags("error-path")
    }
    shouldRunAfter(tasks.test)
}

tasks.register<Test>("liveErrorPathTest") {
    description = "Run opt-in live SDK probes that intentionally trigger API error responses"
    group = "verification"
    testClassesDirs = liveTestSourceSet.output.classesDirs
    classpath = liveTestSourceSet.runtimeClasspath
    useJUnitPlatform {
        includeTags("error-path")
    }
    shouldRunAfter(tasks.test)
}

// package.json pins oxfmt so Renovate can bump it; needs Node on PATH.
val oxfmtVersion =
    providers.fileContents(layout.projectDirectory.file("package.json")).asText.map { text ->
        val devDependencies = (JsonSlurper().parseText(text) as? Map<*, *>)?.get("devDependencies") as? Map<*, *>
        devDependencies?.get("oxfmt") as? String ?: error("package.json must pin oxfmt in devDependencies")
    }

tasks.register<Exec>("markdownCheck") {
    group = "verification"
    description = "Check Markdown formatting with oxfmt"
    commandLine("npx", "--yes", "oxfmt@${oxfmtVersion.get()}", "--check", "**/*.md")
}

tasks.register("apiCheck") {
    group = "verification"
    description = "Verify public Kotlin binary ABI against the tracked dump"
    dependsOn("checkKotlinAbi")
}

tasks.register("apiDump") {
    group = "verification"
    description = "Regenerate the tracked public Kotlin binary ABI dump"
    dependsOn("updateKotlinAbi")
}

tasks.register("verify") {
    group = "verification"
    description = "Run the canonical local verification checks"
    dependsOn("check", "apiCheck", "jar", "jacocoTestCoverageVerification", "markdownCheck")
}

// Only the release job passes -Pversion; a default SNAPSHOT must never reach Central.
tasks.matching { it.name.startsWith("publish") && !it.name.endsWith("ToMavenLocal") }.configureEach {
    doFirst {
        check(!project.version.toString().endsWith("-SNAPSHOT")) {
            "Remote publishing needs an explicit release version, e.g. -Pversion=1.0.0"
        }
    }
}

mavenPublishing {
    // Central Portal publishing; credentials come from ORG_GRADLE_PROJECT_mavenCentralUsername/Password.
    // Waits for Central validation, then releases without a manual portal step.
    publishToMavenCentral(automaticRelease = true)
    // Central requires signed artifacts. The release job supplies the key through
    // ORG_GRADLE_PROJECT_signingInMemoryKey*; without one, local dry runs publish unsigned to mavenLocal.
    if (providers.gradleProperty("signingInMemoryKey").isPresent) {
        signAllPublications()
    }
    configure(KotlinJvm(javadocJar = JavadocJar.Empty(), sourcesJar = SourcesJar.Sources()))
    coordinates(group.toString(), "putio-sdk-kotlin", version.toString())

    pom {
        name.set("putio-sdk-kotlin")
        description.set("Coroutine-first Kotlin SDK for the put.io API")
        url.set("https://github.com/putdotio/putio-sdk-kotlin")
        inceptionYear.set("2026")

        licenses {
            license {
                name.set("MIT")
                url.set("https://opensource.org/license/mit")
            }
        }

        developers {
            developer {
                id.set("putdotio")
                name.set("put.io")
                email.set("devs@put.io")
            }
        }

        scm {
            connection.set("scm:git:https://github.com/putdotio/putio-sdk-kotlin.git")
            developerConnection.set("scm:git:ssh://git@github.com/putdotio/putio-sdk-kotlin.git")
            url.set("https://github.com/putdotio/putio-sdk-kotlin")
        }
    }
}
