import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.KotlinMultiplatform
import org.jetbrains.dokka.gradle.engine.parameters.VisibilityModifier
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest
import org.jetbrains.kotlin.konan.target.Family

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.ksp)
    alias(libs.plugins.spotless)
    alias(libs.plugins.dokka)
    alias(libs.plugins.mavenPublish)
    signing
}

val verifyApple =
    tasks.register("verifyApple") {
        group = "verification"
        description = "Runs Apple target tests."
    }
val verifyWindows =
    tasks.register("verifyWindows") {
        group = "verification"
        description = "Runs MinGW target tests."
    }

kotlin {
    jvmToolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
        vendor.set(JvmVendorSpec.ADOPTIUM)
    }
    explicitApi()

    jvm {
        compilerOptions {
            jvmTarget = JvmTarget.JVM_1_8
        }
    }
    macosArm64()
    iosSimulatorArm64()
    iosX64()
    iosArm64()
    linuxX64()
    linuxArm64()
    watchosSimulatorArm64()
    watchosArm64()
    watchosDeviceArm64()
    tvosSimulatorArm64()
    tvosArm64()
    mingwX64()
    js {
        browser()
        nodejs()
    }
    wasmJs {
        browser()
        nodejs()
        d8()
    }

    targets.withType<KotlinNativeTarget>().configureEach {
        val verification =
            when {
                konanTarget.family.isAppleFamily -> verifyApple
                konanTarget.family == Family.MINGW -> verifyWindows
                else -> null
            }
        if (verification != null) {
            val targetName = name
            val tests = tasks.withType<KotlinNativeTest>().matching { it.targetName == targetName }
            verification.configure { dependsOn(tests) }
        }
    }

    applyDefaultHierarchyTemplate()

    sourceSets {
        jvmTest {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }

    compilerOptions {
        freeCompilerArgs.add("-Xname-based-destructuring=complete")
    }
}

dependencies {
    add("kspJvmTest", project(":dsl-utilities-ksp"))
}

dokka {
    dokkaSourceSets {
        configureEach {
            sourceLink {
                remoteUrl =
                    uri("https://github.com/xfqwdsj/dsl-utilities/tree/v${version}/${project.name}")
            }
            documentedVisibilities(VisibilityModifier.Public, VisibilityModifier.Protected)
        }
    }
}

spotless {
    kotlin {
        target("src/*/kotlin/**/*.kt")
        ktfmt().kotlinlangStyle()
    }

    kotlinGradle {
        ktfmt().kotlinlangStyle()
    }
}

mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    signAllPublications()

    pom {
        name = project.name
        description = "A Kotlin multiplatform library providing various utilities for Kotlin DSLs."
        url = "https://github.com/xfqwdsj/dsl-utilities"

        licenses {
            license {
                name = "MIT License"
                url = "https://opensource.org/license/mit/"
                distribution = "repo"
            }
        }

        developers {
            developer {
                id = "xfqwdsj"
                name = "LTFan"
                email = "xfqwdsj@qq.com"
                roles = listOf("Author", "Maintainer")
            }
        }

        scm {
            connection = "scm:git:https://github.com/xfqwdsj/dsl-utilities.git"
            developerConnection = "scm:git:https://github.com/xfqwdsj/dsl-utilities.git"
            url = "https://github.com/xfqwdsj/dsl-utilities"
        }
    }

    configure(
        KotlinMultiplatform(
            javadocJar = JavadocJar.Dokka(tasks.dokkaGeneratePublicationHtml),
        ),
    )
}

publishing {
    repositories {
        maven {
            name = "gitHubPackages"
            url = uri("https://maven.pkg.github.com/xfqwdsj/dsl-utilities")
            credentials(PasswordCredentials::class)
        }
    }
}

signing {
    sign(publishing.publications)
    val publishSigningMode = findProperty("publishSigningMode") as String?
    if (publishSigningMode == "inMemory") return@signing
    useGpgCmd()
}

group = "top.ltfan.dslutilities"
