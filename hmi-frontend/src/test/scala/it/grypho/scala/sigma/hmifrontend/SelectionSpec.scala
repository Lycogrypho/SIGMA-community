package it.grypho.scala.sigma.hmifrontend

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M30.4 — the properties the [[Selection]] ADT exists to guarantee.
  *
  * Pure, and deliberately not a render test: what changed is the *shape* of the
  * state, and the guarantee is that certain combinations cannot be built at all.
  * A view test could only show that today's views happen not to build them.
  */
class SelectionSpec extends AnyFunSpec with Matchers:

  describe("Selection accessors"):

    it("reports the owning cell for both a cell and a unit inside one"):
      Selection.Cell("cell1").cellName            shouldBe Some("cell1")
      Selection.Unit("cell1", "U-01").cellName    shouldBe Some("cell1")
      Selection.UnitClass("MixTank").cellName     shouldBe None

    it("yields a unit id only for a unit selection"):
      Selection.Unit("cell1", "U-01").unitId shouldBe Some("U-01")
      Selection.Cell("cell1").unitId         shouldBe None

    it("keeps the three class kinds distinct"):
      Selection.UnitClass("MixTank").unitClassName shouldBe Some("MixTank")
      Selection.UnitClass("MixTank").cellClassName shouldBe None
      Selection.UnitClass("MixTank").emClassName   shouldBe None
      Selection.CellClass("Line").cellClassName    shouldBe Some("Line")
      Selection.CellClass("Line").unitClassName    shouldBe None
      Selection.EmClass("Feeder").emClassName      shouldBe Some("Feeder")
      Selection.EmClass("Feeder").unitClassName    shouldBe None

    it("treats only Empty as empty"):
      Selection.Empty.isEmpty                   shouldBe true
      Selection.Cell("cell1").isEmpty           shouldBe false
      Selection.Unit("cell1", "U-01").isEmpty   shouldBe false

  // The defect this closes: unit ids are unique within a cell, not across the
  // project, and the old highlight test matched on the id alone — so a unit
  // named U-01 lit up in every cell that had one.
  describe("Selection.isUnit compares the cell too"):

    it("matches only the same unit in the same cell"):
      val sel = Selection.Unit("cell1", "U-01")
      sel.isUnit("cell1", "U-01") shouldBe true
      sel.isUnit("cell2", "U-01") shouldBe false
      sel.isUnit("cell1", "U-02") shouldBe false

    it("is false for every non-unit selection"):
      Selection.Empty.isUnit("cell1", "U-01")               shouldBe false
      Selection.Cell("cell1").isUnit("cell1", "U-01")       shouldBe false
      Selection.UnitClass("MixTank").isUnit("cell1", "U-01") shouldBe false

  // Structural, and the reason the ADT was worth the churn: `App`'s dispatch
  // used to encode this as the *order* of its match cases over a five-tuple,
  // because any two of those Vars could be set at the same time.
  describe("mutual exclusivity"):

    it("cannot hold a unit and a class at once"):
      val sel: Selection = Selection.UnitClass("MixTank")
      sel.unitId        shouldBe None
      sel.cellName      shouldBe None
      sel.cellClassName shouldBe None

    it("replaces rather than accumulates when the selection changes"):
      val v = com.raquo.laminar.api.L.Var[Selection](Selection.Empty)
      v.set(Selection.Unit("cell1", "U-01"))
      v.set(Selection.CellClass("Line"))
      v.now() shouldBe Selection.CellClass("Line")
      v.now().unitId shouldBe None   // no leftover to clear by hand

  // M30.6. A create-form carries the context it will write to, so one left open
  // across a navigation would post into a unit the user can no longer see.
  describe("AppState.setSelection closes the inspector"):

    it("drops an open create-form when the selection moves"):
      AppState.selectionVar.set(Selection.Unit("cell1", "U-01"))
      AppState.inspectorVar.set(Inspector.NewCm("cell1", "U-01", "arbiter"))
      AppState.setSelection(Selection.UnitClass("MixTank"))
      AppState.selectionVar.now() shouldBe Selection.UnitClass("MixTank")
      AppState.inspectorVar.now() shouldBe Inspector.Empty

    it("drops an open CM config too"):
      AppState.inspectorVar.set(Inspector.Cm("cell1", "U-01", "arbiter", "LT-01"))
      AppState.setSelection(Selection.Empty)
      AppState.inspectorVar.now() shouldBe Inspector.Empty
