// Gabriel FPV Sim for Windows (and Linux for the CI test run). Built by GitHub Actions: ./gradlew -p desktop installDist
// Shares the game code with the phone app (levels, physics, ships, Death Star, controller link, motion blur).
plugins {
    kotlin("jvm") version "1.9.24"
    application
}

// one version for both apps: read from the phone app's build file
val appVersion = Regex("versionName = \"([^\"]+)\"").find(file("../app/build.gradle.kts").readText())!!.groupValues[1]
version = appVersion

val lwjgl = "3.3.4"
val natives = listOf("natives-windows", "natives-linux")
dependencies {
    implementation(platform("org.lwjgl:lwjgl-bom:$lwjgl"))
    for (m in listOf("lwjgl", "lwjgl-glfw", "lwjgl-opengl")) {
        implementation("org.lwjgl:$m")
        for (n in natives) runtimeOnly("org.lwjgl:$m::$n")
    }
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    implementation("com.google.zxing:core:3.5.3")
}

kotlin { jvmToolchain(17) }

val shared = listOf(
    "Scenarios", "LowPolyMeshBuilder", "FpvPhysicsEngine", "Drones", "Cars", "Cities", "DroneModel",
    "AutoPilot", "RemoteControllerLink", "MotionBlur", "FramePerf", "MeshChunks", "GpuMesh",
).map { "com/markdave/fpvsim/$it.kt" }
sourceSets {
    main {
        kotlin {
            srcDir("../app/src/main/java")
            include(shared + listOf("android/opengl/**", "com/markdave/fpvsim/desktop/**"))
        }
    }
}

tasks.processResources {
    from("../app/src/main/assets") { into("assets") }
    from("icons") { include("icon-*.png"); into("icons") }
    doLast { File(destinationDir, "version.txt").writeText(appVersion) }
}

tasks.jar { archiveFileName.set("fpvsim-desktop.jar") }

application {
    mainClass.set("com.markdave.fpvsim.desktop.MainKt")
    applicationDefaultJvmArgs = listOf("-Djava.awt.headless=true")
}
