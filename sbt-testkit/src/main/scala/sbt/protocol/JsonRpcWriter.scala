/*
 * Vendored from sbt 2.x develop branch
 *   protocol/src/main/scala/sbt/protocol/JsonRpcWriter.scala
 * Not yet present in the published sbt protocol module (latest published: 2.0.0-RC12)
 * Will be removed once an sbt release ships this file
 */

package sbt.protocol

import java.io.OutputStream

object JsonRpcWriter {

  def write(out: OutputStream, message: String): Unit = {
    val bytes = message.getBytes("UTF-8")
    writeLine(out, s"Content-Length: ${bytes.length + 2}".getBytes("UTF-8"))
    writeLine(out, Array.emptyByteArray)
    writeLine(out, bytes)
  }

  def writeLine(out: OutputStream, bytes: Array[Byte]): Unit = {
    if (bytes.nonEmpty) out.write(bytes)
    out.write('\r'.toByte.toInt)
    out.write('\n'.toByte.toInt)
    out.flush()
  }
}
