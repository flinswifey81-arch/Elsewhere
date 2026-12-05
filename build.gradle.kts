import com.android.build.gradle.internal.tasks.BundleToApkTask
import com.android.build.gradle.internal.tasks.BundleToStandaloneApkTask
import com.android.build.gradle.internal.tasks.ExtractApksTask
import com.android.build.gradle.tasks.PackageAndroidArtifact
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import org.gradle.process.ExecOperations

// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.android.library) apply false
  alias(libs.plugins.kotlin.compose) apply false
  alias(libs.plugins.google.devtools.ksp) apply false
  alias(libs.plugins.roborazzi) apply false
}

abstract class RequireApkApproval @Inject constructor(
  private val execOperations: ExecOperations
) : DefaultTask() {
  @get:Internal abstract val checkout: DirectoryProperty
  @get:Input abstract val packagingTask: Property<String>

  @TaskAction
  fun checkApproval() {
    fun deny(reason: String): Nothing =
      throw GradleException("APK approval required for ${packagingTask.get()}: $reason")

    fun git(vararg args: String): String {
      val output = ByteArrayOutputStream()
      val result = execOperations.exec {
        workingDir(checkout.get().asFile)
        commandLine("git", *args)
        standardOutput = output
        isIgnoreExitValue = true
      }
      if (result.exitValue != 0) deny("cannot verify Git checkout")
      return output.toString(Charsets.UTF_8.name()).trim()
    }

    val approvedSha = System.getenv("APPROVED_SOURCE_SHA").orEmpty()
    if (!approvedSha.matches(Regex("[0-9a-f]{40}")) || git("rev-parse", "HEAD") != approvedSha) {
      deny("APPROVED_SOURCE_SHA must match HEAD")
    }
    if (System.getenv("OWNER_APPROVAL_REFERENCE").isNullOrBlank()) {
      deny("record the owner's candidate-specific approval reference")
    }
    val approvedTasks = System.getenv("ELSEWHERE_APPROVED_APK_TASKS").orEmpty().split(Regex("\\s+"))
    if (packagingTask.get() !in approvedTasks) deny("this packaging task is outside the approved scope")

    // The protected upgrade workflow stages this tracked synthetic fixture byte-for-byte.
    val fixture = "app/src/androidTest/java/com/example/UpgradeRehearsalInstrumentedTest.kt"
    val stagedFixture = checkout.file(fixture).get().asFile
    val ci = System.getenv("GITHUB_ACTIONS") == "true"
    if (ci && stagedFixture.exists() &&
        !stagedFixture.readBytes().contentEquals(
          checkout.file("qa/device-upgrade/UpgradeRehearsalInstrumentedTest.kt").get().asFile.readBytes()
        )) deny("the staged upgrade fixture differs from its approved source")

    val status = git("status", "--porcelain=v1", if (ci) "--untracked-files=normal" else "--untracked-files=all")
    val approvedWorkflowFiles = if (ci) {
      setOf("?? $fixture", "?? pinned-v15-identity/", "?? pinned-v15-emulator/")
    } else {
      emptySet()
    }
    if (status.lineSequence().any { it.isNotEmpty() && it !in approvedWorkflowFiles }) {
      deny("the checkout has changes outside the approved commit")
    }
  }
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
  val repositoryDirectory = rootProject.layout.projectDirectory
  val modulePath = path
  val hasExcludedTasks = gradle.startParameter.excludedTaskNames.isNotEmpty()
  // AGP 9.1 APK producers. Gate the producers so aggregate, IDE, install and
  // instrumentation tasks inherit the check without blocking JVM tests.
  tasks.configureEach {
    if (this is PackageAndroidArtifact || this is BundleToApkTask ||
        this is BundleToStandaloneApkTask || this is ExtractApksTask
    ) {
      val approvalTaskName = "checkApkApprovalFor${name.replaceFirstChar { it.uppercaseChar() }}"
      dependsOn(approvalTaskName)
      doFirst {
        if (hasExcludedTasks) throw GradleException("APK-producing invocations must not exclude tasks")
      }
    }
  }
  val moduleTasks = tasks
  tasks.addRule(object : Rule {
    override fun getDescription() = "Pattern: checkApkApprovalFor<APK-producing task>"

    override fun apply(taskName: String) {
      val prefix = "checkApkApprovalFor"
      if (taskName.startsWith(prefix) && taskName.length > prefix.length) {
        val producer = taskName.removePrefix(prefix).replaceFirstChar { it.lowercaseChar() }
        moduleTasks.create<RequireApkApproval>(taskName) {
          checkout.set(repositoryDirectory)
          packagingTask.set("$modulePath:$producer")
        }
      }
    }
  })

  tasks.withType<Test>().configureEach {
    dependsOn(prepareRobolectricSdks)
    inputs.dir(robolectricSdkDirectory).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricSdkDirectory.get().asFile.absolutePath)
  }
}
