import java.net.URI
import org.gradle.api.publish.maven.MavenPublication

plugins {
    id("com.android.library")
    id("org.jetbrains.dokka")
    id("org.jetbrains.kotlin.plugin.compose")
    id("maven-publish")
}

group = "com.inttegro"
version = "0.5.0"

android {
    namespace = "com.inttegro.payments.bridge"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        compose = true
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":payments"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.material3:material3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}

val documentationRevision = providers.environmentVariable("INTTEGRO_DOC_SOURCE_REVISION")
    .orElse("master")

dokka {
    dokkaPublications.html {
        moduleName.set("Inttegro framework bridge for Android")
        moduleVersion.set(project.version.toString())
        failOnWarning.set(true)
        suppressInheritedMembers.set(true)
        suppressObviousFunctions.set(true)
        includes.from("src/main/dokka/module.md")
    }
    dokkaSourceSets.configureEach {
        reportUndocumented.set(true)
        sourceLink {
            localDirectory.set(file("src/main/java"))
            remoteUrl.set(
                URI(
                    "https://github.com/inttegro/inttegro-sdk-android/blob/" +
                        documentationRevision.get() +
                        "/bridge/src/main/java",
                ),
            )
            remoteLineSuffix.set("#L")
        }
    }
}

afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("release") {
                from(components["release"])
                artifactId = "inttegro-android"
                pom {
                    name.set("Inttegro framework bridge for Android")
                    description.set(
                        "Compatibility and framework bridge for Inttegro's native Android payment SDK.",
                    )
                    url.set("https://inttegro.com")
                    licenses {
                        license {
                            name.set("MIT License")
                            url.set("https://opensource.org/license/mit")
                        }
                    }
                    developers {
                        developer {
                            name.set("Inttegro Eng")
                            email.set("engineering@inttegro.com")
                        }
                    }
                    scm {
                        connection.set("scm:git:https://github.com/inttegro/inttegro-sdk-android.git")
                        developerConnection.set(
                            "scm:git:ssh://git@github.com/inttegro/inttegro-sdk-android.git",
                        )
                        url.set("https://github.com/inttegro/inttegro-sdk-android")
                    }
                }
            }
        }
    }
}
