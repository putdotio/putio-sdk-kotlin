plugins {
    kotlin("jvm") version "2.3.21"
    application
}

repositories {
    exclusiveContent {
        forRepository { mavenLocal() }
        filter { includeModule("io.put", "putio-sdk-kotlin") }
    }
    mavenCentral()
}

dependencies {
    implementation("io.put:putio-sdk-kotlin:1.2.3")
}

application {
    mainClass.set("MainKt")
}
