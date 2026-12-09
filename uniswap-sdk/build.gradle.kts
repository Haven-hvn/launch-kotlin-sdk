plugins {
    `maven-publish`
    alias(libs.plugins.kotlin.jvm)
    `java-library`
}

dependencies {
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.3")
}

kotlin {
    jvmToolchain(17)
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "384m"
}

// Live-chain integration tests (Unichain RPC, pinned block). Excluded from the
// default `test` task; run explicitly with `./gradlew integrationTest`.
val integrationTest by tasks.registering(Test::class) {
    group = "verification"
    description = "Runs live Unichain RPC integration tests (pinned block)."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform {
        includeTags("integration")
    }
}

tasks.named<Test>("test") {
    useJUnitPlatform {
        excludeTags("integration")
    }
}

// Published to mavenLocal for consumption by haven-mobile (and other JVM/Android apps).
publishing {
    publications {
        register<MavenPublication>("maven") {
            from(components["java"])
        }
    }
}
