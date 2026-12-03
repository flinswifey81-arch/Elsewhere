// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.android.library) apply false
  alias(libs.plugins.kotlin.compose) apply false
  alias(libs.plugins.google.devtools.ksp) apply false
  alias(libs.plugins.roborazzi) apply false
}

// Match Robolectric 4.16.1's instrumented runtimes for the SDKs used by our
// tests. Resolve each version independently so Gradle keeps all four jars.
val robolectricSdks = listOf(
  "13-robolectric-9030017-i7",
  "14-robolectric-10818077-i7",
  "15-robolectric-13954326-i7",
  "16-robolectric-13921718-i7"
).map { version ->
  configurations.detachedConfiguration(
    dependencies.create("org.robolectric:android-all-instrumented:$version@jar")
  ).apply { isTransitive = false }
}
val robolectricSdkDirectory = layout.buildDirectory.dir("robolectric-sdks")
val prepareRobolectricSdks by tasks.registering(Sync::class) {
  from(robolectricSdks)
  into(robolectricSdkDirectory)
}

subprojects {
  tasks.withType<Test>().configureEach {
    dependsOn(prepareRobolectricSdks)
    inputs.dir(robolectricSdkDirectory).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricSdkDirectory.get().asFile.absolutePath)
  }
}
