package me.seroperson.sbt.testkit.internal

import scala.collection.mutable

private[testkit] class LogCapture {
  private val buffer = mutable.ArrayBuffer[String]()

  def addLine(line: String): Unit = {
    if (line.nonEmpty) {
      buffer += line
    }
  }

  def getLogs(): Seq[String] = buffer.toSeq

  def clear(): Unit = buffer.clear()

  def size: Int = buffer.size

  def contains(pattern: String): Boolean =
    buffer.exists(_.contains(pattern))

  def filter(predicate: String => Boolean): Seq[String] =
    buffer.filter(predicate).toSeq
}
