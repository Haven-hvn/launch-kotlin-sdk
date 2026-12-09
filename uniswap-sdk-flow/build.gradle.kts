plugins {
    `maven-publish`
    alias(libs.plugins.kotlin.jvm)
    `java-library`
}

dependencies {
    api(project(":uniswap-sdk"))
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlinx.coroutines.test)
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

// Published to mavenLocal for consumption by haven-mobile (and other JVM/Android apps).
publishing {
    publications {
        register<MavenPublication>("maven") {
            from(components["java"])
        }
    }
}
