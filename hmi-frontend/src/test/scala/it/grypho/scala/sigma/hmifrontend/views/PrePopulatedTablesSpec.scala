package it.grypho.scala.sigma.hmifrontend.views

import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.{AppState, TestFixture}
import it.grypho.scala.sigma.hmifrontend.TestFixture.*
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M29.1 / M29.2 — the P16 invariant: **the engineer fills cells, never adds rows**.
  *
  * Three tables have to hold it, and they are built by three unrelated pieces of
  * code, so one shared statement of the rule is worth more than three scattered
  * assertions:
  *
  *   - the EM-state grammar — one row per *output* CM  ([[EmDetail]])
  *   - the Machine phase slot — one row per EM         ([[PhaseMatrix]])
  *   - the Flat phase slot — one row per EM            ([[PhaseMatrix]])
  *
  * The first two already held when M29 was written; only the Flat slot had to
  * change. They are pinned here anyway: the property is what M29 promises, and a
  * later refactor is as likely to break a table that already complies as the one
  * that was just fixed.
  *
  * Row *counts* are asserted against the model rather than against a literal
  * number, so extending the fixture cannot silently weaken the test.
  */
class PrePopulatedTablesSpec extends AnyFunSpec with Matchers with BeforeAndAfterEach:

  override def beforeEach(): Unit = TestFixture.resetState()

  /** SIGMA F_0074 — a phase commands the unit's top-level EMs only, so they are the row set both
    * phase tables owe: `arbiter`, assigned in `held`, and a second one, assigned nowhere. */
  private val unit2 = plainUnit.copy(ems = plainUnit.ems :+ innerPump.copy(id = "EM-02"))
  private val allEms: Vector[String] = unit2.ems.map(_.id)

  describe("M29.1 — the EM-state grammar is pre-populated"):

    it("gives every output CM a row, whether or not it is commanded anywhere"):
      // `arbiter` holds an AI (LT-01) and a DO (XV-01); only the DO is commandable,
      // and it is commanded in no state of this EM. It must still have a row.
      withMounted(EmDetail.render("cell1", "U-01", arbiter, hierarchy)): root =>
        val rowLabels = root.findAll(".grammar-section .grammar-table tbody tr td:first-child").map(_.textContent)
        rowLabels should contain("XV-01")
        rowLabels.size shouldBe arbiter.cms.count(cm => cm.kind != "DI" && cm.kind != "AI")

    it("excludes input CMs, which cannot be commanded"):
      withMounted(EmDetail.render("cell1", "U-01", arbiter, hierarchy)): root =>
        val rowLabels = root.findAll(".grammar-table tbody tr td:first-child").map(_.textContent)
        rowLabels should not contain "LT-01"   // AI

    it("offers a cell for every (output CM x state) pair, all editable"):
      withMounted(EmDetail.render("cell1", "U-01", arbiter, hierarchy)): root =>
        val outputCms = arbiter.cms.count(cm => cm.kind != "DI" && cm.kind != "AI")
        root.findAll(".grammar-cell").size shouldBe outputCms * arbiter.states.size

  describe("M29.2 — both phase tables are pre-populated"):

    it("Machine slot: every top-level EM is a row, and no inner one (SIGMA F_0074)"):
      withMounted(PhaseMatrix.slotSection("cell1", unit2, Some("Fill"), "execute")): root =>
        val rowLabels = root.findAll(".matrix-em-cell").map(_.textContent.trim)
        rowLabels shouldBe allEms
        rowLabels should not contain "pump01"   // its parent's to command

    // The one that actually changed. Before M29.2 this table listed only EMs that
    // already carried an assignment — `held` has exactly one — and an EM was added
    // through a separate "+ Add EM" form.
    it("Flat slot: every EM is a row, not only those already assigned"):
      val heldStatuses = unit2.phases.find(_.name == "Fill").flatMap(_.slots.get("held")).get.statuses
      heldStatuses.size should be < allEms.size   // fixture precondition: the gap is real
      withMounted(PhaseMatrix.slotSection("cell1", unit2, Some("Fill"), "held")): root =>
        val rowLabels = root.findAll(".matrix-em-cell").map(_.textContent.trim)
        rowLabels.size shouldBe allEms.size
        rowLabels should contain("arbiter")  // assigned
        rowLabels should contain("EM-02")    // unassigned — the new row

    it("Flat slot: an unassigned EM shows the empty state as selected"):
      withMounted(PhaseMatrix.slotSection("cell1", unit2, Some("Fill"), "held")): root =>
        val selects = root.findAll(".matrix-state-cell select")
        selects.size shouldBe allEms.size
        // arbiter is assigned "Idle"; EM-02 is not assigned, so its select sits on "".
        val selected = selects.map(s => s.asInstanceOf[org.scalajs.dom.html.Select].value)
        selected should contain("Idle")
        selected should contain("")

    it("Flat slot: the add-EM form is gone, since there is nothing left to add"):
      withMounted(PhaseMatrix.slotSection("cell1", plainUnit, Some("Fill"), "held")): root =>
        root.has(".add-status-row") shouldBe false

    it("Flat slot: a unit with no EMs says so rather than rendering an empty table"):
      val bare = plainUnit.copy(ems = Vector.empty)
      withMounted(PhaseMatrix.slotSection("cell1", bare, Some("Fill"), "held")): root =>
        root.has(".status-table") shouldBe false
        root.textOf(".empty-msg") should not be empty

  // The class view keeps its own copy of this table, keyed by EM *slot* rather
  // than EM instance. It has to move in step: a class and its instances are
  // edited in one session, and a table that behaves differently across the two
  // is the class/instance confusion SIGMA §5.22 records, not a cosmetic mismatch.
  describe("M29.2 — the class phase table is pre-populated too"):

    it("gives every EM slot a row, assigned or not"):
      withMounted(ClassDetail.render(mixTankClass, hierarchy)): root =>
        val rowLabels = root.findAll(".matrix-em-cell").map(_.textContent.trim)
        rowLabels.size shouldBe mixTankClass.emSlots.size
        rowLabels should contain("feeder")

    it("offers the slot's EM-class states, plus the empty state"):
      withMounted(ClassDetail.render(mixTankClass, hierarchy)): root =>
        val opts = root.findAll(".matrix-state-cell option").map(_.textContent)
        // "feeder" is a Feeder, whose states the catalog gives as Idle / Feeding.
        opts should contain allOf ("—", "Idle", "Feeding")

    it("drops the add-assignment form"):
      withMounted(ClassDetail.render(mixTankClass, hierarchy)): root =>
        root.has(".add-status-row") shouldBe false
