package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M35.1 / M35.3 — named condition references, and the two ways they can be wrong.
  *
  * `Condition.Ref` exists so a combinator stores the *name* an operator chose
  * rather than a structural copy of what that name pointed at. That buys exact
  * round-tripping and live updates, and it costs exactly one new failure mode:
  * a reference chain that loops. Both halves are asserted here — resolution and
  * termination — because a cycle check that is merely present but wrong shows up
  * as a hang or a `StackOverflowError`, which is the worst way to find out.
  */
class ConditionRefSpec extends AnyFunSpec with Matchers:

  private val valve = EquipmentModule(
    id = "EM-01", role = "Inlet",
    controlModules = Vector(ControlModule(CmType.DO, Tag("XV-01"), "Inlet valve")),
    states = Vector(State("open", Vector.empty), State("closed", Vector.empty))
  )

  private def unitWith(catalog: ConditionCatalog): ProcessUnit =
    ProcessUnit(
      id = "U-01", role = "Tank",
      conditions = catalog,
      equipmentModules = Vector(valve),
      phases = Phases(PhaseModelKind.StateMachine, Vector.empty)
    )

  private def cellWith(catalog: ConditionCatalog): ProcessCell =
    ProcessCell("cell1", "Test", Vector(unitWith(catalog)))

  private def errorsOf(catalog: ConditionCatalog): List[ValidationError] =
    Validate.processCell(cellWith(catalog)).left.getOrElse(Nil)

  private val level = Condition.OverThreshold(Tag("LT-01"), Threshold.Literal(90.0))
  private val open  = Condition.Status(Tag("XV-01"))

  describe("a reference resolves"):

    it("accepts a combinator whose operands are names in the same catalog"):
      val cat = ConditionCatalog(Map(
        "levelHigh" -> level,
        "valveOpen" -> open,
        "both"      -> Condition.And(Condition.Ref("levelHigh"), Condition.Ref("valveOpen"))
      ))
      errorsOf(cat) shouldBe empty

    it("reports an unknown target, naming it"):
      val cat = ConditionCatalog(Map(
        "levelHigh" -> level,
        "both"      -> Condition.And(Condition.Ref("levelHigh"), Condition.Ref("nope"))
      ))
      val errs = errorsOf(cat)
      errs.collect { case e: ValidationError.UnknownCondition => e.name } shouldBe List("nope")
      errs.head.message should include("nope")

    // The name is stored, so the operand survives a copy of the catalog that has
    // no structural twin to find — the case the old `findRef` search could not
    // handle at all.
    it("keeps the name even when nothing else in the catalog matches"):
      Condition.Negate(Condition.Ref("levelHigh")) match
        case Condition.Negate(Condition.Ref(n)) => n shouldBe "levelHigh"
        case other                              => fail(s"unexpected shape: $other")

  describe("a reference cycle is rejected, not chased"):

    it("catches a two-entry loop"):
      val cat = ConditionCatalog(Map(
        "a" -> Condition.Ref("b"),
        "b" -> Condition.Ref("a")
      ))
      val cycles = errorsOf(cat).collect { case e: ValidationError.ConditionCycle => e }
      cycles should not be empty
      cycles.head.path should contain allOf ("a", "b")

    it("catches a longer loop, and a self-reference"):
      val chain = ConditionCatalog(Map(
        "a" -> Condition.Ref("b"),
        "b" -> Condition.Ref("c"),
        "c" -> Condition.Ref("a")
      ))
      errorsOf(chain).collect { case e: ValidationError.ConditionCycle => e } should not be empty

      val self = ConditionCatalog(Map("a" -> Condition.Ref("a")))
      errorsOf(self).collect { case e: ValidationError.ConditionCycle => e } should not be empty

    it("catches a loop reached through a combinator"):
      val cat = ConditionCatalog(Map(
        "a" -> Condition.And(level, Condition.Ref("b")),
        "b" -> Condition.Negate(Condition.Ref("a"))
      ))
      errorsOf(cat).collect { case e: ValidationError.ConditionCycle => e } should not be empty

    // One loop is one defect. Reporting it once per participant would make a
    // two-line fix look like several.
    it("reports one error per cycle, not one per entry in it"):
      val cat = ConditionCatalog(Map(
        "a" -> Condition.Ref("b"),
        "b" -> Condition.Ref("c"),
        "c" -> Condition.Ref("a")
      ))
      errorsOf(cat).collect { case e: ValidationError.ConditionCycle => e } should have size 1

    it("a diamond is not a cycle"):
      // `d` reaches `a` by two distinct paths and never revisits a name on the
      // way, which is legal reuse — the check must not confuse the two.
      val cat = ConditionCatalog(Map(
        "a" -> level,
        "b" -> Condition.Ref("a"),
        "c" -> Condition.Ref("a"),
        "d" -> Condition.And(Condition.Ref("b"), Condition.Ref("c"))
      ))
      errorsOf(cat) shouldBe empty
