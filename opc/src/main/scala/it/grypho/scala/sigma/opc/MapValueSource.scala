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

  /** One subscription, so one function subscribed twice is two of them. `cancelled` is set by
    * `cancel()` and read before each delivery, since a write may hold the entry in the list it
    * took before the cancel (F_0047). */
  private final class Entry(val listener: SignalValue => Unit):
    @volatile var cancelled: Boolean = false

  private val lock      = new AnyRef
  private val store     = mutable.HashMap.from(initial)
  private val listeners = mutable.HashMap.empty[Tag, Vector[Entry]]

  def read(tag: Tag): Option[SignalValue] =
    lock.synchronized { store.get(tag) }

  def write(tag: Tag, value: SignalValue): Unit =
    val toNotify = lock.synchronized {
      store.put(tag, value)
      listeners.getOrElse(tag, Vector.empty)
    }
    toNotify.foreach(e => if !e.cancelled then e.listener(value))

  def subscribe(tag: Tag, listener: SignalValue => Unit): Subscription =
    val entry = new Entry(listener)
    lock.synchronized { listeners(tag) = listeners.getOrElse(tag, Vector.empty) :+ entry }
    new Subscription:
      def cancel(): Unit = lock.synchronized {
        entry.cancelled = true
        listeners.get(tag).foreach { es =>
          val remaining = es.filterNot(_ eq entry)
          if remaining.isEmpty then listeners.remove(tag)
          else listeners(tag) = remaining
        }
      }
