package it.grypho.scala.sigma.comm

import com.ghgande.j2mod.modbus.procimg.{SimpleDigitalIn, SimpleDigitalOut, SimpleProcessImage, SimpleRegister}
import com.ghgande.j2mod.modbus.ModbusException
import com.ghgande.j2mod.modbus.slave.{ModbusSlave, ModbusSlaveFactory}
import it.grypho.scala.sigma.signals.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.util.concurrent.{CountDownLatch, LinkedBlockingQueue, TimeUnit}

class ModbusValueSourceSpec extends AnyFunSpec with Matchers:

  // ── Fixture ───────────────────────────────────────────────────────────────────────
  // In-process Modbus TCP slave.
  // Addresses:
  //   Coil 0        → HT-01-01-01 (DO)
  //   Coil 1        → HT-01-01-02 (DO)
  //   DiscreteIn 0  → DI-01-01-01 (DI, read-only)
  //   Registers 0-1 → TT-01-01-01 (AI, 2-register IEEE 754 float)
  //   Registers 2-3 → M.01.01.01  (AO, 2-register IEEE 754 float)
  //   Registers 6-7 → M.01.01.02  (AO, apart from the others: a second run)
  //   Registers 8-9 → CK-01       (a DINT, SIGMA F_0102: in the second run, beside a REAL)

  private val mapping: Map[Tag, ModbusRegister] = Map(
    Tag("HT-01-01-01") -> ModbusRegister.Coil(0),
    Tag("HT-01-01-02") -> ModbusRegister.Coil(1),
    Tag("DI-01-01-01") -> ModbusRegister.DiscreteInput(0),
    Tag("TT-01-01-01") -> ModbusRegister.HoldingRegister(0),
    Tag("M.01.01.01")  -> ModbusRegister.HoldingRegister(2),
    Tag("M.01.01.02")  -> ModbusRegister.HoldingRegister(6),
    Tag("CK-01")       -> ModbusRegister.HoldingDint(8)
  )

  // SIGMA F_0169: never a fixed port. j2mod's slave does not report the port it bound for 0, so a
  // free one is probed and released; if something takes it first, `open` throws and the next
  // probe is tried.
  private def freePort(): Int =
    val probe = new java.net.ServerSocket(0)
    try probe.getLocalPort finally probe.close()

  @annotation.tailrec
  private def openSlave(image: SimpleProcessImage, attempts: Int = 5): (ModbusSlave, Int) =
    val port  = freePort()
    val slave = ModbusSlaveFactory.createTCPSlave(port, 5)
    slave.addProcessImage(1, image)
    val opened =
      try
        slave.open()
        true
      catch
        case _: ModbusException if attempts > 1 =>
          slave.close()
          false
    if opened then (slave, port) else openSlave(image, attempts - 1)

  private def withImage[A](f: (SimpleProcessImage, Int) => A): A =
    val image = new SimpleProcessImage(1)
    image.addDigitalOut(new SimpleDigitalOut(false))   // coil 0
    image.addDigitalOut(new SimpleDigitalOut(false))   // coil 1
    image.addDigitalIn(new SimpleDigitalIn(true))      // discrete input 0 (read-only)
    (0 until 10).foreach(_ => image.addRegister(new SimpleRegister(0)))  // holding registers 0-9

    val (slave, port) = openSlave(image)
    try f(image, port)
    finally slave.close()

  // SIGMA F_0195 — how long a wait for something that must happen may take. A bound, not a delay: the
  // wait returns as soon as it happens, so only a loaded machine ever uses it.
  private val Patience = 30L

  /** SIGMA F_0195 — returns once `vs` has polled `n` more times: each time, a new value written to a
    * probe tag no test watches and seen by a listener on it. A window in which nothing more may
    * arrive is measured so, in polls; a wall-clock sleep under load ends before the polls do. */
  private def awaitPolls(vs: ModbusValueSource, n: Int): Unit =
    val probe = Tag("M.01.01.02")
    val seen  = new LinkedBlockingQueue[SignalValue]()
    val sub   = vs.subscribe(probe, v => seen.put(v))
    try
      Option(seen.poll(Patience, TimeUnit.SECONDS)) should not be empty
      (1 to n).foreach { i =>
        val v = RealSignal(probeBase.incrementAndGet().toFloat)
        vs.write(probe, v)
        Iterator.continually(Option(seen.poll(Patience, TimeUnit.SECONDS))).find(_.forall(_ == v)) shouldBe Some(Some(v))
      }
    finally sub.cancel()

  private val probeBase = new java.util.concurrent.atomic.AtomicInteger(10000)

  private def withSource[A](pollMs: Long = 500L, order: WordOrder = WordOrder.HighFirst)(f: ModbusValueSource => A): A =
    withImage { (_, port) =>
      val vs = ModbusValueSource("localhost", port, mapping, unitId = 1, pollMs = pollMs, wordOrder = order)
      try f(vs)
      finally vs.disconnect()
    }

  // ── read ──────────────────────────────────────────────────────────────────────

  describe("ModbusValueSource.read"):

    it("returns BoolSignal(false) for a Coil at initial value"):
      withSource() { vs =>
        vs.read(Tag("HT-01-01-01")) shouldBe Some(BoolSignal(false))
      }

    it("returns BoolSignal(true) for a DiscreteInput initialised to true"):
      withSource() { vs =>
        vs.read(Tag("DI-01-01-01")) shouldBe Some(BoolSignal(true))
      }

    it("returns RealSignal(0.0f) for a HoldingRegister at initial value"):
      withSource() { vs =>
        vs.read(Tag("TT-01-01-01")) shouldBe Some(RealSignal(0.0f))
      }

    it("returns None for a tag not in the mapping"):
      withSource() { vs =>
        vs.read(Tag("UNKNOWN")) shouldBe None
      }

  // ── write ─────────────────────────────────────────────────────────────────────

  describe("ModbusValueSource.write"):

    it("writes BoolSignal(true) to a Coil and reads it back"):
      withSource() { vs =>
        vs.write(Tag("HT-01-01-01"), BoolSignal(true))
        vs.read(Tag("HT-01-01-01")) shouldBe Some(BoolSignal(true))
      }

    it("writes BoolSignal(false) to a Coil and reads it back"):
      withSource() { vs =>
        vs.write(Tag("HT-01-01-01"), BoolSignal(true))
        vs.write(Tag("HT-01-01-01"), BoolSignal(false))
        vs.read(Tag("HT-01-01-01")) shouldBe Some(BoolSignal(false))
      }

    it("writes RealSignal(42.5f) to a HoldingRegister and reads it back"):
      withSource() { vs =>
        vs.write(Tag("TT-01-01-01"), RealSignal(42.5f))
        vs.read(Tag("TT-01-01-01")) shouldBe Some(RealSignal(42.5f))
      }

    it("writes RealSignal to a second HoldingRegister without disturbing the first"):
      withSource() { vs =>
        vs.write(Tag("TT-01-01-01"), RealSignal(10.0f))
        vs.write(Tag("M.01.01.01"),  RealSignal(99.9f))
        vs.read(Tag("TT-01-01-01")) shouldBe Some(RealSignal(10.0f))
        vs.read(Tag("M.01.01.01"))  shouldBe Some(RealSignal(99.9f))
      }

    it("writes an IntSignal to a HoldingDint and reads it back exactly, beyond a Float's 2^24 (SIGMA F_0102)"):
      withSource() { vs =>
        vs.read(Tag("CK-01")) shouldBe Some(IntSignal(0))
        val crc = 0x89ABCDEF   // a CRC-32 is any 32 bits; a Float holds it only to 2^24
        vs.write(Tag("CK-01"), IntSignal(crc))
        vs.read(Tag("CK-01")) shouldBe Some(IntSignal(crc))
        vs.write(Tag("CK-01"), IntSignal(16777217))
        vs.read(Tag("CK-01")) shouldBe Some(IntSignal(16777217))
      }

    it("writes a REAL to a HoldingDint as its rounded integer"):
      withSource() { vs =>
        vs.write(Tag("CK-01"), RealSignal(41.6f))
        vs.read(Tag("CK-01")) shouldBe Some(IntSignal(42))
      }

    it("silently ignores writes to a DiscreteInput (read-only)"):
      withSource() { vs =>
        noException should be thrownBy vs.write(Tag("DI-01-01-01"), BoolSignal(false))
      }

    it("silently ignores writes to tags absent from the mapping"):
      withSource() { vs =>
        noException should be thrownBy vs.write(Tag("UNKNOWN"), BoolSignal(true))
      }

  // ── word order (SIGMA F_0093) ────────────────────────────────────────────────────────

  describe("ModbusValueSource word order"):

    val bits = java.lang.Float.floatToIntBits(42.5f)
    val (hi, lo) = ((bits >>> 16) & 0xFFFF, bits & 0xFFFF)

    it("puts the high word first by default"):
      withImage { (image, port) =>
        val vs = ModbusValueSource("localhost", port, mapping)
        try
          vs.write(Tag("TT-01-01-01"), RealSignal(42.5f))
          (image.getRegister(0).getValue, image.getRegister(1).getValue) shouldBe (hi, lo)
        finally vs.disconnect()
      }

    it("puts the low word first when told to, and reads it back the same way"):
      withImage { (image, port) =>
        val vs = ModbusValueSource("localhost", port, mapping, wordOrder = WordOrder.LowFirst)
        try
          vs.write(Tag("TT-01-01-01"), RealSignal(42.5f))
          (image.getRegister(0).getValue, image.getRegister(1).getValue) shouldBe (lo, hi)
          vs.read(Tag("TT-01-01-01")) shouldBe Some(RealSignal(42.5f))
        finally vs.disconnect()
      }

    it("splits a DINT over its two registers in either order (SIGMA F_0102)"):
      withImage { (image, port) =>
        Seq(WordOrder.HighFirst -> (0x89AB, 0xCDEF), WordOrder.LowFirst -> (0xCDEF, 0x89AB)).foreach { (order, words) =>
          val vs = ModbusValueSource("localhost", port, mapping, wordOrder = order)
          try
            vs.write(Tag("CK-01"), IntSignal(0x89ABCDEF))
            (image.getRegister(8).getValue, image.getRegister(9).getValue) shouldBe words
            vs.read(Tag("CK-01")) shouldBe Some(IntSignal(0x89ABCDEF))
          finally vs.disconnect()
        }
      }

  // ── group read and write (SIGMA F_0093) ───────────────────────────────────────

  describe("ModbusValueSource group operations"):

    it("folds consecutive points of one kind into one run each, REALs and DINTs together"):
      val runs = ModbusValueSource.runs(mapping.toVector)
      runs.map(_.map(_._1.value)) shouldBe Vector(
        Vector("HT-01-01-01", "HT-01-01-02"),
        Vector("DI-01-01-01"),
        Vector("TT-01-01-01", "M.01.01.01"),
        Vector("M.01.01.02", "CK-01"))

    it("writes a set and reads it back as one, every tag Good"):
      withSource(order = WordOrder.LowFirst) { vs =>
        val set = Vector(
          Tag("TT-01-01-01") -> RealSignal(1.5f),
          Tag("M.01.01.01")  -> RealSignal(2.5f),
          Tag("M.01.01.02")  -> RealSignal(3.5f),
          Tag("CK-01")       -> IntSignal(-123456789),
          Tag("HT-01-01-02") -> BoolSignal(true))
        vs.writeAll(set).values.toSet shouldBe Set(WriteResult.Good)
        vs.readAll(set.map(_._1) :+ Tag("DI-01-01-01")) shouldBe
          (set.toMap + (Tag("DI-01-01-01") -> BoolSignal(true)))
      }

    it("answers Bad for a discrete input and for an unmapped tag, and still writes the rest"):
      withSource() { vs =>
        val results = vs.writeAll(Vector(
          Tag("DI-01-01-01") -> BoolSignal(false),
          Tag("UNKNOWN")     -> BoolSignal(true),
          Tag("M.01.01.01")  -> RealSignal(7.0f)))
        results(Tag("M.01.01.01")) shouldBe WriteResult.Good
        results(Tag("DI-01-01-01")) shouldBe a[WriteResult.Bad]
        results(Tag("UNKNOWN")) shouldBe a[WriteResult.Bad]
        vs.read(Tag("M.01.01.01")) shouldBe Some(RealSignal(7.0f))
      }

    it("leaves an unmapped tag out of a group read"):
      withSource() { vs =>
        vs.readAll(Vector(Tag("UNKNOWN"), Tag("HT-01-01-01"))) shouldBe Map(Tag("HT-01-01-01") -> BoolSignal(false))
      }

  // ── subscribe ─────────────────────────────────────────────────────────────────

  describe("ModbusValueSource.subscribe"):

    it("delivers the current value on the first poll cycle (write-before-subscribe)"):
      withSource(pollMs = 100L) { vs =>
        vs.write(Tag("HT-01-01-01"), BoolSignal(true))
        val latch = new CountDownLatch(1)
        var received: Option[SignalValue] = None
        val sub = vs.subscribe(Tag("HT-01-01-01"), v => {
          if v == BoolSignal(true) then
            received = Some(v); latch.countDown()
        })
        try
          latch.await(Patience, TimeUnit.SECONDS) shouldBe true
          received shouldBe Some(BoolSignal(true))
        finally sub.cancel()
      }

    it("notifies listener on value change after initial delivery"):
      withSource(pollMs = 100L) { vs =>
        // Step 1: write true and subscribe — receives true on first poll
        vs.write(Tag("HT-01-01-01"), BoolSignal(true))
        val firstLatch = new CountDownLatch(1)
        val secondLatch = new CountDownLatch(1)
        var observations = List.empty[SignalValue]
        val sub = vs.subscribe(Tag("HT-01-01-01"), v => {
          observations = observations :+ v
          if observations.size == 1 then firstLatch.countDown()
          if observations.size == 2 then secondLatch.countDown()
        })
        try
          firstLatch.await(Patience, TimeUnit.SECONDS) shouldBe true
          // Step 2: change value — listener fires again
          vs.write(Tag("HT-01-01-01"), BoolSignal(false))
          secondLatch.await(Patience, TimeUnit.SECONDS) shouldBe true
          observations shouldBe List(BoolSignal(true), BoolSignal(false))
        finally sub.cancel()
      }

    it("does not re-notify when the polled value is unchanged"):
      withSource(pollMs = 100L) { vs =>
        vs.write(Tag("HT-01-01-01"), BoolSignal(true))
        var notifyCount = 0
        val latch = new CountDownLatch(1)
        val sub = vs.subscribe(Tag("HT-01-01-01"), _ => {
          notifyCount += 1
          latch.countDown()
        })
        try
          latch.await(Patience, TimeUnit.SECONDS) shouldBe true
          // at least 3 more poll cycles — no change, so no extra notifications
          awaitPolls(vs, 3)
          notifyCount shouldBe 1
        finally sub.cancel()
      }

    it("cancel stops further notifications"):
      withSource(pollMs = 100L) { vs =>
        vs.write(Tag("HT-01-01-01"), BoolSignal(true))
        var notifyCount = 0
        val latch = new CountDownLatch(1)
        val sub = vs.subscribe(Tag("HT-01-01-01"), _ => {
          notifyCount += 1
          latch.countDown()
        })
        latch.await(Patience, TimeUnit.SECONDS) shouldBe true
        sub.cancel()
        // change value after cancel — listener must NOT fire
        vs.write(Tag("HT-01-01-01"), BoolSignal(false))
        awaitPolls(vs, 3)
        notifyCount shouldBe 1
      }

    it("keeps polling every tag when a listener throws (SIGMA F_0149)"):
      withSource(pollMs = 100L) { vs =>
        val seen  = new java.util.concurrent.LinkedBlockingQueue[SignalValue]()
        val bad   = vs.subscribe(Tag("HT-01-01-01"), _ => throw IllegalStateException("listener bug"))
        val good  = vs.subscribe(Tag("HT-01-01-02"), v => seen.put(v))
        try
          seen.poll(Patience, TimeUnit.SECONDS) shouldBe BoolSignal(false)
          awaitPolls(vs, 3)   // several polls in which the bad listener has thrown
          vs.write(Tag("HT-01-01-02"), BoolSignal(true))
          seen.poll(Patience, TimeUnit.SECONDS) shouldBe BoolSignal(true)
        finally { bad.cancel(); good.cancel() }
      }

    it("gives a second listener the current value, though it has not changed (SIGMA F_0149)"):
      withSource(pollMs = 100L) { vs =>
        vs.write(Tag("TT-01-01-01"), RealSignal(21.5f))
        val first  = new java.util.concurrent.LinkedBlockingQueue[SignalValue]()
        val second = new java.util.concurrent.LinkedBlockingQueue[SignalValue]()
        val a = vs.subscribe(Tag("TT-01-01-01"), v => first.put(v))
        try
          first.poll(Patience, TimeUnit.SECONDS) shouldBe RealSignal(21.5f)
          val b = vs.subscribe(Tag("TT-01-01-01"), v => second.put(v))
          try
            second.poll(Patience, TimeUnit.SECONDS) shouldBe RealSignal(21.5f)
            awaitPolls(vs, 3)
            first.isEmpty shouldBe true   // the first is not told again
          finally b.cancel()
        finally a.cancel()
      }

    it("gives a renewed subscription the current value after the last one was cancelled (SIGMA F_0149)"):
      withSource(pollMs = 100L) { vs =>
        vs.write(Tag("M.01.01.01"), RealSignal(3.0f))
        val seen = new java.util.concurrent.LinkedBlockingQueue[SignalValue]()
        val a = vs.subscribe(Tag("M.01.01.01"), v => seen.put(v))
        seen.poll(Patience, TimeUnit.SECONDS) shouldBe RealSignal(3.0f)
        a.cancel()
        val b = vs.subscribe(Tag("M.01.01.01"), v => seen.put(v))
        try seen.poll(Patience, TimeUnit.SECONDS) shouldBe RealSignal(3.0f)
        finally b.cancel()
      }

    it("keeps two subscriptions of one function apart: cancelling one leaves the other (SIGMA F_0149)"):
      withSource(pollMs = 100L) { vs =>
        val seen = new java.util.concurrent.LinkedBlockingQueue[SignalValue]()
        val listener: SignalValue => Unit = v => seen.put(v)
        val a = vs.subscribe(Tag("HT-01-01-01"), listener)
        val b = vs.subscribe(Tag("HT-01-01-01"), listener)
        try
          seen.poll(Patience, TimeUnit.SECONDS) shouldBe BoolSignal(false)
          seen.poll(Patience, TimeUnit.SECONDS) shouldBe BoolSignal(false)
          a.cancel()
          vs.write(Tag("HT-01-01-01"), BoolSignal(true))
          seen.poll(Patience, TimeUnit.SECONDS) shouldBe BoolSignal(true)
          awaitPolls(vs, 3)
          seen.isEmpty shouldBe true
        finally b.cancel()
      }

    // SIGMA F_0205: a poll that took its list of subscriptions before a cancel() must not deliver to
    // the cancelled one afterwards. `x` cancels `a` from inside the poll that delivers `true`,
    // so the poll holds `a` in its list, deterministically, when it reaches it.
    it("gives a cancelled subscription nothing, even in the poll that cancelled it (SIGMA F_0205)"):
      withSource(pollMs = 100L) { vs =>
        val toX = new java.util.concurrent.LinkedBlockingQueue[SignalValue]()
        val toA = new java.util.concurrent.LinkedBlockingQueue[SignalValue]()
        val a   = new java.util.concurrent.atomic.AtomicReference[Subscription]()
        val x = vs.subscribe(Tag("HT-01-01-01"), { v =>
          if v == BoolSignal(true) then Option(a.get).foreach(_.cancel())
          toX.put(v)
        })
        a.set(vs.subscribe(Tag("HT-01-01-01"), v => toA.put(v)))
        try
          toX.poll(Patience, TimeUnit.SECONDS) shouldBe BoolSignal(false)
          toA.poll(Patience, TimeUnit.SECONDS) shouldBe BoolSignal(false)
          vs.write(Tag("HT-01-01-01"), BoolSignal(true))
          toX.poll(Patience, TimeUnit.SECONDS) shouldBe BoolSignal(true)
          awaitPolls(vs, 3)
          toA.isEmpty shouldBe true
        finally x.cancel()
      }
