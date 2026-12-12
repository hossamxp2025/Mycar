plugins { kotlin("jvm") }

kotlin {
    jvmToolchain(17)
    compilerOptions { freeCompilerArgs.add("-Xjvm-default=all") }
}

dependencies {
    api(project(":obd:protocol"))

    // Only the JSON tree API is used, not the serialization compiler plugin. Mapping the
    // tree by hand costs a little more code and buys precise validation messages: a theme
    // editor has to tell its user which layer is wrong, not just that something is.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = false
    }
}
