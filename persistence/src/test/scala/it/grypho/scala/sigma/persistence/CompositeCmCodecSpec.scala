package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import upickle.default.*
import it.grypho.scala.sigma.core.behavior.*
import Codecs.given

class CompositeCmCodecSpec extends AnyFunSpec with Matchers:

  // ── CM_V2S ────────────────────────────────────────────────────────────────

  describe("CM_V2S codec"):

    val v2s = CM_V2S(Tag("XV-01"), Tag("ZC-01"), "Feed Valve")

    it("round-trips through ControlModule codec"):
      val json   = write[ControlModule](v2s)
      val result = read[ControlModule](json)
      result shouldBe v2s

    it("encodes $type field as CM_V2S"):
      val json = ujson.read(write[ControlModule](v2s))
      json("$type").str shouldBe "CM_V2S"

    it("encodes openCmd and closedFb as plain strings"):
      val json = ujson.read(write[ControlModule](v2s))
      json("openCmd").str  shouldBe "XV-01"
      json("closedFb").str shouldBe "ZC-01"

    it("encodes description"):
      val json = ujson.read(write[ControlModule](v2s))
      json("description").str shouldBe "Feed Valve"

    it("round-trips with default empty description"):
      val noDesc = CM_V2S(Tag("XV-02"), Tag("ZC-02"))
      read[ControlModule](write[ControlModule](noDesc)) shouldBe noDesc

  // ── CM_CV ─────────────────────────────────────────────────────────────────

  describe("CM_CV codec"):

    val cv = CM_CV(Tag("FC-01"), Tag("FT-01"), "Flow Controller")

    it("round-trips through ControlModule codec"):
      read[ControlModule](write[ControlModule](cv)) shouldBe cv

    it("encodes $type field as CM_CV"):
      ujson.read(write[ControlModule](cv))("$type").str shouldBe "CM_CV"

    it("encodes positionCmd and positionFb"):
      val json = ujson.read(write[ControlModule](cv))
      json("positionCmd").str shouldBe "FC-01"
      json("positionFb").str  shouldBe "FT-01"

  // ── CM_M2S ────────────────────────────────────────────────────────────────

  describe("CM_M2S codec"):

    val m2s = CM_M2S(Tag("M-01"), Tag("ZS-01"), "Feed Pump")

    it("round-trips through ControlModule codec"):
      read[ControlModule](write[ControlModule](m2s)) shouldBe m2s

    it("encodes $type field as CM_M2S"):
      ujson.read(write[ControlModule](m2s))("$type").str shouldBe "CM_M2S"

    it("encodes runCmd and runFb"):
      val json = ujson.read(write[ControlModule](m2s))
      json("runCmd").str shouldBe "M-01"
      json("runFb").str  shouldBe "ZS-01"

  // ── CM_MFD ────────────────────────────────────────────────────────────────

  describe("CM_MFD codec"):

    val mfd = CM_MFD(Tag("VSD-01"), Tag("VSD-01-FBK"), "Variable Speed Drive")

    it("round-trips through ControlModule codec"):
      read[ControlModule](write[ControlModule](mfd)) shouldBe mfd

    it("encodes $type field as CM_MFD"):
      ujson.read(write[ControlModule](mfd))("$type").str shouldBe "CM_MFD"

    it("encodes speedCmd and speedFb"):
      val json = ujson.read(write[ControlModule](mfd))
      json("speedCmd").str shouldBe "VSD-01"
      json("speedFb").str  shouldBe "VSD-01-FBK"

  // ── PrimitiveCM backward compat ───────────────────────────────────────────

  describe("PrimitiveCM backward compat"):

    val prim = PrimitiveCM(CmType.AI, Tag("TT-01"), "Temperature", ConditionRef.AlwaysTrue)

    it("PrimitiveCM does NOT include $type field (keeps old format)"):
      val json = ujson.read(write[ControlModule](prim))
      json.obj.contains("$type") shouldBe false

    it("PrimitiveCM encodes cmType as a plain string"):
      val json = ujson.read(write[ControlModule](prim))
      json("cmType").str shouldBe "AI"

    it("JSON without $type reads back as PrimitiveCM"):
      val raw = """{"cmType":"DO","tag":"HT-01","description":"Heater","interlock":{"name":"__always_true__"}}"""
      read[ControlModule](raw) shouldBe PrimitiveCM(CmType.DO, Tag("HT-01"), "Heater", ConditionRef.AlwaysTrue)

    it("ControlModule(CmType.AI, …) constructor still creates a PrimitiveCM"):
      ControlModule(CmType.AI, Tag("TT-01"), "test") shouldBe a[PrimitiveCM]

  // ── Mixed-CM EquipmentModule round-trip ───────────────────────────────────

  private val mixedEM = EquipmentModule(
    id   = "EM-01",
    role = "valve assembly",
    controlModules = Vector(
      PrimitiveCM(CmType.AI, Tag("TT-01"), "Temperature"),
      CM_V2S(Tag("XV-01"),  Tag("ZC-01"),  "Feed Valve"),
      CM_CV(Tag("FC-01"),   Tag("FT-01"),  "Flow Controller"),
      CM_M2S(Tag("M-01"),   Tag("ZS-01"),  "Feed Pump"),
      CM_MFD(Tag("VSD-01"), Tag("VSD-FBK"), "Drive")
    )
  )

  describe("EquipmentModule with mixed CMs round-trips"):

    it("round-trips through SigmaProject encode/decode"):
      val proj = SigmaProject(cells = Vector(ProcessCell("c", "r",
        Vector(ProcessUnit("u", "r", ConditionCatalog(Map.empty), Vector(mixedEM),
          Phases(PhaseModelKind.StateMachine, Vector.empty))))))
      val json = SigmaProject.encode(proj)
      val back = SigmaProject.decode(json)
      back.map(_.cells.head.units.head.equipmentModules.head.controlModules) shouldBe
        Right(mixedEM.controlModules)

    it("preserves all five CM subtypes after round-trip"):
      val json = write[EquipmentModule](mixedEM)
      val back = read[EquipmentModule](json)
      back.controlModules.size shouldBe 5
      back.controlModules(0) shouldBe a[PrimitiveCM]
      back.controlModules(1) shouldBe a[CM_V2S]
      back.controlModules(2) shouldBe a[CM_CV]
      back.controlModules(3) shouldBe a[CM_M2S]
      back.controlModules(4) shouldBe a[CM_MFD]
