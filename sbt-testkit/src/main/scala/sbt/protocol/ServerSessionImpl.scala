/*
 * Vendored from sbt 2.x develop branch
 *   protocol/src/main/scala/sbt/protocol/ServerSessionImpl.scala
 * Not yet present in the published sbt protocol module (latest published: 2.0.0-RC12)
 * Will be removed once an sbt release ships this file
 *
 * Local modifications:
 *  - `serializeJsonRpcRequest` and `serializeJsonRpcNotification` are inlined as private
 *    helpers in this file, because they were added to `Serialization` after RC12
 */

package sbt.protocol

import java.io.IOException
import java.net.{ Socket, SocketTimeoutException }
import java.util.concurrent.{ LinkedBlockingQueue, TimeUnit }
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.TimeoutException
import scala.annotation.tailrec
import scala.concurrent.duration.*
import sbt.internal.langserver.{ InitializeResult, SbtExecParams }
import sbt.protocol.codec.JsonProtocol.given
import sbt.internal.langserver.codec.JsonProtocol.given
import sbt.internal.protocol.codec.JsonRPCProtocol.given
import sbt.internal.protocol.*
import sbt.internal.util.JoinThread.*
import sjsonnew.{ JsonReader, JsonWriter }
import sjsonnew.support.scalajson.unsafe.{ CompactPrinter, Converter }
import scala.util.{ Failure, Success, Try }
import java.util.UUID

private[sbt] class ServerSessionImpl(
    socket: Socket,
    threadName: String = "sbt-server-session-read-thread"
) extends ServerSession {

  private val running = new AtomicBoolean(true)
  private val closed = new AtomicBoolean(false)

  protected final val out = socket.getOutputStream

  private val responses = new LinkedBlockingQueue[JsonRpcResponseMessage]
  private val notifications = new LinkedBlockingQueue[JsonRpcNotificationMessage]

  protected def onRequest(msg: JsonRpcRequestMessage): Unit = ()

  protected def onResponse(msg: JsonRpcResponseMessage): Unit = responses.put(msg)

  protected def onNotification(msg: JsonRpcNotificationMessage): Unit = notifications.put(msg)

  protected def onInvalidFrame(frame: Seq[Byte], errorDesc: String): Unit = ()

  protected def onClose(): Unit = ()

  private val readThread = new Thread(threadName) {
    setDaemon(true)
    override def run(): Unit = {
      try {
        val in = socket.getInputStream
        socket.setSoTimeout(ServerSessionImpl.ReadIoTimeout)
        while (running.get) {
          try {
            val frame = JsonRpcReader.read(in, running, onHeader = None)
            if (running.get) {
              Serialization
                .deserializeJsonMessage(frame)
                .fold(
                  errorDesc => onInvalidFrame(frame, errorDesc),
                  _ match {
                    case msg: JsonRpcRequestMessage      => onRequest(msg)
                    case msg: JsonRpcResponseMessage     => onResponse(msg)
                    case msg: JsonRpcNotificationMessage => onNotification(msg)
                  }
                )
            }
          } catch {
            case _: SocketTimeoutException => // re-check running
            case _: IOException            => running.set(false)
          }
        }
      } finally {
        close()
      }
    }
  }
  readThread.start()

  final override def isRunning: Boolean = running.get

  override def close(): Unit = if (closed.compareAndSet(false, true)) {
    running.set(false)
    try {
      out.close()
      socket.close()
    } catch { case _: IOException => }
    onClose()
    if (Thread.currentThread() != readThread)
      readThread.joinFor(ServerSessionImpl.ReadThreadDestroyTimeout)
  }

  override def nextId(): String = UUID.randomUUID.toString

  override def sendJsonRpc[A: JsonWriter](id: String, method: String, params: A): Try[Unit] =
    for {
      converted <- Converter.toJson(params)
      _ <- sendJsonRpc(JsonRpcRequestMessage("2.0", id, method, converted))
    } yield ()

  override def sendJsonRpc(message: JsonRpcRequestMessage): Try[Unit] =
    for {
      converted <- Converter.toJson(message)
      _ <- sendJsonRpcRaw(CompactPrinter(converted))
    } yield ()

  override def sendJsonRpcNotification[A: JsonWriter](method: String, params: A): Try[Unit] =
    for {
      converted <- Converter.toJson(params)
      _ <- sendJsonRpcRaw(
        CompactPrinter(
          Converter.toJson(JsonRpcNotificationMessage("2.0", method, converted)).get
        )
      )
    } yield ()

  override def sendJsonRpcResponse[A: JsonWriter](id: String, result: A): Try[Unit] =
    for {
      convertedResult <- Converter.toJson(result)
      convertedResponse <- Converter.toJson(
        JsonRpcResponseMessage("2.0", id, Some(convertedResult), None)
      )
      _ <- sendJsonRpcRaw(CompactPrinter(convertedResponse))
    } yield ()

  override def sendJsonRpcRaw(id: String, method: String, params: String): Try[Unit] =
    sendJsonRpcRaw(ServerSessionImpl.serializeJsonRpcRequest(id, method, params))

  override def sendJsonRpcNotificationRaw(method: String, params: String): Try[Unit] =
    sendJsonRpcRaw(ServerSessionImpl.serializeJsonRpcNotification(method, params))

  override def sendCommand(command: CommandMessage): Try[Unit] =
    sendJsonRpcRaw(Serialization.serializeCommandAsJsonMessage(command))

  private def sendJsonRpcRaw(message: String): Try[Unit] =
    Try(JsonRpcWriter.write(out, message))

  override def sendJsonRpcAwaitResult[R: JsonReader]: ServerSession.SendAwaitResult[R] =
    new ServerSession.SendAwaitResult[R] {
      override def apply[A: JsonWriter](method: String, params: A): Try[R] =
        apply(method, params, ServerSessionImpl.ResponseTimeout)

      override def apply[A: JsonWriter](
          method: String,
          params: A,
          timeout: FiniteDuration
      ): Try[R] = {
        val id = nextId()
        for {
          _ <- sendJsonRpc(id, method, params)
          result <- waitForResultInResponseMsg[R](timeout, id)
        } yield result
      }
    }

  override def initialize(
      timeout: FiniteDuration,
      subscribeToAll: Boolean
  ): Try[InitializeResult] = {
    /* Built as raw JSON because `subscribeToAll` is not on the published RC12
     * `InitializeOption`, it was added on the 2.x develop branch
     * Sending it raw means it reaches servers that understand it without breaking the
     * RC12 wire DTO
     */
    val optsJson =
      s"""{"skipAnalysis":true,"canWork":true,"subscribeToAll":$subscribeToAll}"""
    val paramsJson = s"""{"initializationOptions":$optsJson}"""
    val id = nextId()
    for {
      _ <- sendJsonRpcRaw(id, "initialize", paramsJson)
      result <- waitForResultInResponseMsg[InitializeResult](timeout, id)
    } yield result
  }

  private def pollUntil[A, B](
      queue: LinkedBlockingQueue[A],
      duration: FiniteDuration
  )(f: A => Option[B]): Try[B] = Try {
    val deadline = duration.fromNow
    @tailrec
    def impl(): B =
      Option(queue.poll(deadline.timeLeft.toMillis, TimeUnit.MILLISECONDS)) match {
        case None =>
          throw new TimeoutException(s"Timeout waiting for response after $duration")
        case Some(msg) =>
          f(msg) match {
            case Some(result) => result
            case None =>
              if (deadline.isOverdue())
                throw new TimeoutException(s"Timeout waiting for response after $duration")
              else impl()
          }
      }
    impl()
  }

  override def waitForResponseMsg(
      duration: FiniteDuration
  )(
      predicate: JsonRpcResponseMessage => Boolean
  ): Try[JsonRpcResponseMessage] =
    pollUntil(responses, duration)(msg => Option.when(predicate(msg))(msg))

  override def waitForResponseMsg(
      duration: FiniteDuration,
      id: String
  ): Try[JsonRpcResponseMessage] =
    waitForResponseMsg(duration)(_.id == id)

  override def waitForResultInResponseMsg[T: JsonReader](
      duration: FiniteDuration
  )(
      predicate: T => Boolean
  ): Try[T] =
    pollUntil(responses, duration) { msg =>
      for {
        result <- msg.result
        value <- Converter.fromJson[T](result).toOption
        if predicate(value)
      } yield value
    }

  override def waitForResultInResponseMsg[T: JsonReader](
      duration: FiniteDuration,
      id: String
  ): Try[T] =
    waitForResponseMsg(duration, id).flatMap { response =>
      response.result match {
        case Some(r) => Converter.fromJson[T](r)
        case None    => Failure(new RuntimeException(s"Response has no result: $response"))
      }
    }

  override def waitForNotificationMsg(
      duration: FiniteDuration
  )(
      predicate: JsonRpcNotificationMessage => Boolean
  ): Try[JsonRpcNotificationMessage] =
    pollUntil(notifications, duration)(msg => Option.when(predicate(msg))(msg))

  override def waitForParamsInNotificationMsg[T: JsonReader](
      duration: FiniteDuration
  )(
      predicate: T => Boolean
  ): Try[T] =
    pollUntil(notifications, duration) { msg =>
      for {
        params <- msg.params
        value <- Converter.fromJson[T](params).toOption
        if predicate(value)
      } yield value
    }

  override def shutdown(isAlive: => Boolean, destroy: () => Unit): Try[Unit] = {
    def waitForExit(isAlive: => Boolean, timeout: FiniteDuration): Unit = {
      val deadline = timeout.fromNow
      while (!deadline.isOverdue() && isAlive) Thread.sleep(10)
    }

    val result = for {
      _ <- sendJsonRpc(nextId(), "sbt/exec", SbtExecParams("shutdown"))
      _ = waitForExit(isAlive, ServerSessionImpl.GracefulShutdownTimeout)
      _ = if (isAlive) {
        destroy()
        waitForExit(isAlive, ServerSessionImpl.DestroyTimeout)
      }

      _ <-
        if (isAlive) {
          Failure(new IllegalStateException("sbt process failed to exit"))
        } else {
          Success(())
        }
    } yield ()

    close()

    result
  }
}

private[sbt] object ServerSessionImpl {
  val ReadIoTimeout: Int = 5000 // ms
  val ReadThreadDestroyTimeout: FiniteDuration = 5.seconds
  val ResponseTimeout: FiniteDuration = 1.minutes
  val GracefulShutdownTimeout: FiniteDuration = 5.seconds
  val DestroyTimeout: FiniteDuration = 10.seconds

  /* Inlined from sbt.protocol.Serialization on the 2.x develop branch
   * The published Serialization in RC12 does not yet have these helpers
   */
  private[protocol] def serializeJsonRpcRequest(id: String, method: String, params: String): String =
    s"""{ "jsonrpc": "2.0", "id": "$id", "method": "$method", "params": $params }"""

  private[protocol] def serializeJsonRpcNotification(method: String, params: String): String =
    s"""{ "jsonrpc": "2.0", "method": "$method", "params": $params }"""
}
