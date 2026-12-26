package it.grypho.scala.sigma.dsl

import it.grypho.scala.sigma.dsl.{
  Tag, Threshold, ConditionRef, CmType, PrimitiveCM, ProcessCell, Validate,
  conditions, overThreshold, condRef, cm, emRef, stateRef,
  equipmentModule, controls, states, ai, dOut, state, command,
  stateMachine, phases, phase, execute as runStep, aborting, device,
  equipment, processUnit, processCell,
  ioMap, ioMaps, address
}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

class DslSpec extends AnyFunSpec with Matchers:

  // Minimal but valid cell — verifies the single-import surface.
  val hTag = Tag("HT-01-01-01")
  val tTag = Tag("TT-01-01-01")

  val cell: ProcessCell =
    processCell("cell", "test")(
      processUnit("PU-01", "unit")(
        conditions(
          "Level ok" -> overThreshold(tTag, Threshold.Literal(0.0))
        ),
        equipment(
          equipmentModule("EM-01", "heater")(
            controls(
              ai(tTag, "Temperature"),
              dOut(hTag, "Heater", interlock = condRef("Level ok"))
            ),
            states(
              state("on")(command(cm(hTag), "start")),
              state("off")(command(cm(hTag), "stop"))
            )
          )
        ),
        phases(stateMachine)(
          phase("run")(
            runStep(device(emRef("EM-01"), stateRef("on"))),
            aborting(device(emRef("EM-01"), stateRef("off")))
          )
        )
      )
    )

  describe("Production DSL (single import it.grypho.scala.sigma.dsl.*)"):

    it("builds a ProcessCell as the root"):
      cell.name shouldBe "cell"
      cell.units.map(_.id) shouldBe Vector("PU-01")

    it("exposes CM builders with AlwaysTrue default interlock"):
      val em       = cell.units.head.equipmentModules.head
      val primCMs  = em.controlModules.collect { case p: PrimitiveCM => p }
      primCMs.find(_.cmType == CmType.AI).map(_.interlock) shouldBe
        Some(ConditionRef.AlwaysTrue)
      primCMs.find(_.cmType == CmType.DO).map(_.interlock) shouldBe
        Some(condRef("Level ok"))

    it("resolves all typed references"):
      Validate.processCell(cell) shouldBe Right(cell)

    it("validates a complete I/O binding"):
      val b = ioMaps("cell" -> ioMap(
        address(tTag, "%IW0.0.1"),
        address(hTag, "%QX0.0.1")
      ))
      Validate.ioMap(Vector(cell), b) shouldBe Right(b)
