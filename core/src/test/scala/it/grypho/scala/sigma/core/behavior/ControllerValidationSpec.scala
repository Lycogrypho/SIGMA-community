package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0048 — `Validate.controllers`: names, collisions, and a signal belonging to one
  * controller unless an interface brings it to another (SIGMA F_0056; SIGMA DesignNotes §5.51, §5.52). */
class ControllerValidationSpec extends AnyFunSpec with Matchers:

  private def em(tag: String) = EquipmentModule(s"EM-$tag", "em",
    controlModules = Vector(ControlModule(CmType.DI, Tag(tag), "sensor")))
  private def reading(tag: String) =
    ConditionCatalog(Map("seen" -> Condition.Status(Tag(tag))))
  private def unit(id: String, ems: Vector[EquipmentModule] = Vector.empty,
                   conds: ConditionCatalog = ConditionCatalog(Map.empty), controller: Option[String] = None) =
    ProcessUnit(id, id, conds, ems, Phases(PhaseModelKind.StateMachine, Vector.empty), controller = controller)

  private def messages(cells: Vector[ProcessCell], declared: String*): String =
    Validate.controllers(cells, declared.toVector).map(_.message).mkString("; ")

  it("accepts a project that declares no controller"):
    val cells = Vector(ProcessCell("A", "a", Vector(unit("U-01", Vector(em("LS-01")), reading("LS-01")))))
    Validate.controllers(cells, Vector.empty) shouldBe empty

  it("refuses a controller nobody declared, and one declared twice"):
    val cells = Vector(ProcessCell("A", "a", Vector(unit("U-01", controller = Some("PLC-9")))))
    val msg = messages(cells, "PLC-1", "PLC-1")
    msg should include("A/U-01: unknown controller 'PLC-9'")
    msg should include("controller 'PLC-1': declared twice")

  it("refuses two cells' units of one id, or one tag, on the same controller"):
    val cells = Vector(
      ProcessCell("A", "a", Vector(unit("U-01", Vector(em("LS-01")))), controller = Some("PLC-1")),
      ProcessCell("B", "b", Vector(unit("U-01", Vector(em("LS-01")))), controller = Some("PLC-1")))
    val msg = messages(cells, "PLC-1")
    msg should include("cells 'A', 'B' each have a unit 'U-01'")
    msg should include("cells 'A', 'B' each declare tag 'LS-01'")

  // SIGMA F_0119 — the SCADA exports write their alarm files in folders of these names, beside a
  // folder per controller.
  it("refuses a controller, or a cell standing for one, named like an alarm folder"):
    val cells = Vector(
      ProcessCell("Interfaces", "a", Vector(unit("U-01"))),
      ProcessCell("B", "b", Vector(unit("U-02")), controller = Some("alarms")))
    val msg = messages(cells, "alarms")
    msg should include("controller 'alarms': the name is reserved")
    msg should include("controller 'Interfaces': the name is reserved")

  // SIGMA F_0118 — the backends fold `-`, `.`, space and `/` to `_`, so two spellings are one
  // PackTags instance, one sequencer and one tag on the controller.
  it("refuses two cells' unit ids or tags that fold to one name on the same controller"):
    val cells = Vector(
      ProcessCell("A", "a", Vector(unit("TK-01", Vector(em("LS-01")))), controller = Some("PLC-1")),
      ProcessCell("B", "b", Vector(unit("TK_01", Vector(em("LS_01")))), controller = Some("PLC-1")))
    val msg = messages(cells, "PLC-1")
    msg should include("cells 'A', 'B' each have a unit 'TK_01' in the generated code ('TK-01', 'TK_01')")
    msg should include("cells 'A', 'B' each declare tag 'LS_01' in the generated code ('LS-01', 'LS_01')")

  // SIGMA F_0131 — and the PLC ignores case, so two spellings differing only in case are one name.
  it("refuses two cells' unit ids or tags that differ only in case on the same controller"):
    val cells = Vector(
      ProcessCell("A", "a", Vector(unit("TK_01", Vector(em("LS01")))), controller = Some("PLC-1")),
      ProcessCell("B", "b", Vector(unit("tk_01", Vector(em("ls01")))), controller = Some("PLC-1")))
    val msg = messages(cells, "PLC-1")
    msg should include("cells 'A', 'B' each have a unit 'TK_01' in the generated code ('TK_01', 'tk_01')")
    msg should include("cells 'A', 'B' each declare tag 'LS01' in the generated code ('LS01', 'ls01')")

  // SIGMA F_0140 — a cell's name scopes its units' runtime names and, with no controller, is its
  // controller; a controller's name is one identifier and one export folder.
  describe("names that are one name (SIGMA F_0140)"):
    it("refuses two cells of one name, even on an implicit controller"):
      val cells = Vector(
        ProcessCell("Line", "a", Vector(unit("U-01"))),
        ProcessCell("Line", "b", Vector(unit("U-01"))))
      messages(cells) should include("cell names: 'Line', 'Line' all generate the same name 'Line'")

    it("refuses two cell names that differ only in case, once"):
      val cells = Vector(
        ProcessCell("Line", "a", Vector(unit("U-01"))),
        ProcessCell("line", "b", Vector(unit("U-02"))))
      val errs = Validate.controllers(cells, Vector.empty).map(_.message)
      errs shouldBe List("cell names: 'Line', 'line' all generate the same name 'Line'")

    it("refuses two declared controllers that differ only in case"):
      val cells = Vector(
        ProcessCell("A", "a", Vector(unit("U-01")), controller = Some("PLC1")),
        ProcessCell("B", "b", Vector(unit("U-02")), controller = Some("plc1")))
      messages(cells, "PLC1", "plc1") should include(
        "controller 'PLC1': 'PLC1', 'plc1' are one name in the generated code and one export folder")

    it("refuses a cell standing for a controller whose name folds to a declared one"):
      val cells = Vector(
        ProcessCell("plc-1", "a", Vector(unit("U-01"))),
        ProcessCell("B", "b", Vector(unit("U-02")), controller = Some("PLC_1")))
      messages(cells, "PLC_1") should include(
        "controller 'PLC_1': 'PLC_1', 'plc-1' are one name in the generated code and one export folder")

    it("accepts a cell named like the controller it is assigned to"):
      val cells = Vector(ProcessCell("PLC1", "a", Vector(unit("U-01")), controller = Some("PLC1")))
      messages(cells, "PLC1") shouldBe empty

  // The decision: refused unless an interface brings it, never compiled to a name the
  // other PLC does not declare.
  private val split = Vector(ProcessCell("A", "a", Vector(
    unit("U-01", Vector(em("LS-01")), controller = Some("PLC-1")),
    unit("U-02", conds = reading("LS-01"), controller = Some("PLC-2")))))

  it("refuses logic reading a signal another controller owns"):
    messages(split, "PLC-1", "PLC-2") should include(
      "A/U-02: reads 'LS-01', which controller 'PLC-1' owns, not 'PLC-2'; add it to an interface " +
        "from 'PLC-1' to 'PLC-2'")

  describe("with interfaces (SIGMA F_0056)"):
    val decls = Vector("PLC-1" -> "PL1", "PLC-2" -> "PL2", "PLC-3" -> "PL3")
      .map((n, id) => ControllerDecl(n, Some(id), Some(PlcBrand.Siemens)))
    def level(consumer: String) =
      Interface("Level", "PLC-1", Vector(consumer), selections = Vector(MemberSelection.OfSignal(Tag("LS-01"))))

    it("accepts a read an interface brings to the reader"):
      Validate.controllers(split, decls, Vector(level("PLC-2"))) shouldBe empty

    it("still refuses it when the interface goes to another controller"):
      Validate.controllers(split, decls, Vector(level("PLC-3"))).map(_.message).mkString should include(
        "A/U-02: reads 'LS-01', which controller 'PLC-1' owns, not 'PLC-2'")

  it("accepts logic reading a signal its own controller owns, from another cell"):
    val cells = Vector(
      ProcessCell("A", "a", Vector(unit("U-01", Vector(em("LS-01")))), controller = Some("PLC-1")),
      ProcessCell("B", "b", Vector(unit("U-02", conds = reading("LS-01"))), controller = Some("PLC-1")))
    messages(cells, "PLC-1") shouldBe empty

  it("refuses an undeclared signal read on two controllers"):
    val cells = Vector(
      ProcessCell("A", "a", Vector(unit("U-01", conds = reading("TT-99")))),
      ProcessCell("B", "b", Vector(unit("U-02", conds = reading("TT-99")))))
    messages(cells) should include("B/U-02: reads 'TT-99', which no control module declares and controller 'A' " +
      "already reads; declare it in a control module of one of them")
