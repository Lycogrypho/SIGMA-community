package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import upickle.default.*
import it.grypho.scala.sigma.core.behavior.*
import Codecs.given

class CellCodecSpec extends AnyFunSpec with Matchers:

  // ── Opaque types ───────────────────────────────────────────────────────────

  describe("Codecs — opaque types"):

    it("Tag encodes as a plain string, not a wrapper object"):
      write(Tag("TT-01-01-01")) shouldBe "\"TT-01-01-01\""

    it("IOAddress encodes as a plain string"):
      write(IOAddress("%IW0.0.1")) shouldBe "\"%IW0.0.1\""

  // ── Simple enums ───────────────────────────────────────────────────────────

  describe("Codecs — simple enum encoding"):

    it("CmType encodes as a plain string, not a {$type} object"):
      write(CmType.AI) shouldBe "\"AI\""
      write(CmType.DO) shouldBe "\"DO\""
      write(CmType.AO) shouldBe "\"AO\""

    it("PhaseModelKind encodes as a plain string"):
      write(PhaseModelKind.StateMachine) shouldBe "\"StateMachine\""
      write(PhaseModelKind.PetriNet)     shouldBe "\"PetriNet\""

  // ── ADTs with payloads ─────────────────────────────────────────────────────

  describe("Codecs — ADT encoding with $type discriminator"):

    it("Condition.Clock encodes with $type and period.millis"):
      val json = ujson.read(write(Condition.Clock(Duration(1000L))))
      json("$type").str             shouldBe "Clock"
      json("period")("millis").num  shouldBe 1000.0

    it("Condition.Status encodes Tag as a plain string"):
      val json = ujson.read(write(Condition.Status(Tag("TT-01-01-01"))))
      json("$type").str shouldBe "Status"
      json("tag").str   shouldBe "TT-01-01-01"

    it("Condition.OverThreshold with Literal threshold"):
      val json = ujson.read(write(
        Condition.OverThreshold(Tag("TT-01"), Threshold.Literal(90.0))
      ))
      json("$type").str                shouldBe "OverThreshold"
      json("tag").str                  shouldBe "TT-01"
      json("threshold")("$type").str   shouldBe "Literal"
      json("threshold")("value").num   shouldBe 90.0

    it("Condition.BelowThreshold with Param threshold"):
      val json = ujson.read(write(
        Condition.BelowThreshold(Tag("LT-01"), Threshold.Param(ParamRef("minLevel")))
      ))
      json("$type").str                    shouldBe "BelowThreshold"
      json("tag").str                      shouldBe "LT-01"
      json("threshold")("$type").str       shouldBe "Param"
      json("threshold")("ref")("name").str shouldBe "minLevel"

    it("Threshold.Literal encodes as {$type, value}"):
      val json = ujson.read(write(Threshold.Literal(42.5)))
      json("$type").str  shouldBe "Literal"
      json("value").num  shouldBe 42.5

    it("Threshold.Param encodes as {$type, ref.name}"):
      val json = ujson.read(write(Threshold.Param(ParamRef("setpoint"))))
      json("$type").str       shouldBe "Param"
      json("ref")("name").str shouldBe "setpoint"

  // ── IoMap ────────────────────────────────────────────────────────────────

  describe("Codecs — IoMap"):

    it("encodes as a flat JSON object {tag: ioAddress}, not an array of pairs"):
      val b    = IoMap(Map(Tag("TT-01") -> IOAddress("%IW0.0.1")))
      val json = ujson.read(write(b))
      json.obj.size        shouldBe 1
      json("TT-01").str    shouldBe "%IW0.0.1"

    it("encodes multiple entries as parallel top-level keys"):
      val b = IoMap(Map(
        Tag("TT-01") -> IOAddress("%IW0.0.1"),
        Tag("HT-01") -> IOAddress("%QW0.0.0")
      ))
      val json = ujson.read(write(b))
      json("TT-01").str shouldBe "%IW0.0.1"
      json("HT-01").str shouldBe "%QW0.0.0"

  // ── SigmaProject envelope ─────────────────────────────────────────────────

  describe("Codecs — SigmaProject envelope"):

    it("always writes sigmaFormatVersion, sigmaVersion, cells, and ioMap"):
      val proj = SigmaProject(cells = Vector.empty)
      val json = ujson.read(write(proj))
      json("sigmaFormatVersion").num          shouldBe SigmaProject.CurrentFormatVersion.toDouble
      json("sigmaVersion").str should not be empty
      json("cells").arr                       shouldBe empty
      json.obj.contains("ioMap")              shouldBe true

    it("Option[IoMap] = None writes as null, not absent"):
      val proj = SigmaProject(cells = Vector.empty, ioMap = None)
      val json = ujson.read(write(proj))
      json("ioMap") shouldBe ujson.Null

    // SIGMA F_0143 — one flat map per controller, under the controller's name.
    it("Some(IoMaps) writes each controller's IoMap under its name"):
      val b    = IoMaps.from(
        "PLC1" -> IoMap(Map(Tag("TT-01") -> IOAddress("%IW0.0.1"))),
        "PLC2" -> IoMap(Map(Tag("TT-01") -> IOAddress("%IW8")))
      )
      val proj = SigmaProject(cells = Vector.empty, ioMap = Some(b))
      val json = ujson.read(write(proj))
      json("ioMap")("PLC1")("TT-01").str shouldBe "%IW0.0.1"
      json("ioMap")("PLC2")("TT-01").str shouldBe "%IW8"
      read[SigmaProject](write(proj)).ioMap shouldBe Some(b)

  // ── Structural spot-check with a minimal cell ─────────────────────────────

  describe("Codecs — minimal ProcessCell round-trip shape"):

    val minimalCell = ProcessCell(
      name  = "cell-01",
      role  = "test",
      units = Vector(
        ProcessUnit(
          id   = "TK-01",
          role = "tank",
          conditions = ConditionCatalog(Map(
            "tempHigh" -> Condition.OverThreshold(Tag("TT-01"), Threshold.Literal(90.0)),
            "timer1s"  -> Condition.Clock(Duration(1000L))
          )),
          equipmentModules = Vector(
            EquipmentModule(
              id   = "EM-01",
              role = "heater",
              parameters     = Vector(Parameter("setpoint", "°C", 0, 200)),
              controlModules = Vector(
                ControlModule(CmType.AI, Tag("TT-01"), "temperature"),
                ControlModule(CmType.DO, Tag("HT-01"), "heater",
                  interlock = ConditionRef("tempHigh"))
              ),
              states = Vector(
                State("heating",  Vector(Command(CmRef(Tag("HT-01")), "on"))),
                State("idle",     Vector(Command(CmRef(Tag("HT-01")), "off")))
              )
            )
          ),
          phases = Phases(
            PhaseModelKind.StateMachine,
            Vector(
              Phase(
                name     = "heat-up",
                execute  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("heating")))),
                aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("idle"))))
              )
            )
          )
        )
      )
    )

    it("encodes ProcessCell name and role"):
      val json = ujson.read(write(minimalCell))
      json("name").str shouldBe "cell-01"
      json("role").str shouldBe "test"

    it("encodes units array with correct id"):
      val json  = ujson.read(write(minimalCell))
      val unit  = json("units")(0)
      unit("id").str shouldBe "TK-01"

    it("encodes ConditionCatalog conditions with $type"):
      val json  = ujson.read(write(minimalCell))
      val conds = json("units")(0)("conditions")("byName")
      conds("tempHigh")("$type").str shouldBe "OverThreshold"
      conds("timer1s")("$type").str  shouldBe "Clock"

    it("encodes CmType as plain string inside ControlModule"):
      val json = ujson.read(write(minimalCell))
      val cms  = json("units")(0)("equipmentModules")(0)("controlModules")
      cms(0)("cmType").str shouldBe "AI"
      cms(1)("cmType").str shouldBe "DO"

    it("encodes phases with StateMachine kind as plain string"):
      val json   = ujson.read(write(minimalCell))
      val phases = json("units")(0)("phases")
      phases("kind").str shouldBe "StateMachine"

    it("encodes execute and aborting device assignments"):
      val json  = ujson.read(write(minimalCell))
      val phase = json("units")(0)("phases")("phases")(0)
      // Slots moved under `slotsByState` in M42.2; a Flat slot is still a bare array.
      val slots = phase("slotsByState")
      phase("name").str                         shouldBe "heat-up"
      slots("execute")(0)("device")("id").str   shouldBe "EM-01"
      slots("execute")(0)("status")("name").str shouldBe "heating"
      slots("aborting")(0)("status")("name").str shouldBe "idle"
