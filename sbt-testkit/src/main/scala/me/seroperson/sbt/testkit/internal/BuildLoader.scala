package me.seroperson.sbt.testkit.internal

import scala.io.Source
import scala.collection.*
import sbt.io.IO
import sbt.io.syntax.*
import java.io.File
import java.util.concurrent.ThreadLocalRandom
import java.net.URL
import java.util.jar.JarFile

private[testkit] object BuildLoader {

  def createTempBuild(id: String, sourceFiles: Map[String, String]): File = {
    val hex =
      String.format("%06x", ThreadLocalRandom.current().nextInt() & 0xffffff)
    val temp = new File(System.getProperty("java.io.tmpdir"), s"sbt-runner-$id-$hex")
    temp.mkdirs()
    temp.deleteOnExit()
    writeFilesToDirectory(temp, sourceFiles)
    temp
  }

  def writeFilesToDirectory(directory: File, sourceFiles: Map[String, String]): Unit = {
    sourceFiles.foreach { case (relativePath, content) =>
      val file = directory / relativePath
      IO.createDirectory(file.getParentFile)
      IO.write(file, content)
    }
  }
}

private[testkit] object ResourceLoader {

  def loadResourceAsString(resourcePath: String): String = {
    val classLoader = getClass.getClassLoader
    val inputStream = classLoader.getResourceAsStream(resourcePath)

    if (inputStream == null) {
      throw new IllegalArgumentException(
        s"Resource not found on classpath: $resourcePath\n" +
          s"Make sure the resource exists in src/test/resources/$resourcePath"
      )
    }

    try Source.fromInputStream(inputStream, "UTF-8").mkString
    finally inputStream.close()
  }

  def loadResourceDirectory(resourcePath: String, targetPrefix: String): Map[String, String] = {
    val classLoader = getClass.getClassLoader
    val resourceUrl = classLoader.getResource(resourcePath)

    if (resourceUrl == null) {
      throw new IllegalArgumentException(
        s"Resource directory not found on classpath: $resourcePath\n" +
          s"Make sure the directory exists in src/test/resources/$resourcePath"
      )
    }

    resourceUrl.getProtocol match {
      case "file" =>
        loadFromFilesystem(resourceUrl, resourcePath, targetPrefix)
      case "jar" =>
        loadFromJar(resourceUrl, resourcePath, targetPrefix)
      case protocol =>
        throw new IllegalArgumentException(
          s"Unsupported resource protocol: $protocol for resource: $resourcePath"
        )
    }
  }

  private def loadFromFilesystem(
      resourceUrl: URL,
      resourcePath: String,
      targetPrefix: String
  ): Map[String, String] = {
    val sourceDir = new File(resourceUrl.toURI)

    if (!sourceDir.isDirectory) {
      throw new IllegalArgumentException(
        s"Not a directory: ${sourceDir.getAbsolutePath}"
      )
    }

    def collectFiles(dir: File): List[File] = {
      val (dirs, files) = IO.listFiles(dir).partition(_.isDirectory)
      files.toList ++ dirs.flatMap(collectFiles)
    }

    val allFiles = collectFiles(sourceDir)

    allFiles.map { file =>
      val relativePath = file.relativeTo(sourceDir).get.getPath
      val targetPath = if (targetPrefix == ".") relativePath else s"$targetPrefix/$relativePath"
      val content = IO.read(file)
      targetPath -> content
    }.toMap
  }

  private def loadFromJar(
      resourceUrl: URL,
      resourcePath: String,
      targetPrefix: String
  ): Map[String, String] = {
    val jarPath = resourceUrl.getPath.substring(5, resourceUrl.getPath.indexOf("!"))
    val jarFile = new JarFile(jarPath)

    try {
      val entries = jarFile.entries()
      val resourcePathPrefix = if (resourcePath.endsWith("/")) resourcePath else resourcePath + "/"
      val filesMap = mutable.Map[String, String]()

      while (entries.hasMoreElements) {
        val entry = entries.nextElement()
        val entryName = entry.getName

        if (entryName.startsWith(resourcePathPrefix) && !entry.isDirectory) {
          val relativePath = entryName.substring(resourcePathPrefix.length)
          val targetPath = if (targetPrefix == ".") relativePath else s"$targetPrefix/$relativePath"
          val inputStream = jarFile.getInputStream(entry)
          try {
            val content = Source.fromInputStream(inputStream, "UTF-8").mkString
            filesMap += (targetPath -> content)
          } finally inputStream.close()
        }
      }

      filesMap.toMap
    } finally jarFile.close()
  }
}
