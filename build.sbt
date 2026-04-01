val sbtProtocolVersion = "2.0.0-RC9-bin-SNAPSHOT"
val ioVersion = "1.10.5"

ThisBuild / organization := "me.seroperson"
ThisBuild / version := "0.1.0-SNAPSHOT"
ThisBuild / scalaVersion := "3.8.2"
ThisBuild / resolvers += Resolver.mavenLocal

lazy val sbtTestkit = (project in file("sbt-testkit"))
  .settings(
    name := "sbt-testkit",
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
    crossScalaVersions := Seq("3.8.2", "2.12.21"),
    (pluginCrossBuild / sbtVersion) := {
      scalaBinaryVersion.value match {
        case "2.12" => "1.12.3"
        case _      => "2.0.0-RC10"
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
