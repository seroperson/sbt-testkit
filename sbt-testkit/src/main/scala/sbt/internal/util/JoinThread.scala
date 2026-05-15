/*
 * Vendored from sbt 2.x develop branch
 *   protocol/src/main/scala/sbt/internal/util/JoinThread.scala
 * Not yet present in the published sbt protocol module (latest published: 2.0.0-RC12)
 * Will be removed once an sbt release ships this file
 */

package sbt.internal.util

import scala.annotation.tailrec
import scala.concurrent.duration.*
import java.util.concurrent.TimeoutException

private[sbt] object JoinThread {
  extension (t: Thread) {
    def joinFor(duration: FiniteDuration): Unit = {
      val deadline = duration.fromNow
      @tailrec def impl(): Unit = {
        try {
          t.interrupt()
          t.join(10)
        } catch { case e: InterruptedException => }
        if (t.isAlive && !deadline.isOverdue()) impl()
      }
      impl()
      if (t.isAlive) {
        throw new TimeoutException(s"Unable to join thread $t after $duration")
      }
    }
  }
}
