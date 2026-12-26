package it.grypho.scala.sigma.core.behavior

/* The port and the wire facts live in `sigma-signals` since SIGMA F_0093 (decided, option 3),
 * so `sigma-comm`'s clients and AIACE's controller application name the same types without the
 * model. Re-exported here so every source naming them through `core.behavior` is unchanged:
 * one definition, two spellings of its path. */
export it.grypho.scala.sigma.signals.{BoolSignal, IntSignal, RealSignal, SignalValue, Subscription,
  TextSignal, ValueSource, WordOrder, WriteResult}

/* `Tag` is aliased by hand, not exported: Scala 3.9 exports an opaque type as a transparent alias
 * of its representation, so `Tag(s)` typed as `String` outside `core` and `tag.value` resolved to
 * `String`'s private field (measured, SIGMA F_0093). An alias of the opaque type keeps it opaque. */
type Tag = it.grypho.scala.sigma.signals.Tag
val Tag: it.grypho.scala.sigma.signals.Tag.type = it.grypho.scala.sigma.signals.Tag
