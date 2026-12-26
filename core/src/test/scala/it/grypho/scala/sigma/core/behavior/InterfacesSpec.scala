package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0056 — interfaces: what a selection expands to, the shared naming rule, and every
  * check on an interface and its ends (SIGMA DesignNotes §5.52). */
class InterfacesSpec extends AnyFunSpec with Matchers:

  import MemberSelection.*

  private def di(tag: String) = ControlModule(CmType.DI, Tag(tag), "sensor")
  private def ai(tag: String) = ControlModule(CmType.AI, Tag(tag), "transmitter")
  private def unit(id: String, ems: Vector[EquipmentModule], controller: String) =
    ProcessUnit(id, id, ConditionCatalog(Map.empty), ems, Phases(PhaseModelKind.StateMachine, Vector.empty),
      controller = Some(controller))

  private val inner = EquipmentModule("EM-IN", "inner", controlModules = Vector(di("LS-03")))
  private val tank  = EquipmentModule("EM-01", "tank",
    controlModules = Vector(di("LS-01"), ai("LT-01")), equipmentModules = Vector(inner))
  private val valve = EquipmentModule("EM-02", "valve",
    controlModules = Vector(CM_V2S(Tag("XV-01"), Tag("ZS-01"), "inlet")))
  private val pump  = EquipmentModule("EM-09", "pump", controlModules = Vector(di("LS-09")))
  private val cells = Vector(ProcessCell("A", "a", Vector(
    unit("U-01", Vector(tank, valve), "PLC-1"),
    unit("U-02", Vector(pump), "PLC-2"))))

  private val decls = Vector("PLC-1" -> "PL1", "PLC-2" -> "PL2", "PLC-3" -> "PL3")
    .map((n, id) => ControllerDecl(n, Some(id), Some(PlcBrand.Siemens)))
  private def iface(sel: MemberSelection*) =
    Interface("Tank", "PLC-1", Vector("PLC-2"), selections = sel.toVector)
  private def tagsOf(i: Interface) = Interfaces.members(i, cells).map(_.tag.value)
  private def problems(ds: Vector[ControllerDecl], is: Interface*): String =
    Interfaces.validate(cells, ds, is.toVector).map(_.message).mkString("; ")
  private def problems(is: Interface*): String = problems(decls, is*)

  describe("members"):

    it("expands a unit to every signal it owns, inner modules and both channels included"):
      tagsOf(iface(OfUnit("A", "U-01"))) shouldBe Vector("LS-01", "LT-01", "LS-03", "XV-01", "ZS-01")

    it("expands a module to its own signals and those beneath it"):
      tagsOf(iface(OfEm("A", "U-01", "EM-01"))) shouldBe Vector("LS-01", "LT-01", "LS-03")
      tagsOf(iface(OfEm("A", "U-01", "EM-01/EM-IN"))) shouldBe Vector("LS-03")

    it("keeps selection order and lists a signal once"):
      tagsOf(iface(OfSignal(Tag("ZS-01")), OfEm("A", "U-01", "EM-02"))) shouldBe Vector("ZS-01", "XV-01")

    it("resolves only the producer's own signals"):
      tagsOf(iface(OfSignal(Tag("LS-09")), OfUnit("A", "U-02"))) shouldBe empty

    it("tells an analog member from a digital one"):
      Interfaces.members(iface(OfEm("A", "U-01", "EM-01")), cells).map(Interfaces.isAnalog) shouldBe
        Vector(false, true, false)

  describe("names"):

    it("prefixes a received signal with its producer's ID"):
      Interfaces.receivedName("P1", "LS-01") shouldBe "P1_LS-01"

    it("names a block after its producer, its consumer and the interface"):
      Interfaces.blockName("P1", "P2", "Tank") shouldBe "P1_P2_Tank"

  // SIGMA F_0070 — how a backend types a tag no control module declares.
  describe("what conditions read"):
    it("types a tag a threshold compares as a number, one only read as a status as not"):
      val conds = ConditionCatalog(Map(
        "a" -> Condition.And(Condition.Status(Tag("XS-1")), Condition.OverThreshold(Tag("TT-1"), Threshold.Literal(1))),
        "b" -> Condition.Negate(Condition.Status(Tag("TT-1"))),
        "c" -> Condition.Status(Tag("EM-01.speed"))))
      IoInventory.conditionReads(unit("U", Vector.empty, "PLC-1").copy(conditions = conds)) shouldBe
        Map("XS-1" -> false, "TT-1" -> true)

  describe("the consumer's view"):

    val reads = ConditionCatalog(Map("full" -> Condition.And(Condition.Status(Tag("LS-01")), Condition.Status(Tag("LS-09")))))
    val withRead = cells.map(c => c.copy(units = c.units.map(u => if u.id == "U-02" then u.copy(conditions = reads) else u)))
    val ids = decls.flatMap(d => d.id.map(d.name -> _)).toMap

    it("reads a received signal under its received name, and its own signals as they are"):
      val view = Interfaces.consumerView(withRead, Vector(iface(OfSignal(Tag("LS-01")))), ids)
      view.head.units(1).conditions.byName("full") shouldBe
        Condition.And(Condition.Status(Tag("PL1_LS-01")), Condition.Status(Tag("LS-09")))

    it("leaves the producer's own conditions, and every cell when there is no interface, alone"):
      Interfaces.consumerView(withRead, Vector.empty, ids) shouldBe withRead
      Interfaces.consumerView(withRead, Vector(iface(OfSignal(Tag("LS-01")))), ids).head.units.head shouldBe
        withRead.head.units.head

  describe("validate"):

    it("accepts a well-formed interface"):
      problems(iface(OfUnit("A", "U-01"))) shouldBe empty

    it("refuses a malformed ID, and one two controllers share whatever its case"):
      val ds = Vector(ControllerDecl("PLC-1", Some("1X")), ControllerDecl("PLC-2", Some("Abc")),
        ControllerDecl("PLC-3", Some("ABC")))
      val msg = problems(ds)
      msg should include("controller 'PLC-1': ID '1X' must be 3 to 5 letters, digits or '_', starting with a letter")
      msg should include("controller 'PLC-3': ID 'ABC' is controller 'PLC-2''s already")

    it("refuses an end without an ID, since the blocks are named after it"):
      val ds = decls.map(d => if d.name == "PLC-2" then d.copy(id = None) else d)
      problems(ds, iface(OfUnit("A", "U-01"))) should include(
        "interface 'Tank': controller 'PLC-2' has no ID, which names the interface's blocks")

    it("refuses unknown, missing, repeated and self-consuming ends"):
      problems(iface(OfUnit("A", "U-01")).copy(consumers = Vector("PLC-9"))) should include(
        "interface 'Tank': unknown controller 'PLC-9'")
      problems(iface(OfUnit("A", "U-01")).copy(consumers = Vector.empty)) should include("has no consumer")
      problems(iface(OfUnit("A", "U-01")).copy(consumers = Vector("PLC-2", "PLC-2"))) should include(
        "lists consumer 'PLC-2' twice")
      problems(iface(OfUnit("A", "U-01")).copy(consumers = Vector("PLC-1"))) should include(
        "controller 'PLC-1' cannot consume what it produces")

    it("refuses a name that cannot become part of a block name, and a name used twice"):
      problems(iface(OfUnit("A", "U-01")).copy(name = "Tank 1")) should include(
        "interface 'Tank 1': its name must be letters, digits or '_', starting with a letter")
      problems(iface(OfUnit("A", "U-01")), iface(OfSignal(Tag("LS-01"))).copy(name = "TANK",
        consumers = Vector("PLC-3"))) should include("interface 'Tank': declared twice")

    // SIGMA F_0064 — every mechanism is generated now, each between controllers of its own brand.
    it("refuses a brand's native mechanism between controllers of another"):
      problems(iface(OfUnit("A", "U-01")).copy(protocol = Protocol.Msg)) should include(
        "interface 'Tank': 'PLC-1' would be the MSG server, and MSG runs between Logix controllers")
      problems(iface(OfUnit("A", "U-01")).copy(protocol = Protocol.TsendTrcv)) shouldBe empty
      problems(iface(OfUnit("A", "U-01")).copy(protocol = Protocol.ProducedConsumed)) should include(
        "produced/consumed runs between Logix controllers")

    it("refuses PUT/GET with an end that is not Siemens, or on no known platform"):
      val ds = decls.map(d => if d.name == "PLC-2" then d.copy(brand = Some(PlcBrand.Rockwell)) else d)
      problems(ds, iface(OfUnit("A", "U-01"))) should include(
        "'PLC-2' would be the PUT/GET client, and PUT/GET runs between Siemens controllers")
      val none = decls.map(d => if d.name == "PLC-1" then d.copy(brand = None) else d)
      problems(none, iface(OfUnit("A", "U-01"))) should include(
        "'PLC-1' is on no known platform, so its PUT/GET server cannot be generated")

    it("refuses PUT/GET initiated by the producer"):
      problems(iface(OfUnit("A", "U-01")).copy(initiator = Initiator.Producer)) should include(
        "PUT/GET is initiated by the consumer, which reads with GET")

    // SIGMA F_0061 — the capability table, each end in the role the initiator gives it.
    describe("over Modbus TCP and OPC UA (SIGMA F_0061)"):
      def brands(p: PlcBrand, c: PlcBrand) =
        decls.map(d => d.copy(brand = Some(if d.name == "PLC-1" then p else c)))
      val modbus = iface(OfUnit("A", "U-01")).copy(protocol = Protocol.ModbusTcp)
      val opcUa  = iface(OfUnit("A", "U-01")).copy(protocol = Protocol.OpcUa)

      it("accepts every pair of brands the table generates, either end initiating"):
        problems(brands(PlcBrand.Siemens, PlcBrand.Iec61131), modbus) shouldBe empty
        problems(brands(PlcBrand.Iec61131, PlcBrand.Siemens), modbus.copy(initiator = Initiator.Producer)) shouldBe empty
        problems(brands(PlcBrand.Iec61131, PlcBrand.Iec61131), opcUa) shouldBe empty
        problems(brands(PlcBrand.Rockwell, PlcBrand.Siemens), opcUa) shouldBe empty   // Logix serves
        problems(brands(PlcBrand.Siemens, PlcBrand.Rockwell), modbus) shouldBe empty  // Logix is master

      it("refuses a Logix Modbus slave and a Logix OPC UA client"):
        problems(brands(PlcBrand.Rockwell, PlcBrand.Siemens), modbus) should include(
          "'PLC-1' would be the Modbus TCP slave, and a Logix controller has no native Modbus TCP slave")
        problems(brands(PlcBrand.Siemens, PlcBrand.Rockwell), opcUa) should include(
          "'PLC-2' would be the OPC UA client")

      it("gives the initiator's side the client's role"):
        (modbus.roleOf("PLC-1"), modbus.roleOf("PLC-2")) shouldBe (Role.Server, Role.Client)
        val writing = modbus.copy(initiator = Initiator.Producer)
        (writing.roleOf("PLC-1"), writing.roleOf("PLC-2")) shouldBe (Role.Client, Role.Server)

    it("refuses a heartbeat under a second and a period that is not positive"):
      problems(iface(OfUnit("A", "U-01")).copy(heartbeatS = 0)) should include(
        "heartbeat of 0 s; it must be at least 1 s")
      problems(iface(OfUnit("A", "U-01")).copy(updatePeriodMs = 0)) should include(
        "update period of 0 ms; it must be positive")

    it("refuses an interface carrying nothing, and a selection naming nothing the producer owns"):
      problems(iface()) should include("interface 'Tank': carries no member")
      problems(iface(OfUnit("A", "U-01"), OfSignal(Tag("LS-09")))) should include(
        "signal 'LS-09' names nothing controller 'PLC-1' owns")

    it("refuses a signal one consumer receives through two interfaces"):
      problems(iface(OfUnit("A", "U-01")), iface(OfSignal(Tag("LS-01"))).copy(name = "Level")) should include(
        "interface 'Level': controller 'PLC-2' already receives 'LS-01' through interface 'Tank'")

    it("accepts one signal sent to two consumers through two interfaces"):
      problems(iface(OfUnit("A", "U-01")),
        iface(OfSignal(Tag("LS-01"))).copy(name = "Level", consumers = Vector("PLC-3"))) shouldBe empty

    it("refuses a received name colliding with one of the consumer's own signals"):
      val clash = Vector(ProcessCell("A", "a", Vector(
        unit("U-01", Vector(tank), "PLC-1"),
        unit("U-02", Vector(EquipmentModule("EM-09", "x", controlModules = Vector(di("PL1.LS-01")))), "PLC-2"))))
      Interfaces.validate(clash, decls, Vector(iface(OfSignal(Tag("LS-01"))))).map(_.message).mkString should include(
        "interface 'Tank': 'LS-01' arrives on controller 'PLC-2' as 'PL1_LS-01', which its signal 'PL1.LS-01' already names")

    // SIGMA F_0131 — the PLC ignores case, so a spelling differing only in case is the same name.
    it("refuses a received name colliding, but for case, with one of the consumer's own signals"):
      val clash = Vector(ProcessCell("A", "a", Vector(
        unit("U-01", Vector(tank), "PLC-1"),
        unit("U-02", Vector(EquipmentModule("EM-09", "x", controlModules = Vector(di("pl1.ls-01")))), "PLC-2"))))
      Interfaces.validate(clash, decls, Vector(iface(OfSignal(Tag("LS-01"))))).map(_.message).mkString should include(
        "interface 'Tank': 'LS-01' arrives on controller 'PLC-2' as 'PL1_LS-01', which its signal 'pl1.ls-01' already names")
