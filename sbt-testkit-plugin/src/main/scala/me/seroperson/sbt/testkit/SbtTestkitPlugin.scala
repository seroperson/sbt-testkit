package me.seroperson.sbt.testkit

import sbt.*
import sbt.Keys.*

object SbtTestkitPlugin extends AutoPlugin {

  sealed trait LaunchMode
  object LaunchMode {
    case object Jar extends LaunchMode
    case object Executable extends LaunchMode
  }

  object autoImport {
    @transient
    val sbtTestkitLaunchMode =
      settingKey[LaunchMode]("How to launch sbt in testkit tests (Jar or Executable)")
    val sbtTestkitLaunchJar =
      settingKey[File]("Path to sbt-launch.jar (used when launchMode is Jar)")
  }

  import autoImport.*

  override def projectSettings: Seq[Setting[?]] = Seq(
    sbtTestkitLaunchMode := LaunchMode.Executable,
    sbtTestkitLaunchJar := {
      val msg = "sbtTestkitLaunchJar must be set when sbtTestkitLaunchMode is Jar"
      throw new MessageOnlyException(msg)
    },
    libraryDependencies += "me.seroperson" %% "sbt-testkit" % SbtTestkitBuildInfo.version % Test,
    Test / fork := true,
    Test / javaOptions := {
      val base = (Test / javaOptions).value
      sbtTestkitLaunchMode.value match {
        case LaunchMode.Jar =>
          base :+ s"-Dsbt.launch.jar=${sbtTestkitLaunchJar.value.getAbsolutePath}"
        case LaunchMode.Executable =>
          base
      }
    }
  )
}
