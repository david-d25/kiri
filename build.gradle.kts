import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.Copy
import org.gradle.kotlin.dsl.named
import org.springframework.boot.gradle.tasks.bundling.BootJar

allprojects {
    version = "1.35.0"
}

plugins {
    id("org.springframework.boot") version "3.5.4"
    id("io.spring.dependency-management") version "1.1.7"
    kotlin("jvm") version "2.3.21"
    kotlin("kapt") version "2.3.21"
    kotlin("plugin.allopen") version "2.3.21"
    kotlin("plugin.spring") version "2.3.21"
    kotlin("plugin.jpa") version "2.3.21"
    kotlin("plugin.serialization") version "2.3.21"
}

allOpen {
    annotation("jakarta.persistence.Entity")
    annotation("jakarta.persistence.MappedSuperclass")
    annotation("jakarta.persistence.Embeddable")
    annotation("org.springframework.stereotype.Component")
    annotation("org.springframework.stereotype.Service")
    annotation("org.springframework.stereotype.Repository")
    annotation("org.springframework.web.bind.annotation.RestController")
    annotation("org.springframework.context.annotation.Configuration")
}

kapt {
    arguments {
        arg("mapstruct.defaultComponentModel", "spring")
    }
}

kotlin {
    jvmToolchain(21)
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        freeCompilerArgs.add("-Xjsr305=strict")
    }
}

tasks.named<Test>("test") {
    useJUnitPlatform {
        excludeTags("eval")
    }
}

// Checks the memory agent with real models, see README
tasks.register<Test>("memoryAgentEval") {
    val test = tasks.named<Test>("test").get()
    testClassesDirs = test.testClassesDirs
    classpath = test.classpath
    useJUnitPlatform {
        includeTags("eval")
    }
    testLogging.showStandardStreams = true
    outputs.upToDateWhen { false }
}

// The Dockerfile copies the jar by a fixed name, and the plain (non-executable)
// jar is never deployed, so it is not built at all.
tasks.named<BootJar>("bootJar") {
    archiveFileName.set("${rootProject.name}.jar")
}

tasks.named<Jar>("jar") {
    enabled = false
}

tasks.named<Copy>("processResources") {
    filesMatching("*") {
        expand(project.properties)
    }
}

dependencies {
    // MapStruct
    implementation("org.mapstruct:mapstruct:1.6.3")
    kapt("org.mapstruct:mapstruct-processor:1.6.3")

    // Telegram
    implementation("com.github.pengrad:java-telegram-bot-api:10.1.0")

    // OpenAI
    implementation("com.openai:openai-java:4.18.0")

    // Anthropic
    implementation("com.anthropic:anthropic-java:2.24.0")

    // Google GenAI
    implementation("com.google.genai:google-genai:1.38.0")

    runtimeOnly("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.0")
    compileOnly("jakarta.servlet:jakarta.servlet-api:6.1.0")
    implementation("org.jetbrains.kotlin:kotlin-reflect:2.3.21")
    implementation("com.google.code.gson:gson:2.12.1")
    implementation("org.apache.commons:commons-text:1.14.0")
    implementation("org.postgresql:postgresql")
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("org.slf4j:slf4j-api")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310") // To support ZonedDateTime
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jdk8") // To support Optional
    implementation("com.github.ben-manes.caffeine:caffeine:3.2.0")

    // Database connection pooling
    implementation("com.zaxxer:HikariCP")

    // Flyway
    implementation("org.flywaydb:flyway-database-postgresql:11.3.2")

    // KTor
    runtimeOnly("io.ktor:ktor-client-okhttp:3.1.0")
    implementation("io.ktor:ktor-client-cio-jvm:3.1.0")
    implementation("io.ktor:ktor-client-content-negotiation-jvm:3.1.0")
    implementation("io.ktor:ktor-serialization-kotlinx-json-jvm:3.1.0")

    // Spring Boot
    implementation("org.springframework.boot:spring-boot")
    implementation("org.springframework.boot:spring-boot-autoconfigure")
    implementation("org.springframework.boot:spring-boot-starter-cache")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-logging")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-tomcat")
    implementation("org.springframework.boot:spring-boot-starter-web")

    // Spring
    implementation("org.springframework:spring-context:6.2.10")
    implementation("org.springframework:spring-web:6.2.10")
    implementation("org.springframework:spring-webmvc:6.2.10")

    // To support controllers with suspend functions
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-reactor")

    // To support Kotlin classes in Jackson
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.19.2")

    // PostgreSQL vectors support
    implementation("org.hibernate.orm:hibernate-vector:6.6.13.Final")

    implementation("org.jsoup:jsoup:1.19.1")

    // SVG rendering (SVG to PNG via Apache Batik)
    implementation("org.apache.xmlgraphics:batik-transcoder:1.18")
    implementation("org.apache.xmlgraphics:batik-codec:1.18")

    // RFC 5545 RRULE (recurring calendar events)
    implementation("org.mnode.ical4j:ical4j:4.0.6")

    // Tests
    testImplementation(kotlin("test"))
    testImplementation("org.mockito:mockito-core")
}

repositories {
    mavenCentral()
}
