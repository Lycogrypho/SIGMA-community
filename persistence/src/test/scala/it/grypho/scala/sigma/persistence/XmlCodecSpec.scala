package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*
import scala.xml.XML

class XmlCodecSpec extends AnyFunSpec with Matchers:

  // ── Fixtures ──────────────────────────────────────────────────────────────

  private val tt = Tag("TT-01-01-01")
  private val ht = Tag("HT-01-01-01")
  private val lt = Tag("LT-01-03-01")
  private val xi = Tag("XV-01-03-01")
  private val xo = Tag("XV-01-03-02")
  private val mm = Tag("M-01-02-01")

  private val catalog = ConditionCatalog(
    byName = Map(
      "Timer 1s"           -> Condition.Clock(Duration(1000L)),
      "Outlet valve open"  -> Condition.Status(xo),
      "Level over minimum" -> Condition.OverThreshold(lt, Threshold.Param(ParamRef("Min level"))),
      "Level below max"    -> Condition.BelowThreshold(lt, Threshold.Param(ParamRef("Max level"))),
      "Level not null"     -> Condition.OverThreshold(lt, Threshold.Literal(0.0))
    ),
    order = Vector("Level below max", "Level not null", "Level over minimum", "Outlet valve open", "Timer 1s")
  )

  private val heater = EquipmentModule("EM-01-01", "Heater",
    parameters     = Vector(Parameter("Setpoint", "°C", 0.0, 200.0)),
    controlModules = Vector(
      PrimitiveCM(CmType.AI, tt, "Fluid Temperature", ConditionRef.AlwaysTrue),
      PrimitiveCM(CmType.DO, ht, "Heater",            ConditionRef("Level over minimum"))
    ),
    states = Vector(
      State("heating", Vector(Command(CmRef(ht), "start", None, Vector(ConditionRef("Level over minimum"))))),
      State("off", Vector(Command(CmRef(ht), "stop")))
    )
  )

  private val mixer = EquipmentModule("EM-01-02", "Mixer",
    parameters     = Vector(
      Parameter("Slow speed", "RPM", 0.0, 300.0),
      Parameter("High speed", "RPM", 0.0, 300.0)
    ),
    controlModules = Vector(PrimitiveCM(CmType.AO, mm, "Mixer Motor", ConditionRef.AlwaysTrue)),
    states = Vector(
      State("mixing", Vector(
        Command(CmRef(mm), "start", Some(CommandValue.Param(ParamRef("Slow speed"))), Vector(ConditionRef("Level over minimum")))
      )),
      State("off", Vector(Command(CmRef(mm), "stop")))
    )
  )

  private val tank = EquipmentModule("EM-01-03", "Tank",
    parameters     = Vector(
      Parameter("Min level", "l", 0.0, 10000.0),
      Parameter("Max level", "l", 0.0, 10000.0)
    ),
    controlModules = Vector(
      PrimitiveCM(CmType.AI, lt, "Tank Level",   ConditionRef.AlwaysTrue),
      PrimitiveCM(CmType.DO, xi, "Inlet Valve",  ConditionRef.AlwaysTrue),
      PrimitiveCM(CmType.DO, xo, "Outlet Valve", ConditionRef.AlwaysTrue),
      CM_V2S(xi, xo, "Inlet/Outlet pair")
    ),
    states = Vector(
      State("filling",  Vector(Command(CmRef(xi), "Open"))),
      State("draining", Vector(Command(CmRef(xo), "Open"))),
      State("holding",  Vector(Command(CmRef(xi), "Close"), Command(CmRef(xo), "Close")))
    )
  )

  private val tankPhases = Phases(PhaseModelKind.StateMachine, Vector(
    Phase("fill",
      execute    = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01-03"), StateRef("filling")))),
      aborting   = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01-03"), StateRef("draining")))),
      resetting  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01-03"), StateRef("holding")))),
      starting   = PhaseSlot.Flat(),
      completing = PhaseSlot.Flat(),
      holding    = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01-03"), StateRef("holding")))),
      held       = PhaseSlot.Flat()
    ),
    Phase("heat",
      execute  = PhaseSlot.Flat(Vector(
        DeviceStatus(EmRef("EM-01-01"), StateRef("heating")),
        DeviceStatus(EmRef("EM-01-02"), StateRef("mixing"))
      )),
      aborting = PhaseSlot.Flat(Vector(
        DeviceStatus(EmRef("EM-01-01"), StateRef("off")),
        DeviceStatus(EmRef("EM-01-03"), StateRef("draining"))
      ))
    )
  ))

  private val fullProject = SigmaProject(cells = Vector(
    ProcessCell("tank_cell", "Formulation Tank", Vector(
      ProcessUnit("TK-01", "stirred-tank", catalog, Vector(heater, mixer, tank), tankPhases)
    ))
  ))

  private val emptyProject = SigmaProject(cells = Vector.empty)

  // Helper: build a project with a single condition and return its <condition> element
  private def encodeConditionNode(name: String, cond: Condition) =
    val project = emptyProject.copy(cells = Vector(ProcessCell("c", "r", Vector(
      ProcessUnit("u", "r", ConditionCatalog(Map(name -> cond)),
        Vector.empty, Phases(PhaseModelKind.StateMachine, Vector.empty))
    ))))
    (XML.loadString(SigmaProject.encodeXml(project)) \\ "condition").head

  // Helper: build a project with given CMs and return all <cm> elements
  private def encodeCmNodes(cms: ControlModule*) =
    val em = EquipmentModule("EM-01", "r", Vector.empty, cms.toVector, Vector.empty)
    val project = emptyProject.copy(cells = Vector(ProcessCell("c", "r", Vector(
      ProcessUnit("u", "r", ConditionCatalog(Map.empty), Vector(em),
        Phases(PhaseModelKind.StateMachine, Vector.empty))
    ))))
    XML.loadString(SigmaProject.encodeXml(project)) \\ "cm"

  private lazy val fullRoot = XML.loadString(SigmaProject.encodeXml(fullProject))

  // ── Round-trip ────────────────────────────────────────────────────────────

  describe("XmlCodecs — round-trip"):

    it("encodeXml / decodeXml is identity on an empty-cells project"):
      SigmaProject.decodeXml(SigmaProject.encodeXml(emptyProject)) shouldBe Right(emptyProject)

    it("encodeXml / decodeXml is identity on a full project with all condition types"):
      SigmaProject.decodeXml(SigmaProject.encodeXml(fullProject)) shouldBe Right(fullProject)

    it("round-trip preserves sigmaFormatVersion"):
      SigmaProject.decodeXml(SigmaProject.encodeXml(fullProject))
        .map(_.sigmaFormatVersion) shouldBe Right(SigmaProject.CurrentFormatVersion)

    it("round-trip preserves sigmaVersion"):
      SigmaProject.decodeXml(SigmaProject.encodeXml(fullProject))
        .map(_.sigmaVersion) shouldBe Right(fullProject.sigmaVersion)

    it("round-trip preserves all cells, units, EMs, and CMs"):
      val decoded = SigmaProject.decodeXml(SigmaProject.encodeXml(fullProject)).toOption.get
      decoded.cells.size                                   shouldBe 1
      decoded.cells.head.units.size                        shouldBe 1
      decoded.cells.head.units.head.equipmentModules.size  shouldBe 3
      decoded.cells.head.units.head.equipmentModules.head
             .controlModules.size                          shouldBe 2

    it("round-trip preserves condition catalog"):
      val decoded = SigmaProject.decodeXml(SigmaProject.encodeXml(fullProject)).toOption.get
      decoded.cells.head.units.head.conditions.byName.keySet shouldBe catalog.byName.keySet

    it("round-trip preserves phases and device assignments"):
      val decoded = SigmaProject.decodeXml(SigmaProject.encodeXml(fullProject)).toOption.get
      val phases  = decoded.cells.head.units.head.phases
      phases.kind               shouldBe PhaseModelKind.StateMachine
      phases.phases.size        shouldBe 2
      phases.phases.head.name   shouldBe "fill"
      phases.phases.head.execute.assignments.size   shouldBe 1
      phases.phases.head.resetting.assignments.size shouldBe 1

    it("round-trip preserves the I/O map when present"):
      val withBinding = fullProject.copy(ioMap = Some(IoMaps.from("tank_cell" -> IoMap(Map(
        Tag("TT-01-01-01") -> IOAddress("%IW0.0"),
        Tag("HT-01-01-01") -> IOAddress("%QW0.0")
      )))))
      SigmaProject.decodeXml(SigmaProject.encodeXml(withBinding)) shouldBe Right(withBinding)

    it("round-trip preserves platform config when present"):
      val withPlatform = fullProject.copy(platform = Some(PlatformConfig(
        plc   = Some(PlcConfig("Siemens TIA", "192.168.1.10")),
        scada = Some(ScadaConfig("Ignition")),
        opc   = Some(OpcConfig("Eclipse Milo"))
      )))
      SigmaProject.decodeXml(SigmaProject.encodeXml(withPlatform)) shouldBe Right(withPlatform)

  // ── Root element encoding ─────────────────────────────────────────────────

  describe("XmlCodecs — root element"):

    it("sigmaFormatVersion attribute matches CurrentFormatVersion"):
      val root = XML.loadString(SigmaProject.encodeXml(emptyProject))
      (root \ "@sigmaFormatVersion").text.toInt shouldBe SigmaProject.CurrentFormatVersion

    it("sigmaVersion attribute is non-empty"):
      val root = XML.loadString(SigmaProject.encodeXml(emptyProject))
      (root \ "@sigmaVersion").text should not be empty

    it("root element is named SigmaProject"):
      SigmaProject.encodeXml(emptyProject) should include("<SigmaProject ")

    it("<cells> element is always present"):
      val root = XML.loadString(SigmaProject.encodeXml(emptyProject))
      (root \ "cells").size shouldBe 1

    it("no <platform> element when platform is None"):
      val root = XML.loadString(SigmaProject.encodeXml(emptyProject))
      (root \ "platform").size shouldBe 0

    it("<platform> element present when Some and carries sub-elements"):
      val p    = emptyProject.copy(platform = Some(PlatformConfig(plc = Some(PlcConfig("X", "1.2.3.4")))))
      val root = XML.loadString(SigmaProject.encodeXml(p))
      (root \ "platform").size shouldBe 1
      (root \ "platform" \ "plc" \ "@brand").text   shouldBe "X"
      (root \ "platform" \ "plc" \ "@address").text shouldBe "1.2.3.4"

    it("no <ioMap> element when the I/O map is None"):
      val root = XML.loadString(SigmaProject.encodeXml(emptyProject))
      (root \ "ioMap").size shouldBe 0

    it("<ioMap> entries carry tag and address attributes, under their controller"):
      val p    = emptyProject.copy(ioMap = Some(IoMaps.from("PLC1" -> IoMap(Map(Tag("TT-01") -> IOAddress("%IW0"))))))
      val root = XML.loadString(SigmaProject.encodeXml(p))
      (root \ "ioMap" \ "controller" \ "@name").text              shouldBe "PLC1"
      (root \ "ioMap" \ "controller" \ "entry" \ "@tag").text     shouldBe "TT-01"
      (root \ "ioMap" \ "controller" \ "entry" \ "@address").text shouldBe "%IW0"

    // SIGMA F_0143 — a tag on two controllers keeps both addresses, and an exemption with no
    // address survives the round trip.
    it("round-trips a tag addressed on two controllers, and an exemption alone"):
      val p = emptyProject.copy(ioMap = Some(IoMaps.from(
        "PLC1" -> IoMap(Map(Tag("TT-01") -> IOAddress("%IW0"))),
        "PLC2" -> IoMap(Map(Tag("TT-01") -> IOAddress("%IW8")), Set(Tag("SC-01")))
      )))
      SigmaProject.decodeXml(SigmaProject.encodeXml(p)) shouldBe Right(p)

  // ── Condition encoding ────────────────────────────────────────────────────

  describe("XmlCodecs — condition encoding"):

    it("Clock condition has type=Clock and periodMs attribute"):
      val n = encodeConditionNode("T", Condition.Clock(Duration(500L)))
      (n \ "@type").text     shouldBe "Clock"
      (n \ "@periodMs").text shouldBe "500"

    it("Status condition has type=Status and tag attribute"):
      val n = encodeConditionNode("S", Condition.Status(Tag("XV-01")))
      (n \ "@type").text shouldBe "Status"
      (n \ "@tag").text  shouldBe "XV-01"

    it("OverThreshold with literal threshold encodes thresholdValue"):
      val n = encodeConditionNode("O", Condition.OverThreshold(Tag("LT-01"), Threshold.Literal(5.0)))
      (n \ "@type").text           shouldBe "OverThreshold"
      (n \ "@tag").text            shouldBe "LT-01"
      (n \ "@thresholdKind").text  shouldBe "literal"
      (n \ "@thresholdValue").text shouldBe "5.0"

    it("OverThreshold with param threshold encodes thresholdParam"):
      val n = encodeConditionNode("O", Condition.OverThreshold(Tag("LT-01"), Threshold.Param(ParamRef("Min"))))
      (n \ "@thresholdKind").text  shouldBe "param"
      (n \ "@thresholdParam").text shouldBe "Min"

    it("BelowThreshold with literal threshold"):
      val n = encodeConditionNode("B", Condition.BelowThreshold(Tag("LT-01"), Threshold.Literal(99.5)))
      (n \ "@type").text           shouldBe "BelowThreshold"
      (n \ "@thresholdValue").text shouldBe "99.5"

    it("BelowThreshold with param threshold encodes thresholdParam"):
      val n = encodeConditionNode("B", Condition.BelowThreshold(Tag("LT-01"), Threshold.Param(ParamRef("Max"))))
      (n \ "@thresholdKind").text  shouldBe "param"
      (n \ "@thresholdParam").text shouldBe "Max"

  // ── CM encoding ───────────────────────────────────────────────────────────

  describe("XmlCodecs — control module encoding"):

    it("PrimitiveCM AI has type=AI, tag, description, interlock"):
      val nodes = encodeCmNodes(PrimitiveCM(CmType.AI, Tag("TT-01"), "Temperature", ConditionRef.AlwaysTrue))
      (nodes.head \ "@type").text        shouldBe "AI"
      (nodes.head \ "@tag").text         shouldBe "TT-01"
      (nodes.head \ "@description").text shouldBe "Temperature"
      (nodes.head \ "@interlock").text   shouldBe "__always_true__"

    it("PrimitiveCM DO carries named interlock"):
      val nodes = encodeCmNodes(PrimitiveCM(CmType.DO, Tag("HT-01"), "Heater", ConditionRef("Level over minimum")))
      (nodes.head \ "@type").text      shouldBe "DO"
      (nodes.head \ "@interlock").text shouldBe "Level over minimum"

    it("PrimitiveCM AO has type=AO"):
      val nodes = encodeCmNodes(PrimitiveCM(CmType.AO, Tag("SP-01"), "Setpoint", ConditionRef.AlwaysTrue))
      (nodes.head \ "@type").text shouldBe "AO"

    it("CM_V2S has type=CM_V2S, openCmd and closedFb attributes"):
      val nodes = encodeCmNodes(CM_V2S(Tag("XV-01"), Tag("ZC-01"), "Feed Valve"))
      (nodes.head \ "@type").text     shouldBe "CM_V2S"
      (nodes.head \ "@openCmd").text  shouldBe "XV-01"
      (nodes.head \ "@closedFb").text shouldBe "ZC-01"

    it("CM_CV has type=CM_CV, positionCmd and positionFb"):
      val nodes = encodeCmNodes(CM_CV(Tag("FC-01"), Tag("FT-01"), "Flow Ctrl"))
      (nodes.head \ "@type").text        shouldBe "CM_CV"
      (nodes.head \ "@positionCmd").text shouldBe "FC-01"
      (nodes.head \ "@positionFb").text  shouldBe "FT-01"

    it("CM_M2S has type=CM_M2S, runCmd and runFb"):
      val nodes = encodeCmNodes(CM_M2S(Tag("M-01"), Tag("ZS-01"), "Pump"))
      (nodes.head \ "@type").text   shouldBe "CM_M2S"
      (nodes.head \ "@runCmd").text shouldBe "M-01"
      (nodes.head \ "@runFb").text  shouldBe "ZS-01"

    it("CM_MFD has type=CM_MFD, speedCmd and speedFb"):
      val nodes = encodeCmNodes(CM_MFD(Tag("VSD-01"), Tag("VSD-01-FBK"), "VSD"))
      (nodes.head \ "@type").text     shouldBe "CM_MFD"
      (nodes.head \ "@speedCmd").text shouldBe "VSD-01"
      (nodes.head \ "@speedFb").text  shouldBe "VSD-01-FBK"

  // ── Phase encoding ────────────────────────────────────────────────────────

  describe("XmlCodecs — phase encoding"):

    it("phases element carries kind attribute"):
      (fullRoot \\ "phases" \ "@kind").text shouldBe "StateMachine"

    it("phase name attribute is present"):
      (fullRoot \\ "phase").map(n => (n \ "@name").text).toSet should contain("fill")

    it("execute block contains device elements"):
      val fillPhase = (fullRoot \\ "phase").find(n => (n \ "@name").text == "fill").get
      (fillPhase \ "execute" \ "device").size shouldBe 1

    it("device element carries em and state attributes"):
      val dev = (fullRoot \\ "phase" \ "execute" \ "device").head
      (dev \ "@em").text    should not be empty
      (dev \ "@state").text should not be empty

    it("aborting block is present in fill phase"):
      val fillPhase = (fullRoot \\ "phase").find(n => (n \ "@name").text == "fill").get
      (fillPhase \ "aborting" \ "device").size shouldBe 1

    it("non-empty optional blocks are emitted; empty blocks are omitted"):
      val fillPhase = (fullRoot \\ "phase").find(n => (n \ "@name").text == "fill").get
      (fillPhase \ "resetting" \ "device").size shouldBe 1  // non-empty → emitted
      val heatPhase = (fullRoot \\ "phase").find(n => (n \ "@name").text == "heat").get
      (heatPhase \ "resetting").size            shouldBe 0  // empty → omitted

    it("PetriNet kind round-trips"):
      val p = emptyProject.copy(cells = Vector(ProcessCell("c", "r", Vector(
        ProcessUnit("u", "r", ConditionCatalog(Map.empty), Vector.empty,
          Phases(PhaseModelKind.PetriNet, Vector.empty))
      ))))
      SigmaProject.decodeXml(SigmaProject.encodeXml(p))
        .map(_.cells.head.units.head.phases.kind) shouldBe Right(PhaseModelKind.PetriNet)

  // ── Command encoding ──────────────────────────────────────────────────────

  describe("XmlCodecs — command encoding"):

    it("command with guard encodes <guard name=...> element"):
      val cmd = (fullRoot \\ "command").find(n => (n \ "@action").text == "start").get
      (cmd \ "guard").size should be >= 1

    it("command with paramRef encodes <value name=...> element"):
      val cmd = (fullRoot \\ "command")
        .find(n => (n \ "value").exists(v => (v \ "@name").text.contains("speed")))
      cmd should not be empty
      (cmd.get \ "value" \ "@name").text should include("speed")

    it("command without value has no <value> child"):
      val cmdStop = (fullRoot \\ "command").find(n => (n \ "@action").text == "stop").get
      (cmdStop \ "value").size shouldBe 0

  // ── indent parameter ──────────────────────────────────────────────────────

  describe("XmlCodecs — indent parameter"):

    it("indent=0 produces output without indented lines"):
      val compact = SigmaProject.encodeXml(fullProject, indent = 0)
      compact should not include "\n  <"

    it("indent=2 output contains indented lines"):
      val pretty = SigmaProject.encodeXml(fullProject, indent = 2)
      pretty should include("\n  <")

    it("indent=0 and indent=2 outputs both round-trip to the same model"):
      val m0 = SigmaProject.decodeXml(SigmaProject.encodeXml(fullProject, indent = 0))
      val m2 = SigmaProject.decodeXml(SigmaProject.encodeXml(fullProject, indent = 2))
      m0 shouldBe m2

  // ── Version gating ────────────────────────────────────────────────────────

  describe("XmlCodecs — version gating"):

    it("decodeXml rejects sigmaFormatVersion > CurrentFormatVersion"):
      val future = """<SigmaProject sigmaFormatVersion="999" sigmaVersion="x"><cells/></SigmaProject>"""
      XmlCodecs.decodeXml(future) shouldBe Left(DecodeError.UnsupportedVersion(999))

    it("decodeXml rejects sigmaFormatVersion = 0"):
      val zero = """<SigmaProject sigmaFormatVersion="0" sigmaVersion="x"><cells/></SigmaProject>"""
      XmlCodecs.decodeXml(zero) shouldBe Left(DecodeError.UnsupportedVersion(0))

    it("decodeXml returns ParseError on malformed XML"):
      XmlCodecs.decodeXml("not xml at all") shouldBe a[Left[?, ?]]
      XmlCodecs.decodeXml("not xml at all").left.toOption.get shouldBe a[DecodeError.ParseError]

    it("decodeXml returns ParseError when sigmaFormatVersion attribute is absent"):
      val noVersion = """<SigmaProject sigmaVersion="x"><cells/></SigmaProject>"""
      XmlCodecs.decodeXml(noVersion) shouldBe a[Left[?, ?]]
      XmlCodecs.decodeXml(noVersion).left.toOption.get shouldBe a[DecodeError.ParseError]

    it("decodeXml accepts sigmaFormatVersion = 1"):
      val v1 = """<SigmaProject sigmaFormatVersion="1" sigmaVersion="test"><cells/></SigmaProject>"""
      XmlCodecs.decodeXml(v1) shouldBe a[Right[?, ?]]

    it("DecodeError.UnsupportedVersion.message is non-empty"):
      DecodeError.UnsupportedVersion(999).message should not be empty

    it("DecodeError.ParseError.message equals the given string"):
      DecodeError.ParseError("oops").message shouldBe "oops"

  // ── XXE / DOCTYPE hardening ───────────────────────────────────────────────

  describe("XmlCodecs — XXE hardening"):

    it("rejects XML with an inline DOCTYPE entity declaration"):
      val xxe =
        """<?xml version="1.0"?>""" +
        """<!DOCTYPE foo [<!ENTITY xxe "evil">]>""" +
        """<SigmaProject sigmaFormatVersion="1" sigmaVersion="x"><cells/></SigmaProject>"""
      XmlCodecs.decodeXml(xxe) shouldBe a[Left[?, ?]]
      XmlCodecs.decodeXml(xxe).left.toOption.get shouldBe a[DecodeError.ParseError]

    it("rejects XML with a SYSTEM entity (classic XXE)"):
      val xxe =
        """<?xml version="1.0"?>""" +
        """<!DOCTYPE foo [<!ENTITY f SYSTEM "file:///etc/passwd">]>""" +
        """<SigmaProject sigmaFormatVersion="1" sigmaVersion="x"><cells/></SigmaProject>"""
      XmlCodecs.decodeXml(xxe) shouldBe a[Left[?, ?]]
      XmlCodecs.decodeXml(xxe).left.toOption.get shouldBe a[DecodeError.ParseError]

    it("rejects XML with a billion-laughs DOCTYPE (entity expansion DoS)"):
      val xxe =
        """<?xml version="1.0"?>""" +
        """<!DOCTYPE lolz [<!ENTITY lol "lol"><!ENTITY lol2 "&lol;&lol;">]>""" +
        """<SigmaProject sigmaFormatVersion="1" sigmaVersion="x"><cells/></SigmaProject>"""
      XmlCodecs.decodeXml(xxe) shouldBe a[Left[?, ?]]

  // ── SigmaProject companion convenience ───────────────────────────────────

  describe("SigmaProject.encodeXml / decodeXml"):

    it("SigmaProject.encodeXml produces a string containing <SigmaProject"):
      SigmaProject.encodeXml(emptyProject) should include("<SigmaProject")

    it("SigmaProject.decodeXml is symmetric with SigmaProject.encodeXml"):
      SigmaProject.decodeXml(SigmaProject.encodeXml(fullProject)) shouldBe Right(fullProject)

  // ── PrimitiveCM configParams codec (M25.3) ────────────────────────────────

  describe("XmlCodecs — PrimitiveCM configParams"):

    it("encodes configParams as a <configParams> child element"):
      val cm = PrimitiveCM(CmType.AI, Tag("TT-01"), "Temp", ConditionRef.AlwaysTrue,
        configParams = Map("Config_H" -> 80.0, "Config_HH" -> 95.0))
      val nodes = encodeCmNodes(cm)
      val child = (nodes.head \ "configParams" \ "param")
      child.length shouldBe 2

    it("emits <configParams> with name and value attributes sorted by name"):
      val cm = PrimitiveCM(CmType.AI, Tag("TT-01"), "Temp", ConditionRef.AlwaysTrue,
        configParams = Map("Config_HH" -> 95.0, "Config_H" -> 80.0))
      val nodes  = encodeCmNodes(cm)
      val params = (nodes.head \ "configParams" \ "param").map(p =>
        (p \ "@name").text -> (p \ "@value").text)
      params.map(_._1) shouldBe Vector("Config_H", "Config_HH")
      params.find(_._1 == "Config_H").get._2 shouldBe "80.0"

    it("omits <configParams> element when configParams is empty"):
      val cm    = PrimitiveCM(CmType.AI, Tag("TT-01"), "Temp", ConditionRef.AlwaysTrue)
      val nodes = encodeCmNodes(cm)
      (nodes.head \ "configParams").length shouldBe 0

    it("round-trips PrimitiveCM with configParams through XML encode/decode"):
      val cm = PrimitiveCM(CmType.AI, Tag("TT-01"), "Temp", ConditionRef.AlwaysTrue,
        configParams = Map("Config_H" -> 80.0, "Config_AlmOn" -> 0.0))
      val em      = EquipmentModule("EM-01", "r", Vector.empty, Vector(cm), Vector.empty)
      val project = emptyProject.copy(cells = Vector(ProcessCell("c", "r", Vector(
        ProcessUnit("u", "r", ConditionCatalog(Map.empty), Vector(em),
          Phases(PhaseModelKind.StateMachine, Vector.empty))
      ))))
      SigmaProject.decodeXml(SigmaProject.encodeXml(project)) shouldBe Right(project)

    it("decodes old XML without <configParams> as empty configParams map (backward compat)"):
      val xml = SigmaProject.encodeXml(
        emptyProject.copy(cells = Vector(ProcessCell("c", "r", Vector(
          ProcessUnit("u", "r", ConditionCatalog(Map.empty),
            Vector(EquipmentModule("EM-01", "r", Vector.empty,
              Vector(PrimitiveCM(CmType.AI, Tag("TT-01"), "Temp", ConditionRef.AlwaysTrue)), Vector.empty)),
            Phases(PhaseModelKind.StateMachine, Vector.empty))
        ))))
      )
      SigmaProject.decodeXml(xml).flatMap { p =>
        p.cells.head.units.head.equipmentModules.head.controlModules
          .collectFirst { case c: PrimitiveCM => c }
          .toRight("no cm")
      }.map(_.configParams) shouldBe Right(Map.empty)

  // ── Nested EM XML codec (M26.3) ───────────────────────────────────────────

  describe("XmlCodecs — nested EquipmentModule (M26.3)"):

    val nestedInner = EquipmentModule("pump01", "Lead Pump",
      parameters     = Vector(Parameter("RunHours", "h", 0.0, 1e6)),
      controlModules = Vector(PrimitiveCM(CmType.DO, Tag("M-01"), "Pump Motor")),
      states         = Vector(State("Running", Vector.empty))
    )
    val nestedOuter = EquipmentModule("arbiter", "Arbiter",
      states           = Vector(State("Lead1", Vector.empty)),
      equipmentModules = Vector(nestedInner)
    )
    def nestedProject = emptyProject.copy(cells = Vector(ProcessCell("c", "r", Vector(
      ProcessUnit("u", "r", ConditionCatalog(Map.empty), Vector(nestedOuter),
        Phases(PhaseModelKind.StateMachine, Vector.empty))
    ))))

    it("round-trips an EM with one inner EM"):
      SigmaProject.decodeXml(SigmaProject.encodeXml(nestedProject)) shouldBe Right(nestedProject)

    it("encodes inner EMs inside an <equipmentModules> child element"):
      val xml = SigmaProject.encodeXml(nestedProject)
      xml should include("<equipmentModules>")

    it("inner EM id and role are preserved through XML round-trip"):
      val decoded = SigmaProject.decodeXml(SigmaProject.encodeXml(nestedProject)).toOption.get
      val outer   = decoded.cells.head.units.head.equipmentModules.head
      outer.equipmentModules should have length 1
      outer.equipmentModules.head.id   shouldBe "pump01"
      outer.equipmentModules.head.role shouldBe "Lead Pump"

    it("inner EM parameters are preserved through XML round-trip"):
      val decoded = SigmaProject.decodeXml(SigmaProject.encodeXml(nestedProject)).toOption.get
      val inner   = decoded.cells.head.units.head.equipmentModules.head.equipmentModules.head
      inner.parameters should have length 1
      inner.parameters.head.name shouldBe "RunHours"

    it("omits <equipmentModules> element when there are no inner EMs"):
      val xml = SigmaProject.encodeXml(fullProject)
      xml should not include "<equipmentModules>"

    it("decodes old XML without <equipmentModules> as empty inner EMs (backward compat)"):
      val decoded = SigmaProject.decodeXml(SigmaProject.encodeXml(fullProject)).toOption.get
      decoded.cells.head.units.head.equipmentModules.foreach(
        em => em.equipmentModules shouldBe Vector.empty
      )

  // ── EmClass.innerEmSlots XML codec (M26.3) ────────────────────────────────

  describe("XmlCodecs — EmClass innerEmSlots (M26.3)"):

    def classProject(ec: EmClass) =
      emptyProject.copy(classes = ClassCatalog(emClasses = Map("ArbiterClass" -> ec)))

    it("round-trips an EmClass with inner EM slots"):
      val ec = EmClass("Arbiter", innerEmSlots = Vector(EmSlot("pump1", "PumpClass")))
      SigmaProject.decodeXml(SigmaProject.encodeXml(classProject(ec))) shouldBe Right(classProject(ec))

    it("omits <innerEmSlots> element when empty"):
      val ec  = EmClass("Arbiter")
      val xml = SigmaProject.encodeXml(classProject(ec))
      xml should not include "<innerEmSlots>"

    it("encodes inner slots inside an <innerEmSlots> child element"):
      val ec  = EmClass("Arbiter", innerEmSlots = Vector(EmSlot("pump1", "PumpClass")))
      val xml = SigmaProject.encodeXml(classProject(ec))
      xml should include("<innerEmSlots>")

  // ── EM-level class binding XML codec (M40.1) ──────────────────────────────

  describe("XmlCodecs — class-bound equipment modules (M40.1)"):

    /** A bound EM plus a bound inner one, so the recursive element is exercised. */
    val boundEm = EquipmentModule(
      id             = "SKID-01",
      role           = "Skid",
      classRef       = Some("SkidClass"),
      tagBindings    = Map("enable" -> "EN-01"),
      paramOverrides = Map("speed" -> 1500.0),
      innerBindings  = Vector(EmBinding("pump", "P-01", "Feed pump", Map("run" -> "PMP-01")))
    )

    def emProject(em: EquipmentModule) = emptyProject.copy(cells = Vector(
      ProcessCell("cell", "Cell", Vector(ProcessUnit("U-01", "Unit",
        ConditionCatalog(Map.empty), Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty))))
    ))

    it("round-trips a class-bound EM with its wiring and inner bindings"):
      SigmaProject.decodeXml(SigmaProject.encodeXml(emProject(boundEm))) shouldBe Right(emProject(boundEm))

    it("round-trips an EmBinding that carries inner bindings"):
      val nested = EmBinding("skid", "SKID-01", "Skid",
        innerBindings = Vector(EmBinding("pump", "P-01", "Feed pump")))
      val proj = emptyProject.copy(cells = Vector(
        ProcessCell("cell", "Cell", Vector(ProcessUnit("U-01", "Unit",
          ConditionCatalog(Map.empty), Vector.empty, Phases(PhaseModelKind.StateMachine, Vector.empty),
          classRef = Some("LineClass"), emBindings = Vector(nested))))
      ))
      SigmaProject.decodeXml(SigmaProject.encodeXml(proj)) shouldBe Right(proj)

    it("leaves a standalone EM's encoding as it was before M40"):
      val plain = EquipmentModule("EM-01", "Role", states = Vector(State("on", Vector.empty)))
      val xml   = SigmaProject.encodeXml(emProject(plain))
      xml should not include "classRef"
      xml should not include "<innerBindings>"

  // ── CellClass / ProcessCell.classRef XML codec (M27.3) ────────────────────

  describe("XmlCodecs — CellClass (M27.3)"):

    val standardLine = CellClass(unitSlots = Vector(UnitSlot("mixer", "MixTank")))

    def cellClassProject(cc: CellClass) =
      emptyProject.copy(classes = ClassCatalog(cellClasses = Map("StandardLine" -> cc)))

    it("round-trips a CellClass with unit slots"):
      SigmaProject.decodeXml(SigmaProject.encodeXml(cellClassProject(standardLine))) shouldBe
        Right(cellClassProject(standardLine))

    it("encodes unit slots inside a <unitSlots> child element"):
      val xml = SigmaProject.encodeXml(cellClassProject(standardLine))
      xml should include("<unitSlots>")
      xml should include("""slotName="mixer"""")
      xml should include("""unitClassName="MixTank"""")

    it("round-trips a ProcessCell.classRef"):
      val boundCell = ProcessCell("Line-1", "Line", Vector.empty, classRef = Some("StandardLine"))
      val proj      = SigmaProject(cells = Vector(boundCell),
        classes = ClassCatalog(cellClasses = Map("StandardLine" -> standardLine)))
      SigmaProject.decodeXml(SigmaProject.encodeXml(proj)) shouldBe Right(proj)

    it("omits the classRef attribute for a standalone cell"):
      val proj = SigmaProject(cells = Vector(ProcessCell("Line-1", "Line", Vector.empty)))
      val xml  = SigmaProject.encodeXml(proj)
      xml should not include "classRef"

    it("decodes old XML without a cell classRef attribute as None (backward compat)"):
      val proj    = SigmaProject(cells = Vector(ProcessCell("Line-1", "Line", Vector.empty)))
      val decoded = SigmaProject.decodeXml(SigmaProject.encodeXml(proj)).toOption.get
      decoded.cells.head.classRef shouldBe None

  // ── TransitionTarget.ToPhase codecs (M28.2) ───────────────────────────────

  describe("TransitionTarget.ToPhase codecs (M28.2)"):

    /** A project whose "fill" phase hands off to "drain" from its completing slot. */
    def handoffProject(target: TransitionTarget): SigmaProject =
      val em = EquipmentModule("EM-01", "Valve", states = Vector(State("closed", Vector.empty)))
      val slot = PhaseSlot.Machine(
        Vector(SubStatus("step1", Vector(DeviceStatus(EmRef("EM-01"), StateRef("closed"))))),
        Vector(Transition(ConditionRef("levelHigh"), target))
      )
      def ph(name: String, completing: PhaseSlot) = Phase(name,
        execute = PhaseSlot.Flat(), aborting = PhaseSlot.Flat(), resetting = PhaseSlot.Flat(),
        starting = PhaseSlot.Flat(), completing = completing, holding = PhaseSlot.Flat(),
        held = PhaseSlot.Flat())
      val cat = ConditionCatalog(Map("levelHigh" -> Condition.Status(Tag("LT-01"))), Vector("levelHigh"))
      SigmaProject(cells = Vector(ProcessCell("c1", "Cell", Vector(
        ProcessUnit("U-01", "Tank", cat, Vector(em),
          Phases(PhaseModelKind.StateMachine, Vector(
            ph("fill", slot), ph("drain", PhaseSlot.Flat())
          )))
      ))))

    def firstTarget(p: SigmaProject): TransitionTarget =
      p.cells.head.units.head.phases.phases.head.completing match
        case PhaseSlot.Machine(_, trans) => trans.head.target
        case other                       => fail(s"expected a Machine slot, got $other")

    it("round-trips ToPhase through JSON"):
      val proj = handoffProject(TransitionTarget.ToPhase("drain"))
      val decoded = SigmaProject.decode(SigmaProject.encode(proj)).toOption.get
      firstTarget(decoded) shouldBe TransitionTarget.ToPhase("drain")

    it("round-trips ToPhase through XML"):
      val proj = handoffProject(TransitionTarget.ToPhase("drain"))
      val decoded = SigmaProject.decodeXml(SigmaProject.encodeXml(proj)).toOption.get
      firstTarget(decoded) shouldBe TransitionTarget.ToPhase("drain")

    it("encodes ToPhase with a distinct JSON discriminator"):
      val json = ujson.read(SigmaProject.encode(handoffProject(TransitionTarget.ToPhase("drain"))))
      // Slots live under `slotsByState` since M42.2.
      val target = json("cells")(0)("units")(0)("phases")("phases")(0)("slotsByState")("completing")("transitions")(0)("target")
      target("$type").str shouldBe "phase"
      target("name").str shouldBe "drain"

    it("encodes ToPhase as a toPhase XML attribute"):
      val xml = SigmaProject.encodeXml(handoffProject(TransitionTarget.ToPhase("drain")))
      xml should include("""toPhase="drain"""")

    it("does not confuse ToPhase with ToSubStatus or ToOuterState in either format"):
      for target <- Seq(
        TransitionTarget.ToSubStatus("step1"),
        TransitionTarget.ToOuterState("aborting"),
        TransitionTarget.ToPhase("drain")
      ) do
        val proj = handoffProject(target)
        firstTarget(SigmaProject.decode(SigmaProject.encode(proj)).toOption.get) shouldBe target
        firstTarget(SigmaProject.decodeXml(SigmaProject.encodeXml(proj)).toOption.get) shouldBe target

  // ── SIGMA F_0004: a parameter's starting value ────────────────────────────────────

  describe("Parameter.initial (SIGMA F_0004)"):

    val withInitial = EquipmentModule("EM-09", "Dosing",
      parameters = Vector(Parameter("rate", "l/h", 0.0, 50.0, Some(12.5)), Parameter("trim", "%", 0.0, 10.0)))
    val proj = SigmaProject(cells = Vector(ProcessCell("C", "c", Vector(
      ProcessUnit("U-09", "u", ConditionCatalog(Map.empty), Vector(withInitial),
        Phases(PhaseModelKind.StateMachine, Vector.empty))))))

    it("round-trips through XML, and writes the attribute only when authored"):
      val xml = SigmaProject.encodeXml(proj, indent = 2)
      xml should include("""initial="12.5"""")
      xml.linesIterator.find(_.contains("""name="trim"""")).getOrElse("") should not include "initial"
      SigmaProject.decodeXml(xml).map(_.cells.head.units.head.equipmentModules.head.parameters) shouldBe
        Right(withInitial.parameters)

    it("round-trips through JSON, and a parameter without one reads as None"):
      val back = SigmaProject.decode(SigmaProject.encode(proj))
      back.map(_.cells.head.units.head.equipmentModules.head.parameters) shouldBe Right(withInitial.parameters)
