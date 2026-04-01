package me.seroperson.sbt.testkit

import org.scalatest.funsuite.AnyFunSuite

class SbtRunnerSpec extends AnyFunSuite {

  test("create temporary build and compile simple project") {
    val runner = SbtRunner
      .inTemp()
      .withBuildFile(
        """name := "test-project"
          |scalaVersion := "2.13.15"
          |""".stripMargin
      )
      .withSourceFile(
        "src/main/scala/Hello.scala",
        "object Hello { def main(args: Array[String]): Unit = println(\"hello\") }"
      )
      .build()

    try {
      val result = runner.run("compile")
      assert(result.succeeded, s"Compilation should succeed")
    } finally {
      runner.close()
    }
  }

  test("handle compilation failure gracefully") {
    val runner = SbtRunner
      .inTemp()
      .withBuildFile(
        """name := "test"
          |scalaVersion := "2.13.15"
          |""".stripMargin
      )
      .withSourceFile(
        "src/main/scala/Broken.scala",
        "object Broken { val x: Int = \"not an int\" }"
      )
      .build()

    try {
      val result = runner.run("compile")
      assert(!result.succeeded, "Compilation should fail for broken code")
    } finally {
      runner.close()
    }
  }

  test("get setting returns its value") {
    val runner = SbtRunner
      .inTemp()
      .withBuildFile(
        """lazy val root = (project in file("."))
          |  .settings(
          |    name := "my-show-test",
          |    scalaVersion := "2.13.15"
          |  )
          |""".stripMargin
      )
      .build()

    try {
      val result = runner.get("root/name")
      assert(result.succeeded, s"get should succeed, got: ${result.output}")
      assert(
        result.output == Right("\"my-show-test\""),
        s"Output should equal the project name, got: ${result.output}"
      )
    } finally {
      runner.close()
    }
  }
}
