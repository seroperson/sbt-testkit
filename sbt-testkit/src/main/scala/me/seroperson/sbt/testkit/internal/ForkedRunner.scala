package me.seroperson.sbt.testkit.internal

import me.seroperson.sbt.testkit.*
import sbt.internal.langserver.SbtExecParams
import sbt.internal.langserver.codec.JsonProtocol.given
import sbt.io.IO
import sbt.io.syntax.*
import sbt.protocol.{ServerSession, SettingQuery, SettingQuerySuccess}
import sbt.protocol.codec.JsonProtocol.given
import sjsonnew.support.scalajson.unsafe.CompactPrinter
import sjsonnew.shaded.scalajson.ast.unsafe.*
import java.io.File
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import scala.concurrent.duration.*
import scala.sys.process.{Process, ProcessLogger}
import scala.util.Try

private[testkit] class ForkedRunner private (
    val id: String,
    val baseDirectory: File,
    val session: ServerSession,
    config: SbtRunnerConfig,
    process: Process,
    deleteOnClose: Boolean
) extends SbtRunner {

  private val logCapture = new LogCapture()
  private val notificationDrainerRunning = new AtomicBoolean(true)

  // Drains server notifications and logs them, so application output is visible
  private val notificationDrainer = new Thread(s"sbt-testkit-notification-drainer-$id") {
    setDaemon(true)
    override def run(): Unit =
      while (notificationDrainerRunning.get && session.isRunning) {
        session.waitForNotificationMsg(1.second)(_ => true).foreach { msg =>
          // Extract message text from notification params
          val text = msg.params match {
            case Some(obj: JObject) =>
              obj.value.collectFirst { case JField("message", JString(s)) => s }
                .getOrElse(CompactPrinter(obj))
            case Some(other) => CompactPrinter(other)
            case None => ""
          }
          if (text.nonEmpty) {
            logCapture.addLine(text)
            if (config.debugLogging) hostLog(text)
          }
        }
      }
  }
  notificationDrainer.start()

  override def run(task: String): TaskResult = {
    logCapture.clear()

    val requestId = session.nextId()
    val result = for {
      _ <- session.sendJsonRpc(requestId, "sbt/exec", SbtExecParams(task))
      response <- session.waitForResponseMsg(config.timeout, requestId)
      output = response.error match {
        case Some(err) => Left(new RuntimeException(err.message))
        case None      => Right(response.result.map(CompactPrinter.apply).getOrElse(""))
      }
    } yield TaskResult(
      taskName = task,
      logs = logCapture.getLogs(),
      output = output
    )

    result.fold(
      ex =>
        TaskResult(
          taskName = task,
          logs = logCapture.getLogs(),
          output = Left(ex)
        ),
      identity
    )
  }

  override def get(setting: String): TaskResult = {
    logCapture.clear()

    val requestId = session.nextId()
    val result = for {
      _ <- session.sendJsonRpc(requestId, "sbt/setting", SettingQuery(setting))
      response <- session.waitForResultInResponseMsg[SettingQuerySuccess](
        config.timeout,
        requestId
      )
    } yield TaskResult(
      taskName = setting,
      logs = logCapture.getLogs(),
      output = Right(CompactPrinter(response.value))
    )

    result.fold(
      ex =>
        TaskResult(
          taskName = setting,
          logs = logCapture.getLogs(),
          output = Left(ex)
        ),
      identity
    )
  }

  override def runBatch(tasks: String*): TaskResults = {
    val results = tasks.map(run)
    TaskResults(Map(results.map(r => r.taskName -> r)*))
  }

  override def close(): Unit =
    try {
      notificationDrainerRunning.set(false)
      notificationDrainer.join(2000)
      hostLog("Shutting down sbt instance")
      session.shutdown(process.isAlive, () => process.destroy()).get
    } finally {
      if (deleteOnClose) {
        try IO.delete(baseDirectory)
        catch {
          case e: Exception =>
            hostLog(s"Warning: Failed to delete build directory: ${e.getMessage}")
        }
      }
    }

  private def hostLog(s: String): Unit =
    ForkedRunner.hostLog(id, s)
}

private[testkit] object ForkedRunner {

  private val StaticJvmSbtArgs =
    Seq("-Dsbt.banner=false", "-Djline.terminal=none")
  private val ServerArg = "--server"
  private val DetachStdioArg = "--detach-stdio"
  private val LaunchJarProperty = "sbt.launch.jar"
  private val PortfileTimeout = 1.minute

  private val nextId = new AtomicInteger(1)

  def allocateId(): String = nextId.getAndIncrement().toString

  def start(
      id: String,
      buildDir: File,
      config: SbtRunnerConfig,
      deleteOnClose: Boolean
  ): ForkedRunner = {
    hostLog(id, s"Starting sbt instance")

    val sbtArgs =
      Seq(ServerArg) ++ (if (config.detachStdio) Seq(DetachStdioArg) else Seq.empty)
    val jvmOptions = config.jvmOptions ++ StaticJvmSbtArgs

    val sbtLaunch = config.launchMode
      .orElse(
        Option(System.getProperty(LaunchJarProperty))
          .map { path =>
            val jFile = new File(path)
            SbtLaunchMode.SbtLaunchJar(jFile)
          }
      )
      .getOrElse(SbtLaunchMode.SbtExec(findSbtExecutable()))

    val process = sbtLaunch match {
      case SbtLaunchMode.SbtLaunchJar(jar) =>
        val command =
          Seq("java") ++ jvmOptions ++ Seq("-jar", jar.getAbsolutePath) ++ sbtArgs
        forkProcess(id, command, buildDir)

      case SbtLaunchMode.SbtExec(exec) =>
        val command =
          Seq(exec.getAbsolutePath) ++ jvmOptions.map(opt => s"-J$opt") ++ sbtArgs
        forkProcess(id, command, buildDir)
    }

    val portfile = buildDir / "project" / "target" / "active.json"
    ServerSession.waitForPortfile(
      portfile,
      process.isAlive,
      PortfileTimeout,
      s => hostLog(id, s)
    )

    val session = ServerSession.connect(portfile)
    session.initialize(config.timeout, subscribeToAll = config.subscribeToAll)

    hostLog(id, "sbt instance initialized successfully")

    new ForkedRunner(id, buildDir, session, config, process, deleteOnClose)
  }

  private[testkit] def findSbtExecutable(): File = {
    val sbtCommand = if (isWindows) "sbt.bat" else "sbt"
    val pathDirs = Option(System.getenv("PATH"))
      .getOrElse("")
      .split(File.pathSeparator)
      .map(new File(_))

    pathDirs
      .flatMap { dir =>
        val sbtExec = new File(dir, sbtCommand)
        if (sbtExec.exists() && sbtExec.canExecute) Some(sbtExec) else None
      }
      .headOption
      .getOrElse {
        throw new RuntimeException(
          s"sbt executable not found in PATH and system property '$LaunchJarProperty' is not set.\n" +
            s"Either install sbt in PATH or set '$LaunchJarProperty' to the path of sbt-launch.jar."
        )
      }
  }

  private def forkProcess(id: String, command: Seq[String], buildDir: File): Process = {
    hostLog(id, s"- buildDir: $buildDir")
    hostLog(id, s"- command: ${command.mkString(" ")}")
    val logger = ProcessLogger(
      line => hostLog(id, line),
      line => hostLog(id, line)
    )
    Process(command, buildDir).run(logger)
  }

  private def isWindows: Boolean =
    System.getProperty("os.name").toLowerCase.contains("windows")

  private[testkit] def hostLog(id: String, s: String): Unit =
    println(s"""[${scala.Console.CYAN}sbt-runner:$id${scala.Console.RESET}] $s""")
}
