// Čistá logika bez Androidu (rozbor BLE měření tepu, dávky RR, protokol polí FIT) – testuje se na JVM.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

// bajtkód Javy 17 (stejně jako aplikace) – bez toolchainu, sestaví se s jakýmkoli JDK ≥ 17
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }
