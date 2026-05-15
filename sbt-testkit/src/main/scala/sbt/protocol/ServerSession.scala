/*
 * Vendored from sbt 2.x develop branch
 *   protocol/src/main/scala/sbt/protocol/ServerSession.scala
 * Not yet present in the published sbt protocol module (latest published: 2.0.0-RC12)
 * Will be removed once an sbt release ships this file
 */

package sbt.protocol

import java.io.{ File, IOException }
import java.util.concurrent.TimeoutException
import scala.concurrent.duration.*
import scala.util.Try
import sbt.io.IO
import sbt.internal.langserver.InitializeResult
import sbt.internal.protocol.*
import sjsonnew.{ JsonReader, JsonWriter }

/**
 * Public API for a client session with a running sbt server
 */
trait ServerSession extends AutoCloseable {

  def nextId(): String

  def isRunning: Boolean

  def sendJsonRpc[A: JsonWriter](id: String, method: String, params: A): Try[Unit]

  def sendJsonRpc(message: JsonRpcRequestMessage): Try[Unit]

  def sendJsonRpcNotification[A: JsonWriter](method: String, params: A): Try[Unit]

  def sendJsonRpcResponse[A: JsonWriter](id: String, result: A): Try[Unit]

  private[sbt] def sendJsonRpcNotificationRaw(method: String, params: String): Try[Unit]

  private[sbt] def sendJsonRpcRaw(id: String, method: String, params: String): Try[Unit]

  private[sbt] def sendCommand(command: CommandMessage): Try[Unit]

  def sendJsonRpcAwaitResult[R: JsonReader]: ServerSession.SendAwaitResult[R]

  def initialize(timeout: FiniteDuration, subscribeToAll: Boolean): Try[InitializeResult]

  def waitForResponseMsg(
      duration: FiniteDuration
  )(
      predicate: JsonRpcResponseMessage => Boolean
  ): Try[JsonRpcResponseMessage]

  def waitForResponseMsg(duration: FiniteDuration, id: String): Try[JsonRpcResponseMessage]

  def waitForResultInResponseMsg[T: JsonReader](
      duration: FiniteDuration
  )(
      predicate: T => Boolean
  ): Try[T]

  def waitForResultInResponseMsg[T: JsonReader](duration: FiniteDuration, id: String): Try[T]

  def waitForNotificationMsg(
      duration: FiniteDuration
  )(
      predicate: JsonRpcNotificationMessage => Boolean
  ): Try[JsonRpcNotificationMessage]

  def waitForParamsInNotificationMsg[T: JsonReader](
      duration: FiniteDuration
  )(
      predicate: T => Boolean
  ): Try[T]

  def shutdown(isAlive: => Boolean, destroy: () => Unit): Try[Unit]
}

object ServerSession {

  trait SendAwaitResult[R] {
    def apply[A: JsonWriter](method: String, params: A): Try[R]
    def apply[A: JsonWriter](method: String, params: A, timeout: FiniteDuration): Try[R]
  }

  private val PortfileTimeout: FiniteDuration = 1.minute
  private val PortfileLogInterval: FiniteDuration = 10.seconds

  def connect(portfile: File): ServerSession = {
    val (socket, _) = ClientSocket.socket(portfile, false)
    new ServerSessionImpl(socket)
  }

  def waitForPortfile(portfile: File, isAlive: => Boolean): Unit =
    waitForPortfile(portfile, isAlive, PortfileTimeout, _ => ())

  def waitForPortfile(portfile: File, isAlive: => Boolean, duration: FiniteDuration): Unit =
    waitForPortfile(portfile, isAlive, duration, _ => ())

  def waitForPortfile(
      portfile: File,
      isAlive: => Boolean,
      duration: FiniteDuration,
      log: String => Unit
  ): Unit = {
    def portfileIsEmpty(): Boolean =
      try IO.read(portfile).isEmpty
      catch { case _: IOException => true }

    log(s"Waiting up to $duration for sbt to be ready ...")

    val deadline = duration.fromNow
    var nextLog = PortfileLogInterval.fromNow

    while (portfileIsEmpty() && !deadline.isOverdue() && isAlive) {
      if (nextLog.isOverdue()) {
        log("Still waiting for sbt ...")
        nextLog = PortfileLogInterval.fromNow
      }
      Thread.sleep(10)
    }

    if (deadline.isOverdue())
      throw new TimeoutException(
        s"${portfile.getAbsolutePath} was not created within $duration"
      )

    if (!isAlive)
      throw new RuntimeException("sbt process unexpectedly terminated")
  }

}
