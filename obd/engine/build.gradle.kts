plugins { kotlin("jvm") }

kotlin {
    jvmToolchain(17)
    compilerOptions { freeCompilerArgs.add("-Xjvm-default=all") }
}

dependencies {
    api(project(":obd:transport"))
    testImplementation(kotlin("test"))
    testImplementation(project(":sim"))
    testImplementation(testFixtures(project(":obd:transport")))
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = false
    }
}
