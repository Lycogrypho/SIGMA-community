package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Covers the flat list of addressable signals the addressing screen edits
  * (M36b.1).
  *
  * The risk this guards is specific and has a history. Three separate bugs
  * (SIGMA §1.14, §1.15, §1.16) were the same omission — a consumer walking
  * `unit.equipmentModules` instead of the nested tree, or narrowing to
  * `PrimitiveCM` and dropping composite channels. A tag list that repeats it
  * would show fewer rows than `Validate.ioMap` demands, so a project could
  * report an unbound tag the screen offers no way to bind.
  */
class IoInventorySpec extends AnyFunSpec with Matchers:

  // An inner EM, a composite, and a condition-only tag — one fixture carrying
  // all three traps at once.
  private val level    = Tag("LT-01")
  private val heater   = Tag("HT-01")
  private val valveCmd = Tag("XV-01-cmd")
  private val valveFb  = Tag("XV-01-fb")
  private val innerTag = Tag("PT-02")
  private val condOnly = Tag("PS-99")

  private val inner = EquipmentModule(
    "pump01", "inner pump",
    controlModules = Vector(PrimitiveCM(CmType.AI, innerTag, "Inner pressure"))
  )

  private val outer = EquipmentModule(
    "arbiter", "feed arbiter",
    controlModules = Vector(
      PrimitiveCM(CmType.AI, level, "Level"),
      PrimitiveCM(CmType.DO, heater, "Heater"),
      CM_V2S(valveCmd, valveFb, "Inlet valve")
    ),
    equipmentModules = Vector(inner)
  )

  private val unit = ProcessUnit(
    "U-01", "Mix tank",
    ConditionCatalog(Map("guard" -> Condition.Status(condOnly))),
    Vector(outer),
    Phases(PhaseModelKind.StateMachine, Vector.empty)
  )

  private val cells = Vector(ProcessCell("cell1", "Primary", Vector(unit)))

  private def tagList = IoInventory.signals(cells).map(_.tag.value)

  describe("IoInventory.signals"):

    it("lists a primitive control module's tag"):
      tagList should contain allOf (level.value, heater.value)

    // SIGMA §1.15's omission. A composite has no tag of its own — it is addressed by
    // its two channels, and both need an address.
    it("lists both channels of a composite, not the module"):
      tagList should contain allOf (valveCmd.value, valveFb.value)

    // SIGMA §1.16's omission, and the one a two-level walk misses.
    it("descends into inner equipment modules"):
      tagList should contain(innerTag.value)

    // `Validate.ioMap` demands an address for these too, so the screen has to
    // offer a row for them or the resulting error is unfixable from the UI.
    it("includes a tag that appears only in a condition"):
      tagList should contain(condOnly.value)

    it("is exactly what Validate considers addressable"):
      // The property that matters: one definition. If these ever disagree, a
      // project can be invalid in a way the addressing screen cannot show.
      val unbound = Validate
        .ioMap(cells, IoMaps())
        .left.getOrElse(Nil)
        .collect { case ValidationError.UnboundTag(t, _) => t }
      unbound.toSet shouldBe tagList.toSet

    it("says where each signal lives, and what kind it is"):
      val byTag = IoInventory.signals(cells).map(s => s.tag.value -> s).toMap
      byTag(level.value).kind      shouldBe "AI"
      byTag(level.value).path      should include("arbiter")
      byTag(innerTag.value).path   should include("arbiter/pump01")
      byTag(condOnly.value).kind   shouldBe IoInventory.ConditionKind

    // A composite's channels behave as primitives of a known type, and that is
    // what the address grammar grades — so the row must say DO/DI, not CM_V2S.
    it("types a composite channel by the primitive it behaves as, naming the role"):
      val byTag = IoInventory.signals(cells).map(s => s.tag.value -> s).toMap
      byTag(valveCmd.value).kind   shouldBe "DO"
      byTag(valveFb.value).kind    shouldBe "DI"
      byTag(valveCmd.value).origin should include("CM_V2S")
      byTag(valveCmd.value).origin should include("command")
      byTag(valveFb.value).origin  should include("feedback")

    it("is deterministic and free of duplicates"):
      val once = IoInventory.signals(cells)
      once shouldBe IoInventory.signals(cells)
      once.map(_.tag.value).distinct shouldBe once.map(_.tag.value)

    it("names the controller of each signal, its cell's when no controller is set"):
      IoInventory.signals(cells).map(_.controller).distinct shouldBe Vector("cell1")

  // SIGMA F_0143 — a tag names one point per controller.
  describe("IoInventory.signals across controllers"):

    def pressureUnit(id: String, conds: Map[String, Condition] = Map.empty) = ProcessUnit(
      id, "unit", ConditionCatalog(conds),
      Vector(EquipmentModule("em", "em", controlModules = Vector(PrimitiveCM(CmType.AI, innerTag, "Pressure")))),
      Phases(PhaseModelKind.StateMachine, Vector.empty)
    )

    it("lists a tag declared on two controllers once per controller"):
      val two = Vector(
        ProcessCell("A", "a", Vector(pressureUnit("U-1")), controller = Some("PLC1")),
        ProcessCell("B", "b", Vector(pressureUnit("U-2")), controller = Some("PLC2"))
      )
      IoInventory.signals(two).filter(_.tag == innerTag).map(_.controller) shouldBe Vector("PLC1", "PLC2")

    it("adds no row where a condition reads a tag another controller declares"):
      val reader = ProcessUnit("U-2", "reader", ConditionCatalog(Map("hi" -> Condition.Status(innerTag))),
        Vector.empty, Phases(PhaseModelKind.StateMachine, Vector.empty))
      val split = Vector(
        ProcessCell("A", "a", Vector(pressureUnit("U-1")), controller = Some("PLC1")),
        ProcessCell("B", "b", Vector(reader), controller = Some("PLC2"))
      )
      IoInventory.signals(split).filter(_.tag == innerTag).map(_.controller) shouldBe Vector("PLC1")

    it("addresses a condition-only tag on each controller reading it"):
      def reader(id: String) = ProcessUnit(id, "reader", ConditionCatalog(Map("hi" -> Condition.Status(condOnly))),
        Vector.empty, Phases(PhaseModelKind.StateMachine, Vector.empty))
      val split = Vector(
        ProcessCell("A", "a", Vector(reader("U-1")), controller = Some("PLC1")),
        ProcessCell("B", "b", Vector(reader("U-2")), controller = Some("PLC2"))
      )
      IoInventory.signals(split).filter(_.tag == condOnly).map(_.controller) shouldBe Vector("PLC1", "PLC2")

  describe("AddressGrammar.pattern"):

    // The whole risk of sending a regex to the browser: the string the frontend
    // applies and the predicate the server enforces must be one definition.
    it("accepts exactly what isValid accepts, for every brand"):
      val samples = Seq(
        "%IX0.0", "%IW100", "%QX1.2", "%MD4", "I0.0", "%DB1.DBX0.0", "%DB1.DBW2",
        "Local:1:I.Data[0]", "Rack1:2:O.Ch0Data", "nonsense", "", "%ZZ9", "1:2:I"
      )
      for
        brand <- PlcBrand.values
        s     <- samples
      do
        val g = AddressGrammar.forBrand(brand)
        withClue(s"$brand / '$s': "):
          s.matches(g.pattern) shouldBe g.isValid(IOAddress(s))

    it("is anchored, so a partial match is not a valid address"):
      AddressGrammar.forBrand(PlcBrand.Iec61131).isValid(IOAddress("junk%IX0.0junk")) shouldBe false
