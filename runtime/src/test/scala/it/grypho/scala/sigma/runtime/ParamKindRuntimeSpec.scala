package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*
// `execute` renamed: ScalaTest's suites have a method of that name, which would shadow it.
import it.grypho.scala.sigma.core.behavior.dsl.{device, emRef, execute as inExecute, phase, stateRef}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0014 — a `Bool` and a `Str` parameter in the simulation (SIGMA DesignNotes §5.61): held as 0/1
  * and as a text beside the numbers, read and written through their nodes as a Boolean and a
  * String, and a digital output following a `Bool` as the generated code does. */
class ParamKindRuntimeSpec extends AnyFunSpec with Matchers:

  private val flush  = dsl.boolParameter("flush", true)
  private val recipe = dsl.textParameter("recipe", "Lager")
  private val speed  = Parameter("speed", "rpm", 0, 100, Some(40))
  private val xv     = PrimitiveCM(CmType.DO, Tag("XV-01"), "valve")
  private val sp     = PrimitiveCM(CmType.AO, Tag("SP-01"), "speed")
  private val em = EquipmentModule("EM-01", "tank", Vector(flush, recipe, speed), Vector(xv, sp), Vector(
    State("run", Vector(
      Command(CmRef(xv.tag), "set", Some(CommandValue.Param(ParamRef("flush")))),
      Command(CmRef(sp.tag), "set", Some(CommandValue.Param(ParamRef("speed"))))))))
  private val run = phase("run")(inExecute(device(emRef("EM-01"), stateRef("run"))))

  private val flushKey  = ParamKey.OfEm("EM-01", "flush")
  private val recipeKey = ParamKey.OfEm("EM-01", "recipe")

  describe("ParamValues"):

    val seeded = ParamValues.seed(Vector.empty, Vector(em))

    it("seeds a Bool as 0 or 1 and a Str's text beside the numbers"):
      seeded.get(flushKey) shouldBe Some(1.0)
      seeded.text(recipeKey) shouldBe Some("Lager")
      seeded.get(recipeKey) shouldBe None

    it("takes any number for a Bool as on or off"):
      seeded.written(flushKey, 0.25).map(_.get(flushKey)) shouldBe Right(Some(1.0))
      seeded.written(flushKey, 0.0).map(_.get(flushKey)) shouldBe Right(Some(0.0))

    it("refuses a number for a Str, a text for anything else, and too long a text"):
      seeded.written(recipeKey, 1.0).isLeft shouldBe true
      seeded.writtenText(flushKey, "x").isLeft shouldBe true
      seeded.writtenText(recipeKey, "x" * 81).left.toOption.get should include("81 characters")
      seeded.writtenText(recipeKey, "Stout").map(_.text(recipeKey)) shouldBe Right(Some("Stout"))

    it("carries a text across a reload while the parameter is still a Str"):
      val written = seeded.writtenText(recipeKey, "Stout").toOption.get
      ParamValues.seed(Vector.empty, Vector(em)).carrying(written).text(recipeKey) shouldBe Some("Stout")
      val retyped = em.copy(parameters = Vector(flush, recipe.copy(kind = ParameterKind.Real, initialText = None), speed))
      ParamValues.seed(Vector.empty, Vector(retyped)).carrying(written).text(recipeKey) shouldBe None

  describe("a run"):

    def running(): RuntimeValueSource =
      val vs = new RuntimeValueSource(run, equipment = Vector(em))
      Vector("Reset", "Start").foreach { c =>
        vs.write(vs.tag(RuntimeTags.cmd(c)), BoolSignal(true))
        (1 to 3).foreach(_ => vs.stepOnce())
      }
      vs
    def read(vs: RuntimeValueSource, local: String) = vs.read(Tag(local))

    it("reads a Bool parameter's node as a Boolean and a Str's as its text"):
      val vs = running()
      read(vs, RuntimeTags.paramEm("EM-01", "flush")) shouldBe Some(BoolSignal(true))
      read(vs, RuntimeTags.paramEm("EM-01", "recipe")) shouldBe Some(TextSignal("Lager"))

    it("takes a text written to a Str parameter's node"):
      val vs = running()
      vs.write(Tag(RuntimeTags.paramEm("EM-01", "recipe")), TextSignal("Stout"))
      read(vs, RuntimeTags.paramEm("EM-01", "recipe")) shouldBe Some(TextSignal("Stout"))
      vs.paramRows.collect { case (`recipeKey`, _, v) => v } shouldBe Vector(Left("Stout"))

    it("drives a digital output from its Bool parameter, as the generated code does"):
      val vs = running()
      read(vs, "XV-01") shouldBe Some(RealSignal(1.0f))
      vs.write(Tag(RuntimeTags.paramEm("EM-01", "flush")), BoolSignal(false))
      vs.stepOnce()
      read(vs, "XV-01") shouldBe Some(RealSignal(0.0f))

    // Found writing SIGMA F_0014: an AO's parameter was looked up by its bare name, while a run
    // holds module parameters as `emPath.x`, so the setpoint read 0 unless some phase happened
    // to declare a parameter of the same name.
    it("drives an analog output from its own module's parameter"):
      read(running(), "SP-01") shouldBe Some(RealSignal(40.0f))
