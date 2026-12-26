package it.grypho.scala.sigma.hmicore

import org.scalatest.funspec.AnyFunSpec
import upickle.default.*

/** Round-trip and wire-format tests for the `hmi-core` shared DTOs. */
class HmiCoreDtoSpec extends AnyFunSpec:

  describe("PhaseOuterState"):
    it("round-trips all enum cases"):
      PhaseOuterState.all.foreach { s =>
        assert(read[PhaseOuterState](write(s)) == s)
      }

    // M42.9 — all seventeen PackML states, in PackML number order. That this
    // matches `OuterStateRegistry` is checked in `hmi`, the only module that can
    // see both; here it is pinned as a literal so a reordering is visible.
    it("allKeys are lowercase names in PackML state order"):
      assert(PhaseOuterState.allKeys == Vector(
        "clearing", "stopped", "starting", "idle", "suspended", "execute", "stopping",
        "aborting", "aborted", "holding", "held", "unholding",
        "suspending", "unsuspending", "resetting", "completing", "complete"))

  describe("StatusMutationRequest"):
    it("round-trips through uPickle"):
      val req = StatusMutationRequest("cell1", "U-01", "fill", "execute", "EM-01", "open")
      assert(read[StatusMutationRequest](write(req)) == req)

    it("uses expected JSON field names"):
      val json = ujson.read(write(StatusMutationRequest("c", "u", "p", "s", "e", "st")))
      assert(json("cell").str == "c")
      assert(json("unit").str == "u")
      assert(json("phase").str == "p")
      assert(json("state").str == "s")
      assert(json("em").str == "e")
      assert(json("status").str == "st")

  describe("RenameRequest"):
    it("round-trips with all optional fields present"):
      val req = RenameRequest("em", "cell1", Some("U-01"), Some("EM-01"), "EM-77")
      assert(read[RenameRequest](write(req)) == req)

    it("round-trips with optional fields absent"):
      val req = RenameRequest("cell", "cell1", None, None, "cell2")
      assert(read[RenameRequest](write(req)) == req)

    it("reads a JSON object that omits optional fields"):
      val json = """{"kind":"cell","cell":"cell1","newName":"cell2"}"""
      val req  = read[RenameRequest](json)
      assert(req.kind == "cell" && req.unit.isEmpty && req.em.isEmpty && req.newName == "cell2")

  describe("AddCmRequest"):
    it("round-trips"):
      val req = AddCmRequest("cell1", "U-01", "EM-01", "AI", "TT-01", "Temp")
      assert(read[AddCmRequest](write(req)) == req)

    it("uses the default description when field is absent"):
      val json = """{"cell":"c","unit":"u","em":"e","cmType":"AI","tag":"T"}"""
      val req  = read[AddCmRequest](json)
      assert(req.description == "")

  describe("RemoveCmRequest"):
    it("round-trips"):
      val req = RemoveCmRequest("cell1", "U-01", "EM-01", "LT-01")
      assert(read[RemoveCmRequest](write(req)) == req)

  describe("DescriptionRequest"):
    it("round-trips with all optional fields"):
      val req = DescriptionRequest("cm", "cell1", Some("U-01"), Some("EM-01"), Some("LT-01"), "text")
      assert(read[DescriptionRequest](write(req)) == req)

    it("round-trips with only required fields"):
      val req = DescriptionRequest("cell", "cell1", text = "desc")
      assert(read[DescriptionRequest](write(req)) == req)

  describe("GenerateResponse"):
    it("round-trips"):
      val resp = GenerateResponse("st", "/out", Vector("cell1/phase.st", "cell1/header.st"))
      assert(read[GenerateResponse](write(resp)) == resp)

    it("uses the 'files' key"):
      val json = ujson.read(write(GenerateResponse("st", "/out", Vector("a.st"))))
      assert(json("files").arr.map(_.str) == Seq("a.st"))

  describe("MutationError"):
    it("round-trips and uses the 'error' key"):
      val err  = MutationError("something went wrong")
      val json = ujson.read(write(err))
      assert(json("error").str == "something went wrong")
      assert(read[MutationError](write(err)) == err)

  describe("HierarchyResponse"):
    it("round-trips a nested hierarchy"):
      val resp = HierarchyResponse(Vector(
        CellNode("cell1", "Tank cell", Vector(
          UnitNode("U-01", "Tank", Vector(ConditionNode("High level", 1, "OverThreshold", tagField = Some("LT-01"), thresholdParam = Some("Max level"))), Vector(
            EmNode("EM-01", "Inlet", Vector(ParameterNode("Max level", "%", 0.0, 100.0)),
              Vector(StateNode("open"), StateNode("closed")),
              Vector(CmNode("AI", Vector("LT-01"), "Level tx")))
          ), Vector(
            PhaseNode("fill", Map(
              "execute"  -> PhaseSlotNode("Flat", Vector(DeviceStatusNode("EM-01", "open")), Vector.empty, Vector.empty),
              "aborting" -> PhaseSlotNode("Flat", Vector(DeviceStatusNode("EM-01", "closed")), Vector.empty, Vector.empty)
            ))
          ))
        ))
      ))
      assert(read[HierarchyResponse](write(resp)) == resp)

    it("serializes slots map with Flat kind and statuses array"):
      val phase = PhaseNode("fill", Map(
        "execute" -> PhaseSlotNode("Flat", Vector(DeviceStatusNode("EM-01", "open")), Vector.empty, Vector.empty)
      ))
      val json = ujson.read(write(phase))
      assert(json("slots")("execute")("kind").str == "Flat")
      assert(json("slots")("execute")("statuses")(0)("em").str == "EM-01")
      assert(json("slots")("execute")("statuses")(0)("status").str == "open")

    it("round-trips a Machine slot with sub-statuses and transitions"):
      val slot = PhaseSlotNode(
        "Machine",
        Vector.empty,
        Vector(
          SubStatusNode("slow", Vector(DeviceStatusNode("EM-01", "low"))),
          SubStatusNode("fast", Vector(DeviceStatusNode("EM-01", "high")))
        ),
        Vector(TransitionNode("SpeedHigh", "SubStatus", "fast"))
      )
      assert(read[PhaseSlotNode](write(slot)) == slot)
