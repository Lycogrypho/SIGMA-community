package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

class MigrationSpec extends AnyFunSpec with Matchers:

  private val validJson =
    """{"sigmaFormatVersion":1,"sigmaVersion":"test","cells":[],"platform":null,"binding":null}"""

  /** A v6 project with one phase authoring three of its seven named slots. */
  private val v6WithPhase: String =
    """{"sigmaFormatVersion":6,"sigmaVersion":"t","cells":[{"name":"c","role":"","units":[
      |{"id":"u","role":"","conditions":{"byName":{},"order":[]},"equipmentModules":[],
      |"phases":{"kind":"StateMachine","phases":[{"name":"fill",
      |"execute":[{"device":{"id":"EM-01"},"status":{"name":"on"},"params":{}}],
      |"aborting":[{"device":{"id":"EM-01"},"status":{"name":"off"},"params":{}}],
      |"holding":[{"device":{"id":"EM-01"},"status":{"name":"hold"},"params":{}}],
      |"timers":[],"parameters":[]}]},
      |"classRef":null,"emBindings":[]}],"classRef":null}],
      |"platform":null,"ioMap":null}""".stripMargin.replaceAll("\n", "")

  private val validXml =
    """<SigmaProject sigmaFormatVersion="1" sigmaVersion="test"><cells/></SigmaProject>"""

  describe("Migration.migrateJson"):

    // The default target is CurrentFormatVersion (4 since M37.1), so the
    // no-argument call now runs the whole V1→V2→V3→V4 chain.
    it("migrateJson with no target migrates all the way to the current version"):
      Migration.migrateJson(validJson) shouldBe Right(
        validJson.replace("\"sigmaFormatVersion\":1", s"\"sigmaFormatVersion\":${SigmaProject.CurrentFormatVersion}")
                 .replace("\"binding\":", "\"ioMap\":"))

    it("V1→V1 explicit toVersion=1 is identity"):
      Migration.migrateJson(validJson, toVersion = 1) shouldBe Right(validJson)

    // V2 only *adds* a Condition variant, so the migration is a version stamp
    // and must leave the rest of the document byte-for-byte alone.
    it("V1→V2 rewrites only the version stamp"):
      Migration.migrateJson(validJson, toVersion = 2) shouldBe
        Right(validJson.replace("\"sigmaFormatVersion\":1", "\"sigmaFormatVersion\":2"))

    it("V2→V1 is refused rather than silently relabelled"):
      val v2 = validJson.replace("\"sigmaFormatVersion\":1", "\"sigmaFormatVersion\":2")
      Migration.migrateJson(v2, toVersion = 1) shouldBe
        Left(MigrateError.UnsupportedMigration(2, 1))

    // V3 renames one key and nothing else (M36.1). Asserted against the exact
    // expected document rather than by checking the key appears, so a migration
    // that also reformatted or dropped a field would fail here.
    it("V2→V3 renames `binding` to `ioMap` and changes nothing else"):
      val v2 = validJson.replace("\"sigmaFormatVersion\":1", "\"sigmaFormatVersion\":2")
      Migration.migrateJson(v2, toVersion = 3) shouldBe Right(
        v2.replace("\"sigmaFormatVersion\":2", "\"sigmaFormatVersion\":3")
          .replace("\"binding\":", "\"ioMap\":"))

    // The rename is anchored to the key, so a *tag* called "binding" — legal, and
    // exactly the kind of thing a plant names a signal — must survive untouched.
    it("V2→V3 rewrites the key, not a tag that happens to be called binding"):
      val v2 = """{"sigmaFormatVersion":2,"sigmaVersion":"t","cells":[],"platform":null,""" +
               """"binding":{"binding":"%IW0","other":"%IW1"}}"""
      Migration.migrateJson(v2, toVersion = 3) shouldBe Right(
        """{"sigmaFormatVersion":3,"sigmaVersion":"t","cells":[],"platform":null,""" +
        """"ioMap":{"binding":"%IW0","other":"%IW1"}}""")

    // A v3 document must still decode after migration — the point of migrating.
    it("a migrated document decodes, and keeps its addresses"):
      val v2 = """{"sigmaFormatVersion":2,"sigmaVersion":"t","cells":[],"platform":null,""" +
               """"binding":{"TT-01":"%IW0"}}"""
      val v3 = Migration.migrateJson(v2).toOption.getOrElse(fail("migration failed"))
      val decoded = SigmaProject.decode(v3).toOption.getOrElse(fail(s"decode failed: $v3"))
      decoded.sigmaFormatVersion shouldBe SigmaProject.CurrentFormatVersion
      decoded.ioMap.flatMap(_.entries.headOption).map(_._3.value) shouldBe Some("%IW0")

    // …and so must an unmigrated one: the decoder reads the old key too, so a v2
    // file that nobody has migrated still opens with its addresses intact.
    it("an unmigrated v2 document still decodes, addresses and all"):
      val v2 = """{"sigmaFormatVersion":2,"sigmaVersion":"t","cells":[],"platform":null,""" +
               """"binding":{"TT-01":"%IW0"}}"""
      val decoded = SigmaProject.decode(v2).toOption.getOrElse(fail("decode failed"))
      decoded.ioMap.flatMap(_.entries.headOption).map(_._3.value) shouldBe Some("%IW0")

    // ── V6→V7: the first step that rewrites content (M42.2) ──────────────────

    it("moves a phase's named slots into slotsByState"):
      val v7 = Migration.migrateJson(v6WithPhase, toVersion = 7).toOption.getOrElse(fail("migration failed"))
      val phase = ujson.read(v7)("cells")(0)("units")(0)("phases")("phases")(0)
      phase.obj.keySet should contain("slotsByState")
      phase.obj.keySet should not contain "execute"
      phase("slotsByState").obj.keySet shouldBe Set("execute", "aborting", "holding")

    it("produces a document that decodes, with the slots intact"):
      val v7 = Migration.migrateJson(v6WithPhase).toOption.getOrElse(fail("migration failed"))
      val p  = SigmaProject.decode(v7).toOption.getOrElse(fail(s"decode failed: $v7"))
      p.sigmaFormatVersion shouldBe SigmaProject.CurrentFormatVersion
      p.cells.head.units.head.phases.phases.head.slotsByState.keySet shouldBe
        Set("execute", "aborting", "holding")

    // Every other step is a textual edit that leaves the document otherwise
    // byte-identical; this one has to parse. It still behaves like the others
    // when there is nothing to move, which is what keeps a cell-less project
    // from being reformatted for no reason.
    it("leaves a document with no phases byte-identical apart from the stamp"):
      val v6 = validJson.replace("\"sigmaFormatVersion\":1", "\"sigmaFormatVersion\":6")
                        .replace("\"binding\":", "\"ioMap\":")
      Migration.migrateJson(v6, toVersion = 7) shouldBe
        Right(v6.replace("\"sigmaFormatVersion\":6", "\"sigmaFormatVersion\":7"))

    it("returns ParseError on malformed JSON"):
      val result = Migration.migrateJson("not json at all")
      result shouldBe a[Left[?, ?]]
      result.left.toOption.get shouldBe a[MigrateError.ParseError]

    it("returns ParseError when sigmaFormatVersion field is absent"):
      val result = Migration.migrateJson("""{"sigmaVersion":"test","cells":[]}""")
      result shouldBe Left(MigrateError.ParseError("missing sigmaFormatVersion field"))

  describe("Migration.migrateXml"):

    it("migrateXml with no target migrates all the way to the current version"):
      Migration.migrateXml(validXml) shouldBe Right(validXml.replace("sigmaFormatVersion=\"1\"", s"sigmaFormatVersion=\"${SigmaProject.CurrentFormatVersion}\""))

    it("V2→V3 renames the <binding> element to <ioMap>"):
      val v2 = """<SigmaProject sigmaFormatVersion="2" sigmaVersion="t"><cells/>""" +
               """<binding><entry tag="TT-01" address="%IW0"/></binding></SigmaProject>"""
      Migration.migrateXml(v2, toVersion = 3) shouldBe Right(
        """<SigmaProject sigmaFormatVersion="3" sigmaVersion="t"><cells/>""" +
        """<ioMap><entry tag="TT-01" address="%IW0"/></ioMap></SigmaProject>""")

    it("V1→V1 explicit toVersion=1 is identity"):
      Migration.migrateXml(validXml, toVersion = 1) shouldBe Right(validXml)

    it("V1→V2 rewrites only the version stamp"):
      Migration.migrateXml(validXml, toVersion = 2) shouldBe
        Right(validXml.replace("sigmaFormatVersion=\"1\"", "sigmaFormatVersion=\"2\""))

    it("returns ParseError on malformed XML"):
      val result = Migration.migrateXml("not xml at all")
      result shouldBe a[Left[?, ?]]
      result.left.toOption.get shouldBe a[MigrateError.ParseError]

    it("returns ParseError when sigmaFormatVersion attribute is absent"):
      val result = Migration.migrateXml("""<SigmaProject sigmaVersion="test"><cells/></SigmaProject>""")
      result shouldBe Left(MigrateError.ParseError("missing sigmaFormatVersion attribute"))

  // F_0011 — version 0 matched no step and called itself until the stack ended, which no `Left`
  // and no `catch Exception` reported.
  describe("Migration — a version no build ever wrote"):

    val current = SigmaProject.CurrentFormatVersion
    val unknown = Seq(0, -1, Int.MinValue, current + 1)
    def json(v: Int) = validJson.replace("\"sigmaFormatVersion\":1", s"\"sigmaFormatVersion\":$v")
    def xml(v: Int)  = validXml.replace("sigmaFormatVersion=\"1\"", s"sigmaFormatVersion=\"$v\"")

    it("is refused in both formats"):
      unknown.foreach { v =>
        Migration.migrateJson(json(v)) shouldBe Left(MigrateError.UnsupportedMigration(v, current))
        Migration.migrateXml(xml(v)) shouldBe Left(MigrateError.UnsupportedMigration(v, current))
      }

    it("is refused as a target"):
      unknown.foreach { v =>
        Migration.migrateJson(validJson, toVersion = v) shouldBe Left(MigrateError.UnsupportedMigration(1, v))
        Migration.migrateXml(validXml, toVersion = v) shouldBe Left(MigrateError.UnsupportedMigration(1, v))
      }

    it("is reported by readAnyVersion, naming it"):
      unknown.foreach { v =>
        SigmaProject.readAnyVersion(json(v), xml = false).left.getOrElse("read") should include(s"version $v ")
        SigmaProject.readAnyVersion(xml(v), xml = true).left.getOrElse("read") should include(s"version $v ")
      }

  describe("Migration.migrateXml — XXE hardening"):

    it("rejects XML with an inline DOCTYPE entity declaration"):
      val xxe =
        """<?xml version="1.0"?>""" +
        """<!DOCTYPE foo [<!ENTITY xxe "evil">]>""" +
        """<SigmaProject sigmaFormatVersion="1" sigmaVersion="x"><cells/></SigmaProject>"""
      val result = Migration.migrateXml(xxe)
      result shouldBe a[Left[?, ?]]
      result.left.toOption.get shouldBe a[MigrateError.ParseError]

    it("rejects XML with a SYSTEM entity (classic XXE)"):
      val xxe =
        """<?xml version="1.0"?>""" +
        """<!DOCTYPE foo [<!ENTITY f SYSTEM "file:///etc/passwd">]>""" +
        """<SigmaProject sigmaFormatVersion="1" sigmaVersion="x"><cells/></SigmaProject>"""
      val result = Migration.migrateXml(xxe)
      result shouldBe a[Left[?, ?]]
      result.left.toOption.get shouldBe a[MigrateError.ParseError]

  describe("MigrateError"):

    it("UnsupportedMigration.message is non-empty"):
      MigrateError.UnsupportedMigration(1, 2).message should not be empty

    it("UnsupportedMigration.message mentions both version numbers"):
      val msg = MigrateError.UnsupportedMigration(1, 2).message
      msg should include("1")
      msg should include("2")

    it("ParseError.message equals the supplied string"):
      MigrateError.ParseError("bad input").message shouldBe "bad input"

    it("same-version migration works for any hypothetical equal versions"):
      val json = """{"sigmaFormatVersion":3,"sigmaVersion":"future","cells":[]}"""
      Migration.migrateJson(json, toVersion = 3) shouldBe Right(json)

  // ── V9→V10: a class's condition tags become slot references (SIGMA §1.25d) ────────

  /** A v9 project as `promoteToClass` used to write one: the EM class declares slot
    * tag `LT-01`, and the unit class's condition names the same tag *literally* —
    * which `Flatten` passes through, so every instance reads `LT-01`. */
  private val v9Promoted: String =
    """{"sigmaFormatVersion":9,"sigmaVersion":"t","cells":[],"classes":{
      |"emClasses":{"Tank_EM-01":{"defaultRole":"Inlet","parameters":[],
      |"controlModules":[{"cmType":"AI","slotTag":"LT-01","description":"","interlock":"__always_true__"}],
      |"states":[],"innerEmSlots":[]}},
      |"unitClasses":{"Tank":{"emSlots":[{"slotName":"EM-01","emClassName":"Tank_EM-01"}],
      |"conditions":{"byName":{"high":{"$type":"Status","tag":"LT-01"},
      |"both":{"$type":"And","left":{"$type":"Status","tag":"LT-01"},
      |"right":{"$type":"Status","tag":"XX-99"}}},"order":["high","both"]},
      |"phases":{"kind":"StateMachine","phases":[]}}},
      |"cellClasses":{}}}""".stripMargin

  describe("Migration V9→V10 (SIGMA §1.25d)"):

    it("rewrites a class condition tag that names one of the class's slot tags"):
      val out = Migration.migrateJson(v9Promoted, toVersion = 10).fold(e => fail(e.message), identity)
      val uc  = ujson.read(out)("classes")("unitClasses")("Tank")
      uc("conditions")("byName")("high")("tag").str shouldBe "$LT-01"

    it("recurses through the boolean combinators"):
      val out  = Migration.migrateJson(v9Promoted, toVersion = 10).fold(e => fail(e.message), identity)
      val both = ujson.read(out)("classes")("unitClasses")("Tank")("conditions")("byName")("both")
      both("left")("tag").str shouldBe "$LT-01"

    it("leaves a tag the class declares no slot for exactly as it was"):
      val out  = Migration.migrateJson(v9Promoted, toVersion = 10).fold(e => fail(e.message), identity)
      val both = ujson.read(out)("classes")("unitClasses")("Tank")("conditions")("byName")("both")
      both("right")("tag").str shouldBe "XX-99"

    it("is idempotent: a tag already in slot form is not prefixed twice"):
      val once  = Migration.migrateJson(v9Promoted, toVersion = 10).fold(e => fail(e.message), identity)
      val again = Migration.migrateJson(once.replace("\"sigmaFormatVersion\": 10", "\"sigmaFormatVersion\": 9"),
        toVersion = 10).fold(e => fail(e.message), identity)
      ujson.read(again)("classes")("unitClasses")("Tank")("conditions")("byName")("high")("tag").str shouldBe "$LT-01"

    it("stamps the new version"):
      val out = Migration.migrateJson(v9Promoted, toVersion = 10).fold(e => fail(e.message), identity)
      ujson.read(out)("sigmaFormatVersion").num.toInt shouldBe 10

    it("leaves a project with no classes untouched but for the stamp"):
      val plain = """{"sigmaFormatVersion":9,"sigmaVersion":"t","cells":[]}"""
      Migration.migrateJson(plain, toVersion = 10) shouldBe
        Right("""{"sigmaFormatVersion":10,"sigmaVersion":"t","cells":[]}""")

    it("rewrites the XML form too"):
      val xml =
        """<sigmaProject sigmaFormatVersion="9" sigmaVersion="t"><cells/><classes>
          |<emClasses><emClass name="Tank_EM-01" defaultRole="Inlet"><parameters/>
          |<controlModules><cmShape type="AI" slotTag="LT-01" description="" interlock="__always_true__"/></controlModules>
          |<states/></emClass></emClasses>
          |<unitClasses><unitClass name="Tank"><emSlots><emSlot slotName="EM-01" emClassName="Tank_EM-01"/></emSlots>
          |<conditions><condition name="high" type="Status" tag="LT-01"/></conditions>
          |<phases kind="StateMachine"/></unitClass></unitClasses></classes></sigmaProject>""".stripMargin
      val out = Migration.migrateXml(xml, toVersion = 10).fold(e => fail(e.message), identity)
      out should include("""tag="$LT-01"""")
      out should include("""sigmaFormatVersion="10"""")

  // ── V10→V11: a bare EM parameter in a condition becomes `emId.x` (SIGMA F_0004) ────

  /** A v10 project in the shape real files have (`SimpleTank2.json`): conditions reading
    * bare EM parameters, one owned by exactly one EM, one declared by two, one already
    * qualified; and a unit class whose condition reads its slot's class parameter. */
  private val v10: String =
    """{"sigmaFormatVersion":10,"sigmaVersion":"t","cells":[{"name":"C","role":"c","units":[{
      |"id":"U-01","role":"u",
      |"conditions":{"byName":{
      |"low":{"$type":"BelowThreshold","tag":"LT-01","threshold":{"$type":"Param","ref":{"name":"Min level"}}},
      |"amb":{"$type":"And","left":{"$type":"OverThreshold","tag":"TT-01","threshold":{"$type":"Param","ref":{"name":"limit"}}},
      |"right":{"$type":"OverThreshold","tag":"TT-02","threshold":{"$type":"Param","ref":{"name":"EM-02.speed"}}}}},
      |"order":["low","amb"]},
      |"equipmentModules":[
      |{"id":"EM-01","role":"tank","parameters":[{"name":"Min level","unit":"%","min":0,"max":100},{"name":"limit","unit":"C","min":0,"max":90}]},
      |{"id":"EM-02","role":"pump","parameters":[{"name":"limit","unit":"C","min":0,"max":90},{"name":"speed","unit":"rpm","min":0,"max":3000}]}],
      |"phases":{"kind":"StateMachine","phases":[]}}]}],
      |"classes":{"emClasses":{"Mixer":{"defaultRole":"m","parameters":[{"name":"rate","unit":"%","min":0,"max":100}],
      |"controlModules":[],"states":[],"innerEmSlots":[]}},
      |"unitClasses":{"Line":{"emSlots":[{"slotName":"mix","emClassName":"Mixer"}],
      |"conditions":{"byName":{"fast":{"$type":"OverThreshold","tag":"$ST","threshold":{"$type":"Param","ref":{"name":"rate"}}}},"order":["fast"]},
      |"phases":{"kind":"StateMachine","phases":[]}}},"cellClasses":{}}}""".stripMargin

  private def migrated10: ujson.Value =
    ujson.read(Migration.migrateJson(v10, toVersion = 11).fold(e => fail(e.message), identity))
  private def unitCond(name: String) = migrated10("cells")(0)("units")(0)("conditions")("byName")(name)

  describe("Migration V10→V11 (SIGMA F_0004)"):

    it("qualifies a bare name exactly one top-level EM declares — what v10's validator meant"):
      unitCond("low")("threshold")("ref")("name").str shouldBe "EM-01.Min level"

    it("leaves a name two EMs declare bare, for the validator to name, rather than guessing"):
      unitCond("amb")("left")("threshold")("ref")("name").str shouldBe "limit"

    it("leaves a name already qualified alone"):
      unitCond("amb")("right")("threshold")("ref")("name").str shouldBe "EM-02.speed"

    it("qualifies a unit class's condition by slot name, reading the slot's EM class"):
      migrated10("classes")("unitClasses")("Line")("conditions")("byName")("fast")("threshold")("ref")("name").str shouldBe
        "mix.rate"

    it("stamps 11, and leaves a project with nothing to qualify byte-identical but for the stamp"):
      migrated10("sigmaFormatVersion").num.toInt shouldBe 11
      val plain = """{"sigmaFormatVersion":10,"sigmaVersion":"t","cells":[]}"""
      Migration.migrateJson(plain, toVersion = 11) shouldBe
        Right("""{"sigmaFormatVersion":11,"sigmaVersion":"t","cells":[]}""")

    it("rewrites the XML form too, named and anonymous conditions alike"):
      val xml =
        """<sigmaProject sigmaFormatVersion="10" sigmaVersion="t"><cells><cell name="C" role="c"><units>
          |<unit id="U-01" role="u"><conditions>
          |<condition name="low" type="BelowThreshold" tag="LT-01" thresholdKind="param" thresholdParam="Min level"/>
          |<condition name="both" type="And"><cond type="OverThreshold" tag="TT-01" thresholdKind="param" thresholdParam="Min level"/>
          |<cond type="Status" tag="XS-01"/></condition></conditions>
          |<equipment><em id="EM-01" role="tank"><parameters><parameter name="Min level" unit="%" min="0" max="100"/></parameters>
          |<controlModules/><states/></em></equipment><phases kind="StateMachine"/></unit></units></cell></cells></sigmaProject>""".stripMargin
      val out = Migration.migrateXml(xml, toVersion = 11).fold(e => fail(e.message), identity)
      out should include("""thresholdParam="EM-01.Min level"""")
      out should not include """thresholdParam="Min level""""
      out should include("""sigmaFormatVersion="11"""")

    // The migrated document must decode and validate: the step exists for that.
    it("produces a document that decodes, the qualified condition intact"):
      val out = Migration.migrateJson(v10, toVersion = 11).fold(e => fail(e.message), identity)
      SigmaProject.decode(out).map(_.cells.head.units.head.conditions.byName("low")) shouldBe Right(
        _root_.it.grypho.scala.sigma.core.behavior.Condition.BelowThreshold(
          _root_.it.grypho.scala.sigma.core.behavior.Tag("LT-01"),
          _root_.it.grypho.scala.sigma.core.behavior.Threshold.Param(
            _root_.it.grypho.scala.sigma.core.behavior.ParamRef("EM-01.Min level"))))

  describe("Migration V17→V18 (SIGMA F_0074)"):
    it("is a stamp: a state's children are additive, and a phase naming an inner EM is validation's"):
      val v17 = """{"sigmaFormatVersion":17,"sigmaVersion":"t","cells":[]}"""
      Migration.migrateJson(v17, toVersion = 18) shouldBe Right(v17.replace(":17,", ":18,"))

  describe("a state's children (SIGMA F_0074)"):
    import _root_.it.grypho.scala.sigma.core.behavior.*
    val inner = EquipmentModule("heater", "h", states = Vector(State("heating", Vector.empty)))
    val em    = EquipmentModule("EM-01", "t", parameters = Vector(Parameter("Setpoint", "C", 0.0, 90.0)),
      states = Vector(State("run", Vector.empty,
        Vector(DeviceStatus(EmRef("heater"), StateRef("heating"), Map("Setpoint" -> "Temp"))))),
      equipmentModules = Vector(inner))
    val project = SigmaProject(cells = Vector(ProcessCell("A", "a", Vector(ProcessUnit("U-01", "u",
      ConditionCatalog(Map.empty), Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty))))))

    it("round-trips through JSON and XML, the wiring included"):
      SigmaProject.decode(SigmaProject.encode(project)) shouldBe Right(project)
      SigmaProject.decodeXml(SigmaProject.encodeXml(project)) shouldBe Right(project)
      SigmaProject.encodeXml(project) should include("""<child em="heater" state="heating">""")

    it("writes nothing for a state with no child, as before"):
      val plain = project.copy(cells = project.cells.map(c => c.copy(units = c.units.map(u =>
        u.copy(equipmentModules = u.equipmentModules.map(e => e.copy(states = e.states.map(_.copy(children = Vector.empty)))))))))
      SigmaProject.encode(plain) should not include "children"
      SigmaProject.encodeXml(plain) should not include "<child "

  describe("Migration V16→V17 (SIGMA F_0063)"):
    it("is a stamp, and the result decodes with no device interface"):
      val v16 = """{"sigmaFormatVersion":16,"sigmaVersion":"t","cells":[]}"""
      val out = Migration.migrateJson(v16, toVersion = 17).fold(e => fail(e.message), identity)
      out shouldBe v16.replace(":16,", ":17,")
      SigmaProject.decode(out).map(_.deviceInterfaces) shouldBe Right(Vector.empty)

  describe("Migration V15→V16 (SIGMA F_0062)"):
    it("is a stamp"):
      val v15 = """{"sigmaFormatVersion":15,"sigmaVersion":"t","cells":[]}"""
      Migration.migrateJson(v15, toVersion = 16) shouldBe Right(v15.replace(":15,", ":16,"))

  describe("Migration V14→V15 (SIGMA F_0061)"):
    it("is a stamp, and a v14 interface reads as initiated by its consumer, the high word first"):
      val v14 = """{"sigmaFormatVersion":14,"sigmaVersion":"t","cells":[],"interfaces":[{"name":"T","producer":"A","consumers":["B"]}]}"""
      val out = Migration.migrateJson(v14, toVersion = 15).fold(e => fail(e.message), identity)
      out shouldBe v14.replace("\"sigmaFormatVersion\":14", "\"sigmaFormatVersion\":15")
      SigmaProject.decode(out).map(_.interfaces.map(i => (i.initiator, i.wordOrder))) shouldBe Right(Vector(
        (_root_.it.grypho.scala.sigma.core.behavior.Initiator.Consumer,
         _root_.it.grypho.scala.sigma.core.behavior.WordOrder.HighFirst)))

  // ── V13→V14: interfaces are additive (SIGMA F_0056) ─────────────────────────────────────

  describe("Migration V13→V14 (SIGMA F_0056)"):
    it("is a stamp, and the result decodes with no interface"):
      val v13 = """{"sigmaFormatVersion":13,"sigmaVersion":"t","cells":[],"controllers":[{"name":"PLC-1"}]}"""
      val out = Migration.migrateJson(v13, toVersion = 14).fold(e => fail(e.message), identity)
      out shouldBe v13.replace("\"sigmaFormatVersion\":13", "\"sigmaFormatVersion\":14")
      SigmaProject.decode(out).map(p => (p.interfaces, p.controllers.map(_.id))) shouldBe Right((Vector.empty, Vector(None)))

  // ── V11→V12: a scenario's unit and phase become its one start (SIGMA F_0047) ────────

  private val v11: String =
    """{"sigmaFormatVersion":11,"sigmaVersion":"t","cells":[],
      |"scenarios":[{"name":"s1","cell":"C","unit":"U-01","phase":"fill","ticks":3,
      |"injections":[],"expectations":[{"tick":1,"outerState":"Execute"}]}]}""".stripMargin

  describe("Migration V11→V12 (SIGMA F_0047)"):

    it("turns a scenario's unit and phase into its one start, and stamps 12"):
      val out = ujson.read(Migration.migrateJson(v11, toVersion = 12).fold(e => fail(e.message), identity))
      val sc  = out("scenarios")(0)
      sc.obj.contains("unit") shouldBe false
      sc.obj.contains("phase") shouldBe false
      sc("starts") shouldBe ujson.Arr(ujson.Obj("unit" -> "U-01", "phase" -> "fill"))
      out("sigmaFormatVersion").num.toInt shouldBe 12

    it("leaves a project without scenarios byte-identical but for the stamp"):
      val plain = """{"sigmaFormatVersion":11,"sigmaVersion":"t","cells":[]}"""
      Migration.migrateJson(plain, toVersion = 12) shouldBe
        Right("""{"sigmaFormatVersion":12,"sigmaVersion":"t","cells":[]}""")

    // An expectation that names no unit means the only unit started: unchanged in meaning.
    it("decodes to a one-start scenario whose expectations mean that unit"):
      val out = Migration.migrateJson(v11, toVersion = 12).fold(e => fail(e.message), identity)
      val sc  = SigmaProject.decode(out).fold(e => fail(e.toString), _.scenarios.head)
      sc.starts shouldBe Vector(_root_.it.grypho.scala.sigma.core.behavior.ScenarioStart("U-01", "fill"))
      sc.expectations.map(sc.unitOf) shouldBe Vector(Some("U-01"))

    it("rewrites the XML form too"):
      val xml =
        """<sigmaProject sigmaFormatVersion="11" sigmaVersion="t"><cells/><scenarios>
          |<scenario name="s1" cell="C" unit="U-01" phase="fill" ticks="3"><expect tick="1" outerState="Execute"/></scenario>
          |</scenarios></sigmaProject>""".stripMargin
      val out = Migration.migrateXml(xml, toVersion = 12).fold(e => fail(e.message), identity)
      out should include("""<start unit="U-01" phase="fill"/>""")
      out should not include """unit="U-01" phase="fill" ticks"""
      out should include("""sigmaFormatVersion="12"""")
