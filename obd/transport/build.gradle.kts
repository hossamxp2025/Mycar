plugins {
    kotlin("jvm")
    // The simulator-backed transport is useful to every module above this one, so it is
    // published as a test fixture rather than copied into each module's own tests.
    `java-test-fixtures`
}

kotlin {
    jvmToolchain(17)
    compilerOptions { freeCompilerArgs.add("-Xjvm-default=all") }
}

dependencies {
    api(project(":obd:protocol"))

    // Test scope only: nothing in the shipping code may depend on the simulator.
    testFixturesApi(project(":sim"))

    testImplementation(kotlin("test"))
    testImplementation(testFixtures(project(":obd:transport")))
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = false
    }
}
