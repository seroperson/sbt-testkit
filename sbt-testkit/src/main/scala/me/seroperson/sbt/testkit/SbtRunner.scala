package me.seroperson.sbt.testkit

import java.io.{File, IOException}
import scala.concurrent.duration.*
import sbt.io.IO
import sbt.io.syntax.*
import sbt.protocol.ServerSession
import me.seroperson.sbt.testkit.internal.{BuildLoader, ForkedRunner}

/** Determines how sbt is launched */
enum SbtLaunchMode {

  /** Use an sbt shell script/binary */
  case SbtExec(file: File)

  /** Use sbt-launch.jar via `java -jar` */
  case SbtLaunchJar(file: File)
}

/**
 * Configuration for an SbtRunner instance
 *
 * @param launchMode How to launch sbt (exec or launch jar)
 * @param jvmOptions JVM options to pass to the forked sbt process
 * @param timeout Timeout for sbt operations
 * @param debugLogging Enable debug logging from the sbt process
 * @param detachStdio Whether to detach stdio in server mode
 * @param subscribeToAll Whether to subscribe to all sbt server events
 */
private final case class SbtRunnerConfig(
    launchMode: Option[SbtLaunchMode] = None,
    jvmOptions: Seq[String] = Seq.empty,
    timeout: FiniteDuration = 1.minute,
    debugLogging: Boolean = false,
    detachStdio: Boolean = true,
    subscribeToAll: Boolean = true
)

/**
 * Main API for running sbt builds in tests
 *
 * This trait represents a running sbt instance that can execute commands and tasks.
 * All instances run in a forked JVM process for complete isolation.
 *
 * Example usage:
 * {{{
 * val runner = SbtRunner.inTemp()
 *   .withBuildFile("name := \"test\"")
 *   .withSourceFile("src/main/scala/Hello.scala", "object Hello")
 *   .build()
 * try {
 *   val result = runner.run("compile")
 *   assert(result.succeeded)
 * } finally {
 *   runner.close()
 * }
 * }}}
 */
trait SbtRunner extends AutoCloseable {

  /** Unique identifier for this runner instance */
  def id: String

  /** The base directory of the sbt build */
  def baseDirectory: File

  /** The underlying server session for low-level protocol interaction */
  def session: ServerSession

  /**
   * Execute a single sbt task
   *
   * @param task The task to execute (e.g., "compile", "clean")
   * @return The result of the task execution
   */
  def run(task: String): TaskResult

  /**
   * Query an sbt setting value via `sbt/setting`
   *
   * @param setting The setting query (e.g., "root/name", "root/scalaVersion")
   * @return The result with the setting value as output string
   */
  def get(setting: String): TaskResult

  /**
   * Execute multiple sbt tasks
   *
   * @param tasks The names of the tasks to execute
   * @return The results of all task executions
   */
  def runBatch(tasks: String*): TaskResults

  /** Reload the sbt build, throws an exception if failed */
  def reload(): TaskResult = run("reload").getOrThrow()

  /**
   * Write content to a file in the build directory
   *
   * @param relativePath Path relative to the build directory
   * @param content File content
   */
  def writeFile(relativePath: String, content: String): Unit = {
    val file = baseDirectory / relativePath
    IO.createDirectory(file.getParentFile)
    IO.write(file, content)
  }

  /**
   * Read content from a file in the build directory
   *
   * @param relativePath Path relative to the build directory
   * @return File content
   */
  def readFile(relativePath: String): String = {
    val file = baseDirectory / relativePath
    if (!file.exists()) {
      throw new IOException(s"File not found: ${file.getAbsolutePath}")
    }
    IO.read(file)
  }

  /**
   * Check if a file exists in the build directory
   *
   * @param relativePath Path relative to the build directory
   * @return true if file exists
   */
  def fileExists(relativePath: String): Boolean =
    (baseDirectory / relativePath).exists()

  /** Clean up resources and shut down the sbt process */
  def close(): Unit

  /**
   * Touch a file (update its timestamp)
   *
   * @param relativePath Path relative to build directory
   */
  def touch(relativePath: String): Unit = {
    val file = baseDirectory / relativePath
    if (file.exists()) file.setLastModified(System.currentTimeMillis())
    else IO.touch(file)
  }

  /**
   * Delete a file or directory
   *
   * @param relativePath Path relative to build directory
   */
  def delete(relativePath: String): Unit =
    IO.delete(baseDirectory / relativePath)

  /**
   * Create a directory
   *
   * @param relativePath Path relative to build directory
   */
  def mkdir(relativePath: String): Unit =
    IO.createDirectory(baseDirectory / relativePath)

  /**
   * Copy a file
   *
   * @param sourcePath Source file path relative to build directory
   * @param destPath Destination file path relative to build directory
   */
  def copyFile(sourcePath: String, destPath: String): Unit =
    IO.copyFile(baseDirectory / sourcePath, baseDirectory / destPath)

  /**
   * Check if a file does not exist
   *
   * @param relativePath Path relative to build directory
   * @return true if file does not exist
   */
  def absent(relativePath: String): Boolean = !fileExists(relativePath)

  /**
   * Check if a file contains a specific string
   *
   * @param relativePath Path to the file (relative to build directory)
   * @param expected The expected string
   * @return true if file exists and contains the expected string
   */
  def checkFileContains(relativePath: String, expected: String): Boolean =
    fileExists(relativePath) && readFile(relativePath).contains(expected)
}

object SbtRunner {

  /**
   * Create a builder for a new temporary sbt build
   *
   * The build will be created in a temporary directory and cleaned up when closed.
   */
  /**
   * @return A builder for configuring the sbt runner
   */
  def inTemp(): SbtRunnerBuilder = new SbtRunnerBuilder(baseDirectory = None)

  /**
   * Create a builder that uses a specific directory for the build
   *
   * The directory will be used as-is and NOT cleaned up when closed.
   *
   * @param directory The directory to use for the build
   * @return A builder for configuring the sbt runner
   */
  def inDirectory(directory: File): SbtRunnerBuilder =
    new SbtRunnerBuilder(baseDirectory = Some(directory))
}

/**
 * Builder for configuring and creating SbtRunner instances
 *
 * Use the fluent API to configure the runner, then call `build()` to create it.
 */
final class SbtRunnerBuilder private[testkit] (
    private val baseDirectory: Option[File],
    private val config: SbtRunnerConfig = SbtRunnerConfig(),
    private val sourceFiles: Map[String, String] = Map.empty,
    private val deleteOnClose: Boolean = true
) {

  private def copy(
      baseDirectory: Option[File] = this.baseDirectory,
      config: SbtRunnerConfig = this.config,
      sourceFiles: Map[String, String] = this.sourceFiles,
      deleteOnClose: Boolean = this.deleteOnClose
  ): SbtRunnerBuilder = new SbtRunnerBuilder(baseDirectory, config, sourceFiles, deleteOnClose)

  /**
   * Set the sbt executable (shell script / binary) to use
   *
   * @param exec Path to the sbt executable (e.g., new File("/usr/bin/sbt"))
   * @return Updated builder
   */
  def withSbtExec(exec: File): SbtRunnerBuilder =
    copy(config = config.copy(launchMode = Some(SbtLaunchMode.SbtExec(exec))))

  /**
   * Set the sbt-launch.jar to use
   *
   * The jar will be invoked as `java [jvmOptions] -jar <jar>`, which is how the
   * sbt launcher works when built from sources (bundledLauncherProj / Compile / packageBin).
   *
   * @param jar Path to sbt-launch.jar
   * @return Updated builder
   */
  def withSbtLaunchJar(jar: File): SbtRunnerBuilder =
    copy(config = config.copy(launchMode = Some(SbtLaunchMode.SbtLaunchJar(jar))))

  /**
   * Set whether to subscribe to all sbt server events
   *
   * @param subscribe true to receive all events, false to receive only owned events
   * @return Updated builder
   */
  def withSubscribeToAll(subscribe: Boolean): SbtRunnerBuilder =
    copy(config = config.copy(subscribeToAll = subscribe))

  /**
   * Set whether to delete the build directory when the runner is closed
   *
   * @param delete true to delete on close (default), false to keep
   * @return Updated builder
   */
  def withDeleteOnClose(delete: Boolean): SbtRunnerBuilder =
    copy(deleteOnClose = delete)

  /**
   * Add JVM options for the forked sbt process
   *
   * @param options JVM options (e.g., "-Xmx2G")
   * @return Updated builder
   */
  def withJvmOptions(options: String*): SbtRunnerBuilder =
    copy(config = config.copy(jvmOptions = options))

  /**
   * Set the timeout for sbt operations
   *
   * @param timeout Timeout duration
   * @return Updated builder
   */
  def withTimeout(timeout: FiniteDuration): SbtRunnerBuilder =
    copy(config = config.copy(timeout = timeout))

  /**
   * Enable debug logging from the sbt process
   *
   * @return Updated builder
   */
  def withDebugLogging(): SbtRunnerBuilder =
    copy(config = config.copy(debugLogging = true))

  /**
   * Keep `System.in`/`System.out`/`System.err` connected in the sbt server process
   *
   * By default, sbt server mode uses `--detach-stdio` which closes the console
   * terminal streams. Call this method when the task under test needs stdio access.
   */
  def withAttachedStdio(): SbtRunnerBuilder =
    copy(config = config.copy(detachStdio = false))

  /**
   * Set the content of build.sbt
   *
   * @param content The build.sbt content
   * @return Updated builder
   */
  def withBuildFile(content: String): SbtRunnerBuilder =
    withSourceFile("build.sbt", content)

  /**
   * Set `project/build.properties` from a map of key-value pairs
   *
   * @param props Properties to write (e.g., Map("sbt.version" -> "2.0.0-RC10"))
   * @return Updated builder
   */
  def withBuildProperties(props: Map[String, String]): SbtRunnerBuilder = {
    val content = props.map { case (k, v) => s"$k=$v" }.mkString("\n")
    withSourceFile("project/build.properties", content)
  }

  /**
   * Set the sbt version to use
   * This method overwrites `project/build.properties` file.
   *
   * @param version The sbt version (e.g., "1.12.5")
   * @return Updated builder
   */
  def withSbtVersion(version: String): SbtRunnerBuilder =
    withBuildProperties(Map("sbt.version" -> version))

  /**
   * Add a source file with explicit content
   *
   * @param relativePath Path relative to build directory (e.g., "src/main/scala/Hello.scala")
   * @param content File content
   * @return Updated builder
   */
  def withSourceFile(relativePath: String, content: String): SbtRunnerBuilder =
    copy(sourceFiles = sourceFiles + (relativePath -> content))

  /**
   * Add a source file loaded from test resources
   *
   * The file will be loaded from classpath resources and written to the build directory.
   *
   * @param resourcePath Path to the resource file (e.g., "sbt-tests/example/build.sbt")
   * @param targetPath Target path relative to build directory (e.g., "build.sbt")
   * @return Updated builder
   */
  def withSourceFileFromResources(resourcePath: String, targetPath: String): SbtRunnerBuilder = {
    val content = internal.ResourceLoader.loadResourceAsString(resourcePath)
    copy(sourceFiles = sourceFiles + (targetPath -> content))
  }

  /**
   * Add a directory loaded recursively from classpath resources
   *
   * All files in the resource directory will be copied to the build directory,
   * preserving the directory structure.
   *
   * @param resourcePath Path to the resource directory (e.g., "sbt-tests/simple-project")
   * @param targetPath Target path relative to build directory (e.g., "." for root, "subproject" for a subproject)
   * @return Updated builder
   */
  def withDirectoryFromResources(
      resourcePath: String,
      targetPath: String = "."
  ): SbtRunnerBuilder = {
    val filesMap = internal.ResourceLoader.loadResourceDirectory(resourcePath, targetPath)
    copy(sourceFiles = sourceFiles ++ filesMap)
  }

  /**
   * Run a test body against multiple sbt versions sequentially
   *
   * For each version, a fresh SbtRunner is built (with that version set in
   * `project/build.properties`, which gets overridden), the test body is
   * executed, and the runner is closed - regardless of whether the body
   * succeeds or throws.
   *
   * Example:
   * {{{
   * SbtRunner.inTemp()
   *   .withBuildFile("name := \"test\"")
   *   .forSbtVersions("1.10.7", "2.0.0-RC10") { runner =>
   *     assert(runner.run("compile").succeeded)
   *   }
   * }}}
   *
   * @param versions sbt versions to test against
   * @param body Test body that receives a running SbtRunner
   */
  def forSbtVersions(versions: String*)(body: SbtRunner => Unit): Unit = {
    versions.foreach { version =>
      val runner = withSbtVersion(version).build()
      try body(runner)
      finally runner.close()
    }
  }

  /**
   * Build and start the SbtRunner
   *
   * @return A running SbtRunner instance
   */
  def build(): SbtRunner = {
    val id = ForkedRunner.allocateId()
    val buildDir = baseDirectory match {
      case Some(dir) =>
        BuildLoader.writeFilesToDirectory(dir, sourceFiles)
        dir
      case None =>
        BuildLoader.createTempBuild(id, sourceFiles)
    }

    ForkedRunner.start(id, buildDir, config, deleteOnClose)
  }
}
