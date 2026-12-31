package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Classifying a reverse import before committing it (M39.3, M39.4).
  *
  * The two properties that matter: **preview mutates nothing**, and an edit the
  * parser cannot read is **reported rather than silently dropped** — the second
  * being the SIGMA §1.14 shape this step exists to close.
  */
class ReversePreviewSpec extends AnyFunSpec with Matchers:

  private val open   = State("open",   Vector.empty)
  private val closed = State("closed", Vector.empty)
  private val fault  = State("fault",  Vector.empty)

  private val valve1 = EquipmentModule("EM-01", "Valve 1", states = Vector(open, closed, fault))
  private val valve2 = EquipmentModule("EM-02", "Valve 2", states = Vector(open, closed))

  private def projectWith(phase: Phase) = SigmaProject(cells = Vector(
    ProcessCell("Plant", "Plant", Vector(
      ProcessUnit("U-01", "Tank", ConditionCatalog(Map.empty), Vector(valve1, valve2),
        Phases(PhaseModelKind.StateMachine, Vector(phase)))
    ))
  ))

  private val flatPhase = Phase("fill",
    execute  = PhaseSlot.Flat(Vector(
      DeviceStatus(EmRef("EM-01"), StateRef("open")),
      DeviceStatus(EmRef("EM-02"), StateRef("closed"))
    )),
    aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("fault")))))

  private val flatProject = projectWith(flatPhase)

  /** The ST SIGMA would emit for `p` — the file an engineer then edits. */
  private def emitted(p: SigmaProject): String =
    StGenerator.generate(p).find(_.path.endsWith("phase_U_01_fill.st"))
      .getOrElse(fail("no phase file")).content

  private def preview(p: SigmaProject, st: String) =
    StReverseGenerator.preview(p, "Plant", st, StPhaseDialect).getOrElse(fail("preview failed"))

  describe("an unedited file"):

    it("classifies every line as unchanged, and proposes nothing"):
      val pv = preview(flatProject, emitted(flatProject))
      pv.changes.map(_.verdict).distinct shouldBe Vector(ReverseVerdict.Unchanged)
      pv.applicable shouldBe 0

  describe("an edited file"):

    // The common commissioning case: a state was changed on the plant.
    it("classifies a changed state as overwrite, showing both sides"):
      val edited = emitted(flatProject).replace(
        "U_01_EM_01.State := 0;  (* open *)", "U_01_EM_01.State := 1;  (* closed *)")
      val pv  = preview(flatProject, edited)
      val row = pv.changes.find(r => r.emId == "EM-01" && r.verdict == ReverseVerdict.Overwrite)
        .getOrElse(fail(s"expected an overwrite row, got: ${pv.changes.mkString("; ")}"))
      row.current  shouldBe "open"
      row.proposed shouldBe "closed"
      pv.applicable shouldBe 1

    it("mutates nothing — the project is untouched by a preview"):
      val edited = emitted(flatProject).replace(
        "U_01_EM_01.State := 0;  (* open *)", "U_01_EM_01.State := 1;  (* closed *)")
      val before = flatProject
      preview(flatProject, edited)
      withClue("preview must not modify the project it is given: "):
        flatProject shouldBe before

    it("reports an EM the project cannot resolve, rather than inventing one"):
      val edited = emitted(flatProject).replace("U_01_EM_01.State", "U_01_EM_99.State")
      val pv = preview(flatProject, edited)
      val row = pv.changes.find(_.verdict == ReverseVerdict.Unresolved)
        .getOrElse(fail(s"expected an unresolved row, got: ${pv.changes.mkString("; ")}"))
      row.emId   shouldBe "U_01_EM_99"
      row.detail should include("no equipment module")
      withClue("an unresolvable line must not be counted as applicable: "):
        pv.applicable shouldBe 0

  describe("an assignment deleted from the file (F_0077)"):

    val line1 = "        U_01_EM_01.State := 0;  (* open *)\n"
    val line2 = "        U_01_EM_02.State := 1;  (* closed *)\n"

    def edited(from: String, to: String) =
      val file = emitted(flatProject)
      file should include(from)
      file.replace(from, to)

    def rows(st: String) = preview(flatProject, st).changes.filterNot(_.verdict == ReverseVerdict.Unchanged)

    def applied(st: String) =
      val (p, deltas) = StReverseGenerator(flatProject, "Plant", st, StPhaseDialect).fold(fail(_), identity)
      (p.cells.head.units.head.phases.phases.head, deltas.flatMap(_.changes))

    it("is shown and applied, alone"):
      val st = edited(line2, "")
      rows(st).map(r => (r.outerState, r.emId, r.current, r.proposed, r.verdict)) shouldBe
        Vector(("execute", "EM-02", "closed", "", ReverseVerdict.Remove))
      preview(flatProject, st).applicable shouldBe 1
      val (phase, changes) = applied(st)
      changes shouldBe Vector(DeltaLine("execute", "EM-02", Some("closed"), ""))
      phase shouldBe flatPhase.withSlot("execute",
        PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("open")))))

    it("is shown beside another change of the same state"):
      val st = edited(line1 + line2, "        U_01_EM_01.State := 1;  (* closed *)\n")
      rows(st).map(r => r.emId -> r.verdict) shouldBe
        Vector("EM-01" -> ReverseVerdict.Overwrite, "EM-02" -> ReverseVerdict.Remove)
      applied(st)._2.size shouldBe preview(flatProject, st).applicable

    it("is shown when it was the state's last one"):
      val st = edited(line1 + line2, "")
      rows(st).map(_.verdict) shouldBe Vector(ReverseVerdict.Remove, ReverseVerdict.Remove)
      applied(st)._1 shouldBe flatPhase.withSlot("execute", PhaseSlot.Flat())

    it("is not assumed of a line that is there and cannot be read"):
      val st = edited(line1, "        U_01_EM_01.State := 1;\n")
      rows(st).map(r => (r.emId, r.current, r.verdict)) shouldBe Vector(("EM-01", "open", ReverseVerdict.Unreadable))
      preview(flatProject, st).applicable shouldBe 0
      applied(st) shouldBe (flatPhase, Vector.empty)
      withClue("nor dropped when the state's other line changes: "):
        applied(st.replace(line2, line2.replace("1;  (* closed *)", "0;  (* open *)")))._1
          .execute.assignments.map(ds => ds.device.id -> ds.status.name).toSet shouldBe
          Set("EM-01" -> "open", "EM-02" -> "open")

    it("is not assumed of an inner equipment module, whose line is not read"):
      val nested  = valve1.copy(equipmentModules = Vector(EquipmentModule("pilot", "Pilot", states = Vector(open, closed))))
      val inner   = DeviceStatus(EmRef("EM-01/pilot"), StateRef("open"))
      val project = SigmaProject(cells = Vector(ProcessCell("Plant", "Plant", Vector(
        ProcessUnit("U-01", "Tank", ConditionCatalog(Map.empty), Vector(nested, valve2),
          Phases(PhaseModelKind.StateMachine, Vector(flatPhase.withSlot("execute",
            PhaseSlot.Flat(flatPhase.execute.assignments :+ inner)))))))))
      val file = emitted(project)
      file should include("pilot.State := 0;")
      preview(project, file).applicable shouldBe 0
      StReverseGenerator(project, "Plant", file, StPhaseDialect).map(_._1) shouldBe Right(project)
      StReverseGenerator(project, "Plant", file.replace(line2, ""), StPhaseDialect)
        .map(_._1.cells.head.units.head.phases.phases.head.execute.assignments) shouldBe
        Right(Vector(DeviceStatus(EmRef("EM-01"), StateRef("open")), inner))

    it("is not assumed of a state whose section is not in the file"):
      val file = emitted(flatProject)
      val cut  = file.replaceFirst(raw"(?s)\n    \d+:\s*\(\* Aborting \*\).*?(?=\n    \d+:)", "")
      cut should not be file
      rows(cut) shouldBe empty

  describe("what cannot be read back (M39.4)"):

    // Until now this was silent: a Machine slot's edits were skipped without a
    // word, so an engineer could believe the import had carried them.
    it("reports a Machine slot as unreadable instead of skipping it silently"):
      val machinePhase = Phase("fill",
        execute = PhaseSlot.Machine(
          Vector(SubStatus("Opening", Vector(DeviceStatus(EmRef("EM-01"), StateRef("open"))))),
          Vector.empty
        ),
        aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("fault")))))
      val p = projectWith(machinePhase)

      val pv  = preview(p, emitted(p))
      val row = pv.changes.find(_.verdict == ReverseVerdict.Unreadable)
        .getOrElse(fail(s"expected an unreadable row, got: ${pv.changes.mkString("; ")}"))
      row.outerState shouldBe "execute"
      row.detail     should include("sub-status")
      withClue("an unreadable slot is reported, not applied: "):
        pv.applicable shouldBe 0

  describe("preview and apply agree"):

    // If these disagreed, the preview would be a lie about what apply does.
    it("apply changes exactly the lines preview called applicable"):
      val edited = emitted(flatProject).replace(
        "U_01_EM_01.State := 0;  (* open *)", "U_01_EM_01.State := 1;  (* closed *)")
      val pv = preview(flatProject, edited)
      val (_, deltas) = StReverseGenerator(flatProject, "Plant", edited, StPhaseDialect)
        .getOrElse(fail("apply failed"))
      deltas.flatMap(_.changes).size shouldBe pv.applicable
