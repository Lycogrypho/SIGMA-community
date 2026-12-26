package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch, Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import scala.jdk.CollectionConverters.*

/** SIGMA F_0121 — a scan that throws is reported, not swallowed; the listeners see a run's changes in
  * the order they were made, outside every simulation lock. */
class RunConcurrencySpec extends AnyFunSpec with Matchers:

  describe("Notifier"):

    it("delivers in the order queued, and keeps going past a listener that throws"):
      val n    = new Notifier
      val seen = Vector.newBuilder[Int]
      n.enqueue(Vector(() => seen += 1, () => throw new RuntimeException("boom"), () => seen += 3))
      n.drain()
      seen.result() shouldBe Vector(1, 3)

    it("defers delivery while the calling thread is holding, then delivers"):
      val n    = new Notifier
      var seen = 0
      n.holding {
        n.enqueue(Vector(() => seen += 1))
        n.drain()
        seen shouldBe 0
      }
      seen shouldBe 1

  // A condition that names one the catalog lacks throws when evaluated: the run's own guard
  // (`verify Validate.processCell was run`) reached at scan time. Behind an And on XS-01, so
  // the start (which evaluates the guard too) succeeds and only a scan after XS-01 rises throws.
  private val gate   = Tag("XS-01")
  private val broken = ConditionCatalog(Map("c" -> Condition.And(Condition.Status(gate), Condition.Ref("missing"))))
  private val brokenPhase = Phase("fill",
    execute  = PhaseSlot.Machine(Vector(SubStatus("s1"), SubStatus("s2")),
                 Vector(Transition(ConditionRef("c"), TransitionTarget.ToSubStatus("s2")))),
    aborting = PhaseSlot.Flat())

  private def started(vs: RuntimeValueSource): RuntimeValueSource =
    vs.write(gate, BoolSignal(false))
    Vector(PhaseCommand.Reset, PhaseCommand.Start)
      .foreach(c => vs.write(vs.tag(RuntimeValueSource.cmdTag(c)), BoolSignal(true)))
    vs.write(gate, BoolSignal(true))
    vs

  describe("a scan that throws"):

    it("is counted, and its message kept, rather than swallowed"):
      val vs = started(new RuntimeValueSource(brokenPhase, conditions = broken))
      vs.stepOnce()
      vs.stepOnce()
      val (count, last) = vs.scanFailures
      count shouldBe 2
      last.getOrElse("") should include("missing")

    it("is counted for the run too"):
      val unit = ProcessUnit("U-01", "u", broken, Vector.empty,
        Phases(PhaseModelKind.StateMachine, Vector(brokenPhase)))
      val run = CellRun(ProcessCell("C", "c", Vector(unit)), UnitMode.standard).toOption.get
      run.source("U-01").foreach(started)
      run.stepOnce()
      run.scanFailures._1 shouldBe 1

    it("leaves a healthy run at zero"):
      val vs = new RuntimeValueSource(Phase("p", PhaseSlot.Flat(), PhaseSlot.Flat()))
      vs.stepOnce()
      vs.scanFailures shouldBe (0, None)

  describe("a field signal written while the run ticks"):

    // Four writers and a 1 ms ticker on one tag: whatever the interleaving, the last value a
    // listener is given is the value the run holds. Delivered out of the lock by each writer, an
    // older value could arrive after a newer one and leave the node showing it.
    it("is notified in the order of the changes, the last one last"):
      val phased = (id: String) => ProcessUnit(id, id, ConditionCatalog(Map.empty), Vector.empty,
        Phases(PhaseModelKind.StateMachine, Vector(Phase("p", PhaseSlot.Flat(), PhaseSlot.Flat()))))
      val run  = CellRun(ProcessCell("C", "c", Vector(phased("U-01"), phased("U-02"))), UnitMode.standard).toOption.get
      val tag  = Tag("LT-01")
      val seen = new ConcurrentLinkedQueue[Float]()
      run.subscribe(tag, v => seen.add(v.asInstanceOf[RealSignal].value))
      run.startTicking(1)
      val pool  = Executors.newFixedThreadPool(4)
      val next  = new AtomicInteger(0)
      val done  = new CountDownLatch(4)
      try
        (1 to 4).foreach(_ => pool.execute { () =>
          try (1 to 500).foreach(_ => run.write(tag, RealSignal(next.incrementAndGet().toFloat)))
          finally done.countDown()
        })
        done.await(30, TimeUnit.SECONDS) shouldBe true
      finally
        pool.shutdownNow()
        run.stopTicking()
      val held = run.read(tag).map(_.asInstanceOf[RealSignal].value)
      seen.asScala.lastOption shouldBe held
      run.units.map(_._2.read(tag)).distinct should have size 1
