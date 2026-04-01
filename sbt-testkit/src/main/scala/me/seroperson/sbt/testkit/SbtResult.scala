package me.seroperson.sbt.testkit

/**
 * Result of executing a single sbt task
 *
 * @param taskName The name of the task that was executed
 * @param logs All log messages captured during task execution
 * @param output The raw output from the task, or an exception if the task failed
 */
final case class TaskResult(
    taskName: String,
    logs: Seq[String],
    output: Either[Throwable, String]
) {

  val succeeded: Boolean = output.isRight

  /**
   * Get log messages filtered by level
   *
   * @param level Minimum log level to include (e.g., "info", "warn", "error")
   * @return Filtered log messages
   */
  def logsByLevel(level: String): Seq[String] = {
    val levelPattern = s"\\[$level\\]".r
    logs.filter(line => levelPattern.findFirstIn(line).isDefined)
  }

  /**
   * Check if logs contain a specific pattern
   *
   * @param pattern String to search for in logs
   * @return true if pattern is found
   */
  def logsContain(pattern: String): Boolean = {
    logs.exists(_.contains(pattern))
  }

  /**
   * Throw an exception if the task failed
   *
   * @return this result if successful
   * @throws RuntimeException if the task failed
   */
  def getOrThrow(): TaskResult = {
    if (!succeeded) {
      val errorLogs = logsByLevel("error").mkString("\n")
      throw new RuntimeException(
        s"Task '$taskName' failed.\nError logs:\n$errorLogs"
      )
    }
    this
  }
}

/**
 * Collection of results from executing multiple tasks
 *
 * @param results Map of task names to their results
 */
final case class TaskResults(results: Map[String, TaskResult]) {

  /**
   * Get the result for a specific task
   *
   * @param taskName Name of the task
   * @return The task result
   * @throws NoSuchElementException if task not found
   */
  def get(taskName: String): TaskResult = {
    results.getOrElse(
      taskName,
      throw new NoSuchElementException(
        s"No result found for task '$taskName'. Available tasks: ${results.keys.mkString(", ")}"
      )
    )
  }

  /**
   * Check if a predicate holds for all task results
   *
   * @param predicate Function to test each result
   * @return true if predicate holds for all results
   */
  def all(predicate: TaskResult => Boolean): Boolean =
    results.values.forall(predicate)

  /**
   * Check if all tasks succeeded
   *
   * @return true if all tasks succeeded
   */
  def allSucceeded: Boolean = all(_.succeeded)

  /**
   * Get all task results as a sequence
   *
   * @return Sequence of all results
   */
  def toSeq: Seq[TaskResult] = results.values.toSeq

  /**
   * Iterate over all task results
   *
   * @param f Function to apply to each result
   */
  def foreach(f: TaskResult => Unit): Unit = results.values.foreach(f)

  /**
   * Map over task results
   *
   * @param f Function to apply to each result
   * @return Mapped results
   */
  def map[A](f: TaskResult => A): Seq[A] = results.values.map(f).toSeq

  /**
   * Filter task results by a predicate
   *
   * @param predicate Function to test each result
   * @return Filtered results
   */
  def filter(predicate: TaskResult => Boolean): TaskResults =
    TaskResults(results.filter { case (_, result) => predicate(result) })

  /**
   * Get all failed task results
   *
   * @return Results for tasks that failed
   */
  def failures: TaskResults = filter(!_.succeeded)

  /**
   * Get all successful task results
   *
   * @return Results for tasks that succeeded
   */
  def successes: TaskResults = filter(_.succeeded)

  /**
   * Throw an exception if any task failed
   *
   * @return this if all tasks succeeded
   * @throws RuntimeException if any task failed
   */
  def getOrThrow(): TaskResults = {
    val failed = failures
    if (failed.results.nonEmpty) {
      val failureDetails = failed.results
        .map { case (name, result) =>
          val errors = result.logsByLevel("error").mkString("\n  ")
          s"$name:\n  $errors"
        }
        .mkString("\n")
      throw new RuntimeException(
        s"${failed.results.size} task(s) failed:\n$failureDetails"
      )
    }
    this
  }
}

object TaskResults {

  /**
   * Create TaskResults from a sequence of results
   *
   * @param results Sequence of task results
   * @return TaskResults collection
   */
  def apply(results: Seq[TaskResult]): TaskResults =
    TaskResults(Map(results.map(r => r.taskName -> r)*))

  val empty: TaskResults = TaskResults(Map.empty[String, TaskResult])
}
