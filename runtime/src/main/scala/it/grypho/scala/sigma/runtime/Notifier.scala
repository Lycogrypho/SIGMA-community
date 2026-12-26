package it.grypho.scala.sigma.runtime

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import scala.util.control.NonFatal

/** The listener calls of a simulation, delivered in the order of the changes that caused them
  * and never under a simulation lock (SIGMA F_0121).
  *
  * A source [[enqueue]]s a change's calls while it still holds its own lock, so the queue's order
  * is the order in which the changes were made, whatever thread made them. It then calls
  * [[drain]] after releasing the lock. One thread drains at a time; a thread that finds another
  * draining leaves its calls to it. Before this, each thread called the listeners itself once
  * out of the lock, so the ticker and an OPC write could deliver one node's values out of order,
  * the older one last.
  *
  * [[holding]] defers draining on the calling thread while it holds a lock of its own, as
  * [[CellRun]] does around a tick: a listener updates an OPC node, and an OPC write waiting for
  * that lock must not be waited for by it.
  *
  * A listener that throws is skipped and logged: the next ones still run.
  */
final class Notifier:

  private val queue    = new ConcurrentLinkedQueue[() => Unit]()
  private val draining = new AtomicBoolean(false)
  private val held     = ThreadLocal.withInitial[Int](() => 0)

  /** How many [[holding]] calls this thread is inside. */
  private def depth: Int = held.get() // get-ok: ThreadLocal.get, not Option.get

  /** Queue `calls`, in order. Call it while holding the lock under which the change was made. */
  def enqueue(calls: Iterable[() => Unit]): Unit = calls.foreach(queue.add)

  /** Run `body` with draining deferred on this thread, then drain. */
  def holding[A](body: => A): A =
    held.set(depth + 1)
    val result =
      try body
      finally held.set(depth - 1)
    drain()
    result

  /** Deliver every queued call, unless this thread is [[holding]] or another thread is draining.
    * The check after releasing the flag catches a call queued just as the drainer finished. */
  def drain(): Unit =
    while depth == 0 && !queue.isEmpty && draining.compareAndSet(false, true) do
      try
        // poll answers null when empty: absorbed at the boundary (SIGMA F_0021).
        Iterator.continually(Option(queue.poll())).takeWhile(_.isDefined).flatten.foreach { call =>
          try call()
          catch case NonFatal(e) => System.err.println(s"[sigma-sim] a listener failed: $e")
        }
      finally draining.set(false)
