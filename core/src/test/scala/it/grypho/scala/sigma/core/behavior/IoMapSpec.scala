package it.grypho.scala.sigma.core.behavior

import it.grypho.scala.sigma.core.behavior.dsl.{
  conditions, overThreshold, status, belowThreshold, clock, param,
  condRef, paramRef, cm, emRef, stateRef,
  controls, states, parameters, equipmentModule, parameter,
  ai, dOut, aOut,
  state, command,
  stateMachine, petriNet,
  execute as runStep, aborting, device, phase, phases,
  equipment, processUnit, processCell,
  ioMap, ioMaps, address
}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

class IoMapSpec extends AnyFunSpec with Matchers:

  // Minimal cell: one EM, three CMs, one condition that embeds a tag. It names no controller,
  // so it is its own, named after it: "cell".
  val tTag  = Tag("TT-01-01-01")
  val hTag  = Tag("HT-01-01-01")
  val ltTag = Tag("LT-01-03-01")

  val cell: ProcessCell =
    val catalog = conditions(
      "Level ok" -> overThreshold(ltTag, Threshold.Literal(0.0))
    )
    val em = equipmentModule("EM-01", "heater")(
      controls(
        ai(tTag, "Temperature"),
        dOut(hTag, "Heater", interlock = condRef("Level ok")),
        ai(ltTag, "Level")
      ),
      states(
        state("on")(command(cm(hTag), "start")),
        state("off")(command(cm(hTag), "stop"))
      )
    )
    processCell("cell", "test")(
      processUnit("PU-01", "unit")(
        catalog,
        equipment(em),
        phases(stateMachine)(
          phase("run")(
            runStep(device(emRef("EM-01"), stateRef("on"))),
            aborting(device(emRef("EM-01"), stateRef("off")))
          )
        )
      )
    )

  /** `m` as the one controller's map: the cell's own. */
  def onCell(m: IoMap): IoMaps = ioMaps("cell" -> m)

  val complete: IoMaps = onCell(ioMap(
    address(tTag,  "%IW0.0.1"),
    address(hTag,  "%QX0.0.1"),
    address(ltTag, "%IW0.2.0")
  ))

  describe("Validate.ioMap"):

    it("accepts a complete map covering all tags"):
      Validate.ioMap(Vector(cell), complete) shouldBe Right(complete)

    it("reports UnboundTag for every tag in the cell that has no address"):
      val incomplete = onCell(ioMap(address(tTag, "%IW0.0.1")))
      Validate.ioMap(Vector(cell), incomplete) match
        case Left(errors) =>
          errors should contain(ValidationError.UnboundTag("HT-01-01-01", "cell"))
          errors should contain(ValidationError.UnboundTag("LT-01-03-01", "cell"))
        case Right(_) => fail("expected validation errors")

    it("reports OrphanAddress for every address entry with no matching tag"):
      val withOrphan = onCell(ioMap(
        address(tTag,              "%IW0.0.1"),
        address(hTag,              "%QX0.0.1"),
        address(ltTag,             "%IW0.2.0"),
        address(Tag("GHOST-99-00"), "%QX9.9.9")
      ))
      Validate.ioMap(Vector(cell), withOrphan) match
        case Left(errors) =>
          errors shouldBe List(ValidationError.OrphanAddress("GHOST-99-00", "cell"))
        case Right(_) => fail("expected validation error")

    it("reports both kinds of error simultaneously"):
      val broken = onCell(ioMap(
        address(tTag,              "%IW0.0.1"),
        address(Tag("GHOST-99-00"), "%QX9.9.9")
      ))
      Validate.ioMap(Vector(cell), broken) match
        case Left(errors) =>
          errors should contain(ValidationError.UnboundTag("HT-01-01-01", "cell"))
          errors should contain(ValidationError.UnboundTag("LT-01-03-01", "cell"))
          errors should contain(ValidationError.OrphanAddress("GHOST-99-00", "cell"))
        case Right(_) => fail("expected validation errors")

    it("accepts an empty map for a cell with no tags"):
      val empty = processCell("empty", "test")()
      Validate.ioMap(Vector(empty), ioMaps()) shouldBe Right(ioMaps())

  // ── project scope (M36.5) ──────────────────────────────────────────────────

  def pressureCell(name: String, controller: Option[String], tag: String = "PT-02") = processCell(name, "test")(
    processUnit("PU-02", "unit")(
      conditions(),
      equipment(equipmentModule("EM-02", "pump")(controls(ai(Tag(tag), "Pressure")))),
      phases(stateMachine)()
    )
  ).copy(controller = controller)

  describe("Validate.ioMap across cells"):

    // The bug that made the old cell-scoped signature unusable: an IoMap is
    // project-level, so validating one cell reported every *other* cell's
    // address as an orphan. It never surfaced because nothing called it.
    it("reports no orphans for a second cell's addresses"):
      val both = ioMaps(
        "cell"  -> ioMap(address(tTag, "%IW0.0.1"), address(hTag, "%QX0.0.1"), address(ltTag, "%IW0.2.0")),
        "cell2" -> ioMap(address(Tag("PT-02"), "%IW1.0.0")))
      Validate.ioMap(Vector(cell, pressureCell("cell2", None)), both) shouldBe Right(both)

    it("still reports a tag bound in neither cell"):
      Validate.ioMap(Vector(cell), onCell(ioMap(
        address(tTag, "%IW0.0.1"), address(hTag, "%QX0.0.1"), address(ltTag, "%IW0.2.0"),
        address(Tag("GHOST"), "%QX9.9")
      ))) match
        case Left(errors) => errors shouldBe List(ValidationError.OrphanAddress("GHOST", "cell"))
        case Right(_)     => fail("expected an orphan error")

  // SIGMA F_0143 — a tag names one point per controller: two controllers may each declare `PT-02`,
  // and each addresses its own. Stage 1 refused such a project, because the one project-wide
  // map gave both controllers' code the first one's address.
  describe("a tag on two controllers (SIGMA F_0143)"):
    val cells = Vector(pressureCell("A", Some("PLC1")), pressureCell("B", Some("PLC2")))
    val grammars = Map("PLC1" -> AddressGrammar.Iec, "PLC2" -> AddressGrammar.Rockwell)

    it("takes an address on each, each checked in its own controller's notation"):
      val maps = ioMaps(
        "PLC1" -> ioMap(address(Tag("PT-02"), "%IW1.0.0")),
        "PLC2" -> ioMap(address(Tag("PT-02"), "Local:1:I.Data[0]")))
      Validate.ioMap(cells, maps, grammars.get) shouldBe Right(maps)

    it("refuses an address in the other controller's notation, naming the controller"):
      val maps = ioMaps(
        "PLC1" -> ioMap(address(Tag("PT-02"), "%IW1.0.0")),
        "PLC2" -> ioMap(address(Tag("PT-02"), "%IW1.0.0")))
      Validate.ioMap(cells, maps, grammars.get).left.toOption.toList.flatten.map(_.message) shouldBe List(
        s"tag 'PT-02': I/O address '%IW1.0.0' is not valid for this PLC brand " +
          s"(expected ${AddressGrammar.Rockwell.describe}) on controller 'PLC2'")

    it("reports the controller still missing one"):
      Validate.ioMap(cells, ioMaps("PLC1" -> ioMap(address(Tag("PT-02"), "%IW1.0.0")))) shouldBe
        Left(List(ValidationError.UnboundTag("PT-02", "PLC2")))

    it("reports an address on a controller with no such signal as an orphan there"):
      Validate.ioMap(Vector(pressureCell("A", Some("PLC1"))), ioMaps(
        "PLC1" -> ioMap(address(Tag("PT-02"), "%IW1.0.0")),
        "PLC2" -> ioMap(address(Tag("PT-02"), "%IW1.0.0")))) shouldBe
        Left(List(ValidationError.OrphanAddress("PT-02", "PLC2")))

    it("says which controller in the message"):
      ValidationError.UnboundTag("PT-02", "PLC2").message shouldBe
        "unbound tag 'PT-02' has no I/O address on controller 'PLC2'"

  // ── address grammars (M36.3 / M36.5) ───────────────────────────────────────

  /** Grade exactly one address, `addr` on `tTag`, against `g`.
    *
    * The map has to be complete or completeness errors would drown the grammar
    * ones, but the two filler addresses are IEC-shaped and would themselves fail
    * under, say, a Rockwell grammar. Marking them `unchecked` keeps the result a
    * verdict on `addr` alone.
    *
    * At class level: a `def` inside a `describe` body is not allowed, since the
    * body is an expression rather than a template. */
  private def check(g: Option[AddressGrammar], addr: String) =
    Validate.ioMap(Vector(cell), onCell(IoMap(
      entries   = Map(tTag -> IOAddress(addr), hTag -> IOAddress("%QX0.0.1"), ltTag -> IOAddress("%IW0.2.0")),
      unchecked = Set(hTag, ltTag)
    )), _ => g)

  describe("address grammar validation"):

    // Without a recognised brand the project says nothing about addresses, so
    // neither does validation — the reason the change is additive.
    it("checks nothing when no grammar is supplied"):
      check(None, "utter nonsense") shouldBe a[Right[?, ?]]

    it("accepts an address matching the brand and rejects one that does not"):
      check(Some(AddressGrammar.Iec), "%IW100") shouldBe a[Right[?, ?]]
      check(Some(AddressGrammar.Iec), "Local:1:I.Data[0]") shouldBe a[Left[?, ?]]
      check(Some(AddressGrammar.Rockwell), "Local:1:I.Data[0]") shouldBe a[Right[?, ?]]
      check(Some(AddressGrammar.Rockwell), "%IW100") shouldBe a[Left[?, ?]]

    // The message has to say what was expected; "invalid" alone leaves the
    // operator guessing at a notation they may not know.
    it("names the tag, the address and the expected shape"):
      check(Some(AddressGrammar.Siemens), "Local:1:I.Data[0]") match
        case Left(errors) =>
          val e = errors.collectFirst { case x: ValidationError.InvalidIoAddress => x }
            .getOrElse(fail(s"expected an InvalidIoAddress, got $errors"))
          e.tag        shouldBe "TT-01-01-01"
          e.address    shouldBe "Local:1:I.Data[0]"
          e.controller shouldBe "cell"
          e.message should include("%DB1.DBX0.0")
        case Right(_) => fail("expected a grammar error")

    it("accepts the forms each brand actually uses"):
      AddressGrammar.Iec.isValid(IOAddress("%IX0.0"))            shouldBe true
      AddressGrammar.Iec.isValid(IOAddress("%QW10"))             shouldBe true
      AddressGrammar.Iec.isValid(IOAddress("%MD4"))              shouldBe true
      AddressGrammar.Siemens.isValid(IOAddress("%I0.0"))         shouldBe true
      AddressGrammar.Siemens.isValid(IOAddress("I0.0"))          shouldBe true   // TIA omits the %
      AddressGrammar.Siemens.isValid(IOAddress("%DB1.DBX0.0"))   shouldBe true
      AddressGrammar.Siemens.isValid(IOAddress("%DB12.DBW20"))   shouldBe true
      AddressGrammar.Rockwell.isValid(IOAddress("Local:1:I.Data[0]"))  shouldBe true
      AddressGrammar.Rockwell.isValid(IOAddress("Rack1:2:O.Ch0Data"))  shouldBe true

    it("rejects the near-misses that matter"):
      AddressGrammar.Iec.isValid(IOAddress("%ZX0.0"))    shouldBe false  // no such area
      AddressGrammar.Iec.isValid(IOAddress("%IX"))       shouldBe false  // no address
      AddressGrammar.Iec.isValid(IOAddress("IX0.0"))     shouldBe false  // IEC requires the %
      AddressGrammar.Rockwell.isValid(IOAddress("Local:I.Data")) shouldBe false  // no slot

  // ── the escape hatch (M36.4) ───────────────────────────────────────────────

  describe("unchecked entries"):

    // Strictness is the default; this is what keeps it honest when a vendor
    // notation has a corner the grammar does not know.
    it("exempts a tag from grammar checking, and only that tag"):
      val m = IoMap(
        entries = Map(
          tTag  -> IOAddress("Something::odd/but/deliberate"),
          hTag  -> IOAddress("%QX0.0.1"),
          ltTag -> IOAddress("%IW0.2.0")
        ),
        unchecked = Set(tTag)
      )
      Validate.ioMap(Vector(cell), onCell(m), _ => Some(AddressGrammar.Iec)) shouldBe Right(onCell(m))

      val notExempt = m.copy(unchecked = Set.empty)
      Validate.ioMap(Vector(cell), onCell(notExempt), _ => Some(AddressGrammar.Iec)) shouldBe a[Left[?, ?]]

    // An exemption is about the *shape* of an address, not about whether the tag
    // needs one at all — otherwise it would be a way to hide an unbound tag.
    it("does not exempt a tag from completeness"):
      val m = IoMap(entries = Map(tTag -> IOAddress("%IW0.0.1")), unchecked = Set(hTag, ltTag))
      Validate.ioMap(Vector(cell), onCell(m), _ => Some(AddressGrammar.Iec)) match
        case Left(errors) =>
          errors should contain(ValidationError.UnboundTag("HT-01-01-01", "cell"))
          errors should contain(ValidationError.UnboundTag("LT-01-03-01", "cell"))
        case Right(_) => fail("expected unbound-tag errors")

  // ── a map of the shape before format version 25 (SIGMA F_0143) ───────────────────────

  describe("IoMaps.distribute"):

    it("places each address on the controller of its tag, its exemption with it"):
      val legacy = IoMap(Map(tTag -> IOAddress("%IW0.0.1"), Tag("PT-02") -> IOAddress("%IW1.0.0")),
        unchecked = Set(Tag("PT-02")))
      IoMaps.distribute(Vector(cell, pressureCell("B", Some("PLC2"))), legacy) shouldBe ioMaps(
        "cell" -> ioMap(address(tTag, "%IW0.0.1")),
        "PLC2" -> ioMap(address(Tag("PT-02"), "%IW1.0.0")).copy(unchecked = Set(Tag("PT-02"))))

    // Before stage 1 a tag two controllers declared took the one address in both programs.
    it("gives a tag on two controllers the address on both, as each generated it"):
      val legacy = IoMap(Map(Tag("PT-02") -> IOAddress("%IW1.0.0")))
      IoMaps.distribute(Vector(pressureCell("A", Some("PLC1")), pressureCell("B", Some("PLC2"))), legacy) shouldBe
        ioMaps("PLC1" -> legacy, "PLC2" -> legacy)

    it("leaves an address no signal names on the first controller, an orphan as it was"):
      val legacy = IoMap(Map(Tag("GHOST") -> IOAddress("%QX9.9")))
      IoMaps.distribute(Vector(pressureCell("A", Some("PLC1")), pressureCell("B", Some("PLC2"))), legacy) shouldBe
        ioMaps("PLC1" -> legacy)

  // ── brand normalisation (M36.2) ────────────────────────────────────────────

  describe("PlcBrand.parse"):

    it("recognises the brand strings that actually appear"):
      PlcBrand.parse("Siemens TIA")            shouldBe Some(PlcBrand.Siemens)
      PlcBrand.parse("Rockwell Studio 5000")   shouldBe Some(PlcBrand.Rockwell)
      PlcBrand.parse("Rockwell")               shouldBe Some(PlcBrand.Rockwell)
      PlcBrand.parse("CODESYS")                shouldBe Some(PlcBrand.Iec61131)
      PlcBrand.parse("siemens s7-1500")        shouldBe Some(PlcBrand.Siemens)
      PlcBrand.parse("Allen-Bradley ControlLogix") shouldBe Some(PlcBrand.Rockwell)

    // `brand` has always been free-form, so an unrecognised one must not become
    // an error retroactively — it means "no opinion", and validation stays quiet.
    it("answers None for an unrecognised brand rather than failing"):
      PlcBrand.parse("X")            shouldBe None
      PlcBrand.parse("")             shouldBe None
      PlcBrand.parse("Bespoke PLC")  shouldBe None

  // SIGMA F_0174 — the maps are keyed by controller name, so a layout change (a controller renamed, a
  // cell renamed while it is its own controller, a cell or unit moved to another controller)
  // left every address under a name nothing used.
  describe("IoMaps.follow (SIGMA F_0174)"):
    val pt = Tag("PT-02")

    it("moves an entry and its exemption to the controller that now holds the signal"):
      val before = Vector(pressureCell("A", None))
      val after  = Vector(pressureCell("A", Some("PLC1")))
      val maps   = ioMaps("A" -> ioMap(address(pt, "%IW1.0.0")).copy(unchecked = Set(pt)))
      val moved  = maps.follow(before, after)
      moved.of("A") shouldBe None
      moved.get("PLC1", pt) shouldBe Some(IOAddress("%IW1.0.0"))
      moved.isUnchecked("PLC1", pt) shouldBe true

    it("follows a cell that is its own controller through a rename"):
      val maps = ioMaps("A" -> ioMap(address(pt, "%IW1.0.0")))
      maps.follow(Vector(pressureCell("A", None)), Vector(pressureCell("B", None))).get("B", pt) shouldBe
        Some(IOAddress("%IW1.0.0"))

    it("leaves an entry whose controller still holds the signal"):
      val before = Vector(pressureCell("A", Some("PLC1")), pressureCell("B", Some("PLC1")))
      val after  = Vector(pressureCell("A", Some("PLC1")), pressureCell("B", Some("PLC2")))
      val maps   = ioMaps("PLC1" -> ioMap(address(pt, "%IW1.0.0")))
      maps.follow(before, after) shouldBe maps

    it("leaves an entry when two controllers newly hold the signal, or the target has its own"):
      val two  = Vector(pressureCell("A", Some("PLC1")), pressureCell("B", Some("PLC2")))
      val maps = ioMaps("X" -> ioMap(address(pt, "%IW1.0.0")))
      maps.follow(Vector(pressureCell("X", None)), two) shouldBe maps
      val own = ioMaps("A" -> ioMap(address(pt, "%IW1.0.0")), "PLC1" -> ioMap(address(pt, "%IW2.0.0")))
      own.follow(Vector(pressureCell("A", None)), Vector(pressureCell("A", Some("PLC1")))) shouldBe own

    it("leaves an orphan where it was"):
      val maps = ioMaps("A" -> ioMap(address(Tag("GHOST"), "%IW9.0.0")))
      maps.follow(Vector(pressureCell("A", None)), Vector(pressureCell("A", Some("PLC1")))) shouldBe maps
