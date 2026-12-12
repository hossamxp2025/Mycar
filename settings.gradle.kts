pluginManagement {
    repositories { google(); gradlePluginPortal(); mavenCentral() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories { google(); mavenCentral() }
}

rootProject.name = "mycar-open"

// ── Built and tested now ────────────────────────────────────────────────────
include(":obd:protocol")      // pure Kotlin/JVM, no Android. Runs on the desktop JVM.
include(":obd:transport")     // pure Kotlin/JVM: the link, the framing, the session.
include(":obd:session")      // pure Kotlin/JVM: ELM327 handshake + protocol discovery.
include(":obd:transport-android")  // the three radios. Compiles here; needs a device to run.
include(":obd:engine")        // the polling loop. Pure Kotlin/JVM, tested against :sim.
include(":theme:engine")      // .mcth reader + layout. Pure Kotlin/JVM, no Compose.
include(":sim")               // ELM327 + vehicle simulator. Test the engine without a car.

// ── Planned, per INDEPENDENT_IMPLEMENTATION_PLAN.md. Uncomment as each lands.
// include(":core:model")
// include(":core:ui")
// include(":theme:editor")
// include(":vehicle:data")    // Room
// include(":feature:dashboard")
// include(":feature:diagnostics")
// include(":feature:trips")
// include(":feature:settings")
// include(":feature:launcher")
// include(":app")
