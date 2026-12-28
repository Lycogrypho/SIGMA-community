package it.grypho.scala.sigma.opc

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.{BoolSignal, RealSignal, SignalValue, Subscription, Tag}

class ValueSourceSpec extends AnyFunSpec with Matchers:

  private def tt(s: String): Tag = Tag(s)

  describe("MapValueSource"):

    describe("read"):

      it("returns None for an unknown tag"):
        val vs = MapValueSource()
        vs.read(tt("TT-01")) shouldBe None

      it("returns the value supplied in the constructor map"):
        val vs = MapValueSource(Map(tt("TT-01") -> RealSignal(25.0f)))
        vs.read(tt("TT-01")) shouldBe Some(RealSignal(25.0f))

      it("returns None for a tag absent from the initial map"):
        val vs = MapValueSource(Map(tt("TT-01") -> RealSignal(25.0f)))
        vs.read(tt("HT-01")) shouldBe None

    describe("write"):

      it("stores a value that is later returned by read"):
        val vs = MapValueSource()
        vs.write(tt("HT-01"), BoolSignal(true))
        vs.read(tt("HT-01")) shouldBe Some(BoolSignal(true))

      it("overwrites a previous value"):
        val vs = MapValueSource(Map(tt("TT-01") -> RealSignal(20.0f)))
        vs.write(tt("TT-01"), RealSignal(30.0f))
        vs.read(tt("TT-01")) shouldBe Some(RealSignal(30.0f))

      it("writing to one tag does not affect another tag"):
        val vs = MapValueSource(Map(tt("TT-01") -> RealSignal(20.0f)))
        vs.write(tt("HT-01"), BoolSignal(false))
        vs.read(tt("TT-01")) shouldBe Some(RealSignal(20.0f))

    describe("subscribe"):

      it("notifies listener when the subscribed tag is written"):
        val vs = MapValueSource()
        var received: Option[SignalValue] = None
        vs.subscribe(tt("HT-01"), v => received = Some(v))
        vs.write(tt("HT-01"), BoolSignal(true))
        received shouldBe Some(BoolSignal(true))

      it("does not notify listener when a different tag is written"):
        val vs = MapValueSource()
        var notified = false
        vs.subscribe(tt("TT-01"), _ => notified = true)
        vs.write(tt("HT-01"), BoolSignal(true))
        notified shouldBe false

      it("notifies all subscribers for the same tag"):
        val vs = MapValueSource()
        var a = false; var b = false
        vs.subscribe(tt("HT-01"), _ => a = true)
        vs.subscribe(tt("HT-01"), _ => b = true)
        vs.write(tt("HT-01"), BoolSignal(true))
        a shouldBe true
        b shouldBe true

      it("notifies with the latest value on each write"):
        val vs = MapValueSource()
        val received = collection.mutable.Buffer[SignalValue]()
        vs.subscribe(tt("TT-01"), v => received += v)
        vs.write(tt("TT-01"), RealSignal(10.0f))
        vs.write(tt("TT-01"), RealSignal(20.0f))
        received.toSeq shouldBe Seq(RealSignal(10.0f), RealSignal(20.0f))

    describe("Subscription.cancel"):

      it("stops notifications after cancel"):
        val vs = MapValueSource()
        var count = 0
        val sub = vs.subscribe(tt("HT-01"), _ => count += 1)
        vs.write(tt("HT-01"), BoolSignal(true))
        sub.cancel()
        vs.write(tt("HT-01"), BoolSignal(false))
        count shouldBe 1

      it("cancelling one subscription does not stop notifications to others"):
        val vs = MapValueSource()
        var a = 0; var b = 0
        val subA = vs.subscribe(tt("HT-01"), _ => a += 1)
        vs.subscribe(tt("HT-01"), _ => b += 1)
        subA.cancel()
        vs.write(tt("HT-01"), BoolSignal(true))
        a shouldBe 0
        b shouldBe 1

      it("cancel is idempotent"):
        val vs = MapValueSource()
        var count = 0
        val sub = vs.subscribe(tt("HT-01"), _ => count += 1)
        sub.cancel()
        sub.cancel()
        vs.write(tt("HT-01"), BoolSignal(true))
        count shouldBe 0

      // F_0047: the first listener cancels the second from inside the write delivering to both, so
      // the write already holds the second in its list when it reaches it.
      it("gives a cancelled subscription nothing, even in the write that cancelled it"):
        val vs = MapValueSource()
        val a  = new java.util.concurrent.atomic.AtomicReference[Subscription]()
        var toX = 0; var toA = 0
        vs.subscribe(tt("HT-01"), { _ => toX += 1; Option(a.get).foreach(_.cancel()) })
        a.set(vs.subscribe(tt("HT-01"), _ => toA += 1))
        vs.write(tt("HT-01"), BoolSignal(true))
        toX shouldBe 1
        toA shouldBe 0

      it("keeps two subscriptions of one function apart"):
        val vs = MapValueSource()
        var count = 0
        val f: SignalValue => Unit = _ => count += 1
        val first = vs.subscribe(tt("HT-01"), f)
        vs.subscribe(tt("HT-01"), f)
        vs.write(tt("HT-01"), BoolSignal(true))
        count shouldBe 2
        first.cancel()
        vs.write(tt("HT-01"), BoolSignal(false))
        count shouldBe 3
