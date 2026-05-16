val sbtProtocolVersion = "2.0.0-RC12"
val ioVersion = "1.10.5"

lazy val scala212 = "2.12.21"
lazy val scala3 = "3.8.2"

ThisBuild / organization := "me.seroperson"
ThisBuild / scalaVersion := scala3

// Publishing settings
ThisBuild / licenses := List("MIT" -> url("https://opensource.org/licenses/MIT"))
ThisBuild / homepage := Some(url("https://github.com/seroperson/sbt-testkit"))
ThisBuild / scmInfo := Some(
  ScmInfo(
    url("https://github.com/seroperson/sbt-testkit"),
    "scm:git:git://github.com/seroperson/sbt-testkit.git",
    Some("scm:git:ssh://git@github.com/seroperson/sbt-testkit.git")
  )
)
ThisBuild / developers := List(
  Developer(
    id = "seroperson",
    name = "Daniil Sivak",
    email = "seroperson@gmail.com",
    url = url("https://seroperson.me/")
  )
)

LocalRootProject / name := "sbt-testkit-root"
LocalRootProject / publish / skip := true
LocalRootProject / publishLocal / skip := true
LocalRootProject / publishM2 / skip := true

lazy val sbtTestkit = (project in file("sbt-testkit"))
  .settings(
    name := "sbt-testkit",
    crossScalaVersions := Seq(scala3),
    libraryDependencies ++= Seq(
      "org.scala-sbt" %% "protocol" % sbtProtocolVersion,
      "org.scala-sbt" %% "io" % ioVersion,
      "org.scalatest" %% "scalatest" % "3.2.19" % Test,
    ),
    Test / fork := true,
    Test / testForkedParallel := false,
  )

lazy val sbtTestkitPlugin = (project in file("sbt-testkit-plugin"))
  .enablePlugins(SbtPlugin)
  .settings(
    name := "sbt-testkit-plugin",
    crossScalaVersions := Seq(scala3, scala212),
    (pluginCrossBuild / sbtVersion) := {
      scalaBinaryVersion.value match {
        case "2.12" => "1.12.3"
        case _      => "2.0.0-RC12"
      }
    },
    Compile / sourceGenerators += Def.task {
      val file = (Compile / sourceManaged).value / "me" / "seroperson" / "sbt" / "testkit" / "SbtTestkitBuildInfo.scala"
      val scalaCode = scalaBinaryVersion.value match {
        case "2.12" =>
          s"""package me.seroperson.sbt.testkit
             |private[testkit] object SbtTestkitBuildInfo {
             |  val version: String = "${version.value}"
             |}
             |""".stripMargin
        case _ =>
          s"""package me.seroperson.sbt.testkit
             |private[testkit] object SbtTestkitBuildInfo:
             |  val version: String = "${version.value}"
             |""".stripMargin
      }
      IO.write(file, scalaCode)
      Seq(file)
    }.taskValue,
  )
