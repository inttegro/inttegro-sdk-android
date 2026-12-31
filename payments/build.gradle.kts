import org.gradle.api.publish.maven.MavenPublication
import java.net.URI

plugins {
    id("com.android.library")
    id("org.jetbrains.dokka")
    id("org.jetbrains.kotlin.plugin.compose")
    id("maven-publish")
}

group = "com.inttegro"
version = "0.5.1"

android {
    namespace = "com.inttegro.payments"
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
    implementation("com.google.android.material:material:1.13.0")
    implementation("com.stripe:paymentsheet:24.3.0")
    implementation("com.stripe:payments-core:24.3.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.browser:browser:1.9.0")
    implementation("com.google.android.gms:play-services-wallet:19.5.0")
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}

val documentationRevision = providers.environmentVariable("INTTEGRO_DOC_SOURCE_REVISION")
    .orElse("master")

dokka {
    dokkaPublications.html {
        moduleName.set("Inttegro SDK for Android")
        moduleVersion.set(project.version.toString())
        failOnWarning.set(true)
        suppressInheritedMembers.set(true)
        suppressObviousFunctions.set(true)
        includes.from(
            "src/main/dokka/module.md",
            "src/main/dokka/package.md",
        )
    }
    dokkaSourceSets.configureEach {
        reportUndocumented.set(true)
        sourceLink {
            localDirectory.set(file("src/main/java"))
            remoteUrl.set(
                URI(
                    "https://github.com/inttegro/inttegro-sdk-android/blob/" +
                        documentationRevision.get() +
                        "/payments/src/main/java",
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
                artifactId = "inttegro-payments"
                pom {
                    name.set("Inttegro payments for Android")
                    description.set("Native Inttegro checkout and payment sheet for Android.")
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
