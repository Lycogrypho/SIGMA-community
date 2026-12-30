package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import scala.util.{Failure, Success, Try}

/** F_0013 — what a condition becomes once its references are expanded is bounded, and finding that
  * out is too. Validation followed every reference along every path, so a catalog of 60 entries
  * cost 2^30 steps and a chain of 10 000 the stack; the simulation and the generated code repeat
  * the same expansion. */
class ConditionExpansionSpec extends AnyFunSpec with Matchers:

  import Condition.*

  private val level = OverThreshold(Tag("LT-01"), Threshold.Literal(90.0))

  /** `body` on a thread of its own, with the JVM's default stack: the failure under test is a hang
    * or a stack overflow, and neither may take the suite with it.
    *
    * The limit is the thread's own processor time (F_0060): the hang is a search without end, which
    * uses it up, and a thread that a busy machine leaves waiting does not. The clock only ends a
    * thread that waits for ever. */
  private def bounded[A](body: => A): A =
    @volatile var outcome: Option[Try[A]] = None
    val t = Thread(() => outcome = Some(try Success(body) catch case e: Throwable => Failure(e)))
    t.setDaemon(true)
    t.start()
    // `threadId`, which replaces it, is not in JDK 17.
    @annotation.nowarn("cat=deprecation") val id = t.getId
    val cpu      = java.lang.management.ManagementFactory.getThreadMXBean
    val deadline = System.nanoTime() + 300_000_000_000L
    // -1 once the thread has ended.
    while t.isAlive && cpu.getThreadCpuTime(id) < 10_000_000_000L && System.nanoTime() < deadline do t.join(50)
    outcome match
      case Some(Success(a)) => a
      case Some(Failure(e)) => fail(s"it ended in $e")
      case None             => fail("it was still running after 10 s of processor time, or 5 minutes")

  private def errorsOf(entries: Iterable[(String, Condition)]): List[ValidationError] =
    val unit = ProcessUnit("U-01", "Tank", ConditionCatalog(entries.toMap), Vector.empty,
      Phases(PhaseModelKind.StateMachine, Vector.empty))
    bounded(Validate.processCell(ProcessCell("cell1", "Test", Vector(unit))).left.getOrElse(Nil))

  private def tooLarge(errors: List[ValidationError]): List[String] =
    errors.collect { case ValidationError.ConditionTooLarge(_, name, _) => name }

  /** `c0` over `c1` and `d1`, each over `c2` and `d2`, down to `leaf`: 2^rungs leaves. */
  private def ladder(rungs: Int, leaf: Condition): Map[String, Condition] =
    Map(s"c$rungs" -> leaf, s"d$rungs" -> leaf) ++ (0 until rungs).flatMap { k =>
      val below = Xor(Ref(s"c${k + 1}"), Ref(s"d${k + 1}"))
      Seq(s"c$k" -> below, s"d$k" -> below)
    }

  /** `c0`, then `n` entries each reading the one before through `f`. */
  private def tower(n: Int)(f: Ref => Condition): Map[String, Condition] =
    Map("c0" -> level) ++ (1 to n).map(k => s"c$k" -> f(Ref(s"c${k - 1}")))

  describe("a catalog whose references multiply"):

    it("is refused, naming where it passes the limit and not every entry above"):
      val errors = errorsOf(ladder(30, level))
      tooLarge(errors) should contain theSameElementsAs Seq("c19", "d19")
      errors.map(_.message).foreach(_ should include(ConditionGraph.MaxSize.toString))

    it("is searched once for the timers a reserved condition reads"):
      val catalog = ladder(30, TimerOver("t1", Threshold.Literal(5.0))) + ("equipmentBlocked" -> Ref("c0"))
      errorsOf(catalog).collect { case ValidationError.ReservedConditionReadsTimer(_, _, t) => t } shouldBe List("t1")

    it("is accepted up to the limit"):
      // Each entry reads the one before twice: size 4 * 2^k - 3, so 4 093 at 10 and 8 189 at 11.
      def doubling(k: Int) = tower(k)(r => And(r, r))
      errorsOf(doubling(10)) shouldBe empty
      tooLarge(errorsOf(doubling(12))) shouldBe List("c11")

  describe("a long chain of references"):

    it("is refused once, however long"):
      tooLarge(errorsOf(tower(10000)(identity))) should have size 1

    it("is accepted up to the depth one condition may have"):
      // A leaf is one level; each entry adds its own operator and the reference under it.
      errorsOf(tower(127)(Negate(_))) shouldBe empty
      tooLarge(errorsOf(tower(200)(Negate(_)))) shouldBe List("c128")

  describe("reference cycles"):

    def cycles(errors: List[ValidationError]) = errors.collect { case ValidationError.ConditionCycle(_, path) => path }

    it("are found in a loop of thousands of entries, and reported alone"):
      val n      = 10000
      val errors = errorsOf((0 until n).map(k => s"c$k" -> Ref(s"c${(k + 1) % n}")))
      cycles(errors).map(_.size) shouldBe List(n + 1)
      tooLarge(errors) shouldBe empty

    it("are each reported, when they share an entry"):
      val errors = errorsOf(Seq("a" -> And(Ref("b"), Ref("c")), "b" -> Ref("a"), "c" -> Ref("a")))
      cycles(errors).map(_.toSet) should contain theSameElementsAs Seq(Set("a", "b"), Set("a", "c"))

    // Every entry reads every other: more loops than could ever be listed.
    it("are reported up to a limit"):
      val names  = (0 until 30).map(k => s"c$k")
      val errors = errorsOf(names.map(n => n -> names.filter(_ != n).map(Ref(_): Condition).reduce(And(_, _))))
      cycles(errors) should have size ConditionGraph.MaxCycles
