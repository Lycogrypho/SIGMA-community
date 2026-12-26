package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.persistence.{Controller, PlatformConfig, PlcConfig, SigmaProject}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** The addressing screen's server half: projection, mutations, CSV, import
  * (M36b.2, M36b.3, M36b.5, M36b.6).
  */
class IoMapApiSpec extends AnyFunSpec with Matchers:

  private val level  = Tag("LT-01")
  private val heater = Tag("HT-01")

  private def project(brand: Option[String] = Some("Siemens TIA")): SigmaProject =
    val em = EquipmentModule(
      "EM-01", "heater",
      controlModules = Vector(
        PrimitiveCM(CmType.AI, level, "Level"),
        PrimitiveCM(CmType.DO, heater, "Heater")
      )
    )
    SigmaProject(
      cells    = Vector(ProcessCell("cell1", "Primary", Vector(ProcessUnit(
        "U-01", "Mix tank", ConditionCatalog(Map.empty), Vector(em),
        Phases(PhaseModelKind.StateMachine, Vector.empty)
      )))),
      platform = brand.map(b => PlatformConfig(plc = Some(PlcConfig(b, ""))))
    )

  private def csv(rows: (String, String)*): Vector[IoImportRowNode] =
    rows.toVector.map((t, a) => IoImportRowNode(t, a))

  describe("ProjectDto.toIoMap"):

    it("lists every signal, unbound ones included"):
      val r = ProjectDto.toIoMap(project())
      r.rows.map(_.tag) should contain allOf (level.value, heater.value)
      r.rows.foreach(_.address shouldBe "")

    it("carries the grammar as a pattern the browser can apply"):
      val r = ProjectDto.toIoMap(project())
      r.pattern.isDefined  shouldBe true
      r.describe.isDefined shouldBe true
      "%IW100".matches(r.pattern.get) shouldBe true
      "nonsense".matches(r.pattern.get) shouldBe false

    // SIGMA §5.25: an unrecognised brand means "no opinion", and the screen must be
    // able to tell that from "everything is invalid".
    it("offers no pattern when the brand is unrecognised, rather than one that rejects everything"):
      val r = ProjectDto.toIoMap(project(Some("some in-house PLC")))
      r.pattern  shouldBe None
      r.describe shouldBe None
      r.rows     should not be empty

    it("offers no pattern when there is no platform at all"):
      ProjectDto.toIoMap(project(None)).pattern shouldBe None

  describe("ProjectMutations I/O addressing"):

    it("binds a tag, creating the IoMap on first write"):
      project().ioMap shouldBe None
      val p = ProjectMutations.setIoAddress(project(), level.value, "%IW100").getOrElse(fail())
      p.ioMap.flatMap(_.get("cell1", level)).map(_.value) shouldBe Some("%IW100")

    // The point of M36b.3's split: addressing is incremental, so binding one tag
    // must not fail because the others are still unbound.
    it("accepts a partially addressed project"):
      val p = ProjectMutations.setIoAddress(project(), level.value, "%IW100").getOrElse(fail())
      ProjectDto.toIoMap(p).rows.find(_.tag == heater.value).get.address shouldBe ""
      ProjectMutations.setIoAddress(p, heater.value, "%QX0.1") shouldBe a[Right[?, ?]]

    it("rejects an address the brand's grammar does not accept, naming the shape"):
      val err = ProjectMutations.setIoAddress(project(), level.value, "Local:1:I.Data[0]").left.getOrElse(fail())
      err should include("not a valid address")
      err should include("DB")           // the Siemens describe string

    it("rejects a tag that is not a signal in the project"):
      ProjectMutations.setIoAddress(project(), "NOPE-01", "%IW100")
        .left.getOrElse(fail()) should include("not a signal")

    it("clears an address, and the exemption with it"):
      val p = (for
        a <- ProjectMutations.setIoAddress(project(), level.value, "%IW100")
        b <- ProjectMutations.setIoUnchecked(a, level.value, true)
        c <- ProjectMutations.clearIoAddress(b, level.value)
      yield c).getOrElse(fail())
      p.ioMap.flatMap(_.get("cell1", level))     shouldBe None
      p.ioMap.exists(_.isUnchecked("cell1", level)) shouldBe false

    // M36.4's escape hatch, which had no UI until now.
    it("accepts a vendor address the grammar rejects once the tag is exempt"):
      val p = ProjectMutations.setIoUnchecked(project(), level.value, true).getOrElse(fail())
      ProjectMutations.setIoAddress(p, level.value, "whatever::the::vendor::wants") shouldBe a[Right[?, ?]]

  describe("IoCsv"):

    it("round-trips a rendered sheet"):
      val rows   = ProjectDto.toIoMap(project()).rows.map(_.copy(address = "%IW100"))
      val parsed = IoCsv.parse(IoCsv.render(rows)).getOrElse(fail())
      parsed.map(_.tag)     shouldBe rows.map(_.tag)
      parsed.map(_.address) shouldBe rows.map(_.address)

    it("exports unaddressed tags too, because the sheet is a work list"):
      IoCsv.render(ProjectDto.toIoMap(project()).rows).linesIterator.size shouldBe 3  // header + 2

    it("accepts a sheet with no header row"):
      IoCsv.parse(s"${level.value},%IW100,false").getOrElse(fail()).head.tag shouldBe level.value

    it("survives a value containing a comma"):
      val rows = Vector(IoRowNode("T,1", "p", "AI", "AI", "a,b"))
      IoCsv.parse(IoCsv.render(rows)).getOrElse(fail()).head shouldBe IoImportRowNode("T,1", "a,b", false)

    it("reports every malformed line at once, not just the first"):
      IoCsv.parse("a,%IW1,maybe\nb,%IW2,perhaps").left.getOrElse(fail()) should have size 2

    // SIGMA F_0192 — a hand-made sheet naming the controller in three fields, which reads as
    // tag,address,unchecked without a header.
    it("says how to name a controller when a headerless row's third field is no flag"):
      IoCsv.parse("PLC1,TT-01,%IW64").left.getOrElse(fail()) shouldBe List(
        "line 1: '%IW64' is not true or false; without a header, three fields read as tag,address,unchecked: " +
          "name the controller in a fourth field, controller,tag,address,unchecked, or start the sheet with that header")
      IoCsv.parse(s"${IoCsv.LegacyHeader}\nTT-01,%IW64,maybe").left.getOrElse(fail()) shouldBe List(
        "line 2: 'maybe' is not true or false")

  describe("IoImport"):

    it("classifies a new binding as set and mutates nothing"):
      val p  = project()
      val pv = IoImport.preview(p, csv(level.value -> "%IW100"))
      pv.rows.head.verdict shouldBe IoImportVerdict.Set
      pv.applicable        shouldBe 1
      p.ioMap              shouldBe None

    it("classifies a replacement as overwrite and shows what it replaces"):
      val p  = ProjectMutations.setIoAddress(project(), level.value, "%IW100").getOrElse(fail())
      val r  = IoImport.preview(p, csv(level.value -> "%IW200")).rows.head
      r.verdict shouldBe IoImportVerdict.Overwrite
      r.current shouldBe "%IW100"

    it("classifies an identical row as unchanged and does not count it"):
      val p  = ProjectMutations.setIoAddress(project(), level.value, "%IW100").getOrElse(fail())
      val pv = IoImport.preview(p, csv(level.value -> "%IW100"))
      pv.rows.head.verdict shouldBe IoImportVerdict.Unchanged
      pv.applicable        shouldBe 0

    // Never invent a tag: a row matching nothing is a mistake in the sheet, and
    // an entry for it would be an orphan address in the model.
    it("reports an unknown tag and skips it"):
      val pv = IoImport.preview(project(), csv("GHOST-01" -> "%IW100"))
      pv.rows.head.verdict shouldBe IoImportVerdict.UnknownTag
      pv.applicable        shouldBe 0

    it("reports a malformed address without rejecting the whole sheet"):
      val pv = IoImport.preview(project(), csv(level.value -> "!!!", heater.value -> "%QX0.1"))
      pv.rows.map(_.verdict) should contain theSameElementsAs
        Vector(IoImportVerdict.Malformed, IoImportVerdict.Set)
      pv.applicable shouldBe 1

    it("applies only the applicable rows"):
      val p = IoImport.apply(project(), csv(level.value -> "%IW100", "GHOST-01" -> "%IW1")).getOrElse(fail())
      p.ioMap.map(_.keys) shouldBe Some(Set("cell1" -> level.value))

    // All-or-nothing: a half-applied sheet is worse than a rejected one, since
    // the table cannot show which half arrived.
    it("applies nothing when a row fails on the way through"):
      val p       = project()
      val applied = IoImport.apply(p, Vector(
        IoImportRowNode(level.value, "%IW100"),
        IoImportRowNode(heater.value, "%QX0.1", unchecked = true)
      ))
      applied.map(_.ioMap.map(_.entries.size)) shouldBe Right(Some(2))

  // SIGMA F_0143 — a tag names one point per controller: `LT-01` on PLC1 and on PLC2 are two
  // transmitters, each addressed in its own PLC's notation.
  describe("a tag on two controllers"):

    def twoPlcs: SigmaProject =
      val one = project()
      def onPlc(cell: String, plc: String) = one.cells.head.copy(name = cell, controller = Some(plc))
      one.copy(
        cells       = Vector(onPlc("A", "PLC1"), onPlc("B", "PLC2")),
        platform    = None,
        controllers = Vector(
          Controller("PLC1", Some(PlcConfig("Siemens TIA", ""))),
          Controller("PLC2", Some(PlcConfig("Rockwell Studio 5000", "")))))

    it("lists one row per controller, each with its controller's grammar"):
      val r = ProjectDto.toIoMap(twoPlcs)
      r.rows.filter(_.tag == level.value).map(_.controller) shouldBe Vector("PLC1", "PLC2")
      r.controllers.map(_.name) shouldBe Vector("PLC1", "PLC2")
      r.controllers.map(_.pattern.isDefined) shouldBe Vector(true, true)
      r.controllers.map(_.pattern).distinct should have size 2

    it("refuses an address that names no controller, naming the candidates"):
      val err = ProjectMutations.setIoAddress(twoPlcs, level.value, "%IW100").left.getOrElse(fail())
      err should include("name the controller")
      err should include("PLC1")
      err should include("PLC2")

    it("addresses each controller in its own notation, and only that controller"):
      val p = (for
        a <- ProjectMutations.setIoAddress(twoPlcs, level.value, "%IW100", "PLC1")
        b <- ProjectMutations.setIoAddress(a, level.value, "Local:1:I.Data[0]", "PLC2")
      yield b).getOrElse(fail())
      p.ioMap.flatMap(_.get("PLC1", level)).map(_.value) shouldBe Some("%IW100")
      p.ioMap.flatMap(_.get("PLC2", level)).map(_.value) shouldBe Some("Local:1:I.Data[0]")
      ProjectMutations.setIoAddress(twoPlcs, level.value, "%IW100", "PLC2").left.getOrElse(fail()) should
        include("not a valid address")

    it("refuses a controller the tag is no signal of"):
      ProjectMutations.setIoAddress(twoPlcs, level.value, "%IW100", "PLC9").left.getOrElse(fail()) should
        include("not a signal of controller 'PLC9'")

    it("names an unknown tag as such, even with a controller named (SIGMA F_0191)"):
      ProjectMutations.setIoAddress(twoPlcs, "NOPE-01", "%IW100", "PLC1").left.getOrElse(fail()) shouldBe
        "'NOPE-01' is not a signal in this project"

    it("refuses to clear an address no controller holds, naming the controller when one is named (SIGMA F_0191)"):
      ProjectMutations.clearIoAddress(twoPlcs, level.value).left.getOrElse(fail()) shouldBe
        "'LT-01' has no address to clear"
      ProjectMutations.clearIoAddress(twoPlcs, level.value, "PLC1").left.getOrElse(fail()) shouldBe
        "'LT-01' has no address to clear on controller 'PLC1'"

    it("clears an address both controllers hold only on the one named (SIGMA F_0191)"):
      val both = (for
        a <- ProjectMutations.setIoAddress(twoPlcs, level.value, "%IW100", "PLC1")
        b <- ProjectMutations.setIoAddress(a, level.value, "Local:1:I.Data[0]", "PLC2")
      yield b).getOrElse(fail())
      ProjectMutations.clearIoAddress(both, level.value).left.getOrElse(fail()) shouldBe
        "'LT-01' has an address on controllers 'PLC1', 'PLC2': name the controller"
      val p = ProjectMutations.clearIoAddress(both, level.value, "PLC2").getOrElse(fail())
      p.ioMap.flatMap(_.get("PLC1", level)).map(_.value) shouldBe Some("%IW100")
      p.ioMap.flatMap(_.get("PLC2", level)) shouldBe None

    it("round-trips the controller column through the sheet"):
      val rows   = ProjectDto.toIoMap(twoPlcs).rows
      val parsed = IoCsv.parse(IoCsv.render(rows)).getOrElse(fail())
      parsed.map(r => (r.controller, r.tag)) shouldBe rows.map(r => (r.controller, r.tag))
      IoCsv.render(rows).linesIterator.next() shouldBe "controller,tag,address,unchecked"

    it("reads a sheet in the format before the column, resolving where the tag is on one controller"):
      val rows = IoCsv.parse("tag,address,unchecked\nLT-01,%IW100,false").getOrElse(fail())
      rows shouldBe Vector(IoImportRowNode("LT-01", "%IW100", false, ""))
      IoImport.preview(project(), rows).rows.map(r => (r.verdict, r.controller)) shouldBe
        Vector((IoImportVerdict.Set, "cell1"))

    it("imports each row to its own controller, and refuses an ambiguous row"):
      val sheet = IoCsv.parse("PLC1,LT-01,%IW100,false\nPLC2,LT-01,Local:1:I.Data[0],false").getOrElse(fail())
      val p     = IoImport.apply(twoPlcs, sheet).getOrElse(fail())
      p.ioMap.flatMap(_.get("PLC2", level)).map(_.value) shouldBe Some("Local:1:I.Data[0]")
      IoImport.preview(twoPlcs, Vector(IoImportRowNode("LT-01", "%IW100"))).rows.head.verdict shouldBe
        IoImportVerdict.Malformed
