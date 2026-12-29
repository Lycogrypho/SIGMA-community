package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.runtime.CellRun
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0152: a reload whose binding fails leaves the old run as it was, bound and ticking if it
  * was; one that succeeds hands the clock to the new run. */
class SimReloadSwapSpec extends AnyFunSpec with Matchers:

  private val cell = ProcessCell("Plant", "Plant", Vector(
    ProcessUnit("U-01", "Mixer", ConditionCatalog(Map.empty), Vector.empty,
      Phases(PhaseModelKind.StateMachine, Vector(Phase("fill", PhaseSlot.Flat(), PhaseSlot.Flat()))))))

  private def run(): CellRun =
    CellRun.of(Vector(cell), "Plant", Vector.empty).fold(e => fail(e), identity)

  /** `old` ticking or not, a fresh `next`, and both clocks stopped afterwards. */
  private def withRuns(ticking: Boolean)(f: (CellRun, CellRun) => Unit): Unit =
    val (old, next) = (run(), run())
    if ticking then old.startTicking(periodMs = 50L)
    try f(old, next)
    finally
      old.stopTicking()
      next.stopTicking()

  describe("SimController.swap, when binding the new run fails"):

    it("binds the old run again and restarts its clock"):
      withRuns(ticking = true) { (old, next) =>
        var rebound = false
        val result  = SimController.swap(old, next,
          bindNext = () => throw IllegalStateException("namespace refused"),
          bindOld  = () => rebound = true,
          nodesChanged = () => ())
        result shouldBe Left("reload failed: namespace refused")
        rebound shouldBe true
        old.isTicking shouldBe true
        next.isTicking shouldBe false
      }

    it("leaves a paused run paused"):
      withRuns(ticking = false) { (old, next) =>
        SimController.swap(old, next, () => throw IllegalStateException("no"), () => (), () => ()).isLeft shouldBe true
        old.isTicking shouldBe false
        next.isTicking shouldBe false
      }

    it("still restarts the old clock when binding the old run fails too"):
      withRuns(ticking = true) { (old, next) =>
        SimController.swap(old, next, () => throw IllegalStateException("no"),
          () => throw IllegalStateException("nor this"), () => ()).isLeft shouldBe true
        old.isTicking shouldBe true
      }

    // F_0023: the failed load had already taken the old run's nodes down, so an open stream was
    // subscribed to nodes that no longer existed and was not told.
    it("tells the live streams once the old run is bound again"):
      withRuns(ticking = false) { (old, next) =>
        var events = Vector.empty[String]
        SimController.swap(old, next, () => throw IllegalStateException("no"),
          bindOld      = () => events = events :+ "bound",
          nodesChanged = () => events = events :+ "told")
        events shouldBe Vector("bound", "told")
      }

    it("tells the live streams when binding the old run fails too"):
      withRuns(ticking = false) { (old, next) =>
        var told = false
        SimController.swap(old, next, () => throw IllegalStateException("no"),
          () => throw IllegalStateException("nor this"), () => told = true)
        told shouldBe true
      }

  describe("SimController.swap, when binding succeeds"):

    it("stops the old clock and starts the new one"):
      withRuns(ticking = true) { (old, next) =>
        var reboundOld = false
        var told       = 0
        SimController.swap(old, next, () => (), () => reboundOld = true, () => told += 1) shouldBe Right(())
        told shouldBe 1
        old.isTicking shouldBe false
        next.isTicking shouldBe true
        reboundOld shouldBe false
      }

    it("keeps a paused run paused in its new form"):
      withRuns(ticking = false) { (old, next) =>
        SimController.swap(old, next, () => (), () => (), () => ()) shouldBe Right(())
        next.isTicking shouldBe false
      }
