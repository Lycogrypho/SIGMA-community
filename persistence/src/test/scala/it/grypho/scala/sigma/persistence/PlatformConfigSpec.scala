package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import upickle.default.*
import Codecs.given

class PlatformConfigSpec extends AnyFunSpec with Matchers:

  // ── Sub-config encoding ───────────────────────────────────────────────────

  describe("PlcConfig"):

    it("encodes both fields"):
      val json = ujson.read(write(PlcConfig("Siemens TIA", "192.168.1.1")))
      json("brand").str   shouldBe "Siemens TIA"
      json("address").str shouldBe "192.168.1.1"

    it("round-trips"):
      val cfg = PlcConfig("Rockwell Studio 5000", "10.0.0.5")
      read[PlcConfig](write(cfg)) shouldBe cfg

  describe("ScadaConfig"):

    it("encodes brand"):
      ujson.read(write(ScadaConfig("Ignition")))("brand").str shouldBe "Ignition"

    it("round-trips"):
      val cfg = ScadaConfig("WinCC")
      read[ScadaConfig](write(cfg)) shouldBe cfg

  describe("OpcConfig"):

    it("encodes brand"):
      ujson.read(write(OpcConfig("Kepware")))("brand").str shouldBe "Kepware"

    it("round-trips"):
      val cfg = OpcConfig("Eclipse Milo")
      read[OpcConfig](write(cfg)) shouldBe cfg

  // ── PlatformConfig encoding ───────────────────────────────────────────────

  describe("PlatformConfig"):

    it("encodes all three sub-configs when present"):
      val p    = PlatformConfig(
        plc   = Some(PlcConfig("Siemens TIA", "192.168.0.1")),
        scada = Some(ScadaConfig("Ignition")),
        opc   = Some(OpcConfig("Kepware"))
      )
      val json = ujson.read(write(p))
      json("plc")("brand").str    shouldBe "Siemens TIA"
      json("scada")("brand").str  shouldBe "Ignition"
      json("opc")("brand").str    shouldBe "Kepware"

    it("encodes None sub-configs as null (never omitted)"):
      val p    = PlatformConfig()
      val json = ujson.read(write(p))
      json("plc")   shouldBe ujson.Null
      json("scada") shouldBe ujson.Null
      json("opc")   shouldBe ujson.Null

    it("encodes a partial config — only plc present"):
      val p    = PlatformConfig(plc = Some(PlcConfig("Rockwell", "10.0.0.1")))
      val json = ujson.read(write(p))
      json("plc")("brand").str shouldBe "Rockwell"
      json("scada")            shouldBe ujson.Null
      json("opc")              shouldBe ujson.Null

    it("round-trips a fully populated PlatformConfig"):
      val p = PlatformConfig(
        plc   = Some(PlcConfig("Siemens TIA", "192.168.0.1")),
        scada = Some(ScadaConfig("Ignition")),
        opc   = Some(OpcConfig("Kepware"))
      )
      read[PlatformConfig](write(p)) shouldBe p

    it("round-trips an empty PlatformConfig (all None)"):
      val p = PlatformConfig()
      read[PlatformConfig](write(p)) shouldBe p

    it("round-trips a partial PlatformConfig"):
      val p = PlatformConfig(scada = Some(ScadaConfig("WinCC")))
      read[PlatformConfig](write(p)) shouldBe p

  // ── SigmaProject integration ──────────────────────────────────────────────

  private val fullPlatform = PlatformConfig(
      plc   = Some(PlcConfig("Siemens TIA", "192.168.0.1")),
      scada = Some(ScadaConfig("Ignition")),
      opc   = Some(OpcConfig("Kepware"))
    )

  describe("SigmaProject with PlatformConfig"):

    it("platform = None writes null, not absent"):
      val proj = SigmaProject(cells = Vector.empty)
      val json = ujson.read(write(proj))
      json.obj.contains("platform") shouldBe true
      json("platform")              shouldBe ujson.Null

    it("platform = Some(...) round-trips through SigmaProject.encode/decode"):
      val proj   = SigmaProject(cells = Vector.empty, platform = Some(fullPlatform))
      val result = SigmaProject.decode(SigmaProject.encode(proj))
      result shouldBe Right(proj)

    it("platform = None round-trips"):
      val proj   = SigmaProject(cells = Vector.empty, platform = None)
      val result = SigmaProject.decode(SigmaProject.encode(proj))
      result shouldBe Right(proj)

    it("old JSON without platform field decodes as platform = None"):
      val oldJson =
        """{"sigmaFormatVersion":1,"sigmaVersion":"old","cells":[],"binding":null}"""
      val result = SigmaProject.decode(oldJson)
      result.map(_.platform) shouldBe Right(None)
