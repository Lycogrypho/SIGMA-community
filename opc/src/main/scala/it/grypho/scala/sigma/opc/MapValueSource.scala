package it.grypho.scala.sigma.opc

import it.grypho.scala.sigma.core.behavior.{SignalValue, Subscription, Tag, ValueSource}
import scala.collection.mutable

/** Thread-safe in-memory [[it.grypho.scala.sigma.core.behavior.ValueSource ValueSource]] backed by a `HashMap`.
  *
  * Suitable for unit tests and simulation scenarios where values are injected
  * programmatically rather than read from a running process.
  *
  * @param initial pre-loaded values; defaults to an empty map
  */
final class MapValueSource(initial: Map[Tag, SignalValue] = Map.empty) extends ValueSource:

  private val lock      = new AnyRef
  private val store     = mutable.HashMap.from(initial)
  private val listeners = mutable.HashMap.empty[Tag, Set[SignalValue => Unit]]

  def read(tag: Tag): Option[SignalValue] =
    lock.synchronized { store.get(tag) }

  def write(tag: Tag, value: SignalValue): Unit =
    val toNotify = lock.synchronized {
      store.put(tag, value)
      listeners.getOrElse(tag, Set.empty)
    }
    toNotify.foreach(_(value))

  def subscribe(tag: Tag, listener: SignalValue => Unit): Subscription =
    lock.synchronized { listeners(tag) = listeners.getOrElse(tag, Set.empty) + listener }
    new Subscription:
      def cancel(): Unit = lock.synchronized {
        listeners.get(tag).foreach { s =>
          val remaining = s - listener
          if remaining.isEmpty then listeners.remove(tag)
          else listeners(tag) = remaining
        }
      }
