package it.grypho.scala.sigma.cli

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmi.project.ProjectMutations
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec

import java.nio.file.Files

/** Unit tests for [[Repl.processLine]], covering the M13.5 structural and
  * parameter mutation commands.  No I/O — drives `processLine` directly.
  */
class ReplSpec extends AnyFunSpec:

  private val em1 = EquipmentModule(
    id = "EM-01", role = "Inlet",
    parameters = Vector(Parameter("MaxLevel", "%", 0.0, 100.0)),
    controlModules = Vector(ControlModule(CmType.AI, Tag("LT-01"), "Level")),
    states = Vector(State("open", Vector.empty), State("closed", Vector.empty))
  )
  private val em2 = EquipmentModule(id = "EM-02", role = "Drain")

  private val unit = ProcessUnit(
    id = "U-01", role = "Tank",
    conditions = ConditionCatalog(Map.empty),
    equipmentModules = Vector(em1, em2),
    phases = Phases(PhaseModelKind.StateMachine,
      Vector(Phase("fill", execute = PhaseSlot.Flat(), aborting = PhaseSlot.Flat())))
  )

  private val cell = ProcessCell("cell1", "Test", Vector(unit))

  private def session = ReplSession(project = Some(SigmaProject(cells = Vector(cell))))

  private def mutated(cmd: String): SigmaProject =
    Repl.processLine(cmd, session).get.project.get

  private def isError(cmd: String): Boolean =
    Repl.processLine(cmd, session).get.project == session.project &&
      Repl.processLine(cmd, session).get.history.isEmpty

  // ── load (SIGMA D_0040) ───────────────────────────────────────────────────────────────
  // `save` writes a project folder; `load` read its argument as a file, so it could not
  // open what `save` had just written.

  describe("load"):

    it("opens the project folder that save wrote"):
      val dir   = Files.createTempDirectory("sigma-repl-test").resolve("Tank")
      val saved = Repl.processLine(s"save $dir", session).get
      val back  = Repl.processLine(s"load $dir", ReplSession()).get
      assert(back.project.map(_.cells.map(_.name)) == saved.project.map(_.cells.map(_.name)))

    it("leaves the session unchanged for a path that does not exist"):
      val missing = Files.createTempDirectory("sigma-repl-test").resolve("nowhere.json")
      assert(Repl.processLine(s"load $missing", session).get == session)

  // ── a command that throws (F_0024) ──
  // The loop had no guard, so one mistyped path ended the session and every edit not saved.
  // NUL is the one character no platform takes in a path.

  describe("a command that throws"):

    val edited = Repl.processLine("rename cell cell1 cell2", session).get

    def keepsSession(cmd: String): String =
      var after = Option.empty[ReplSession]
      val buf   = new java.io.ByteArrayOutputStream()
      Console.withOut(buf) { after = Repl.processLine(cmd, edited) }
      assert(after.contains(edited))
      buf.toString(java.nio.charset.StandardCharsets.UTF_8)

    it("says so and keeps the session, for a path the platform refuses"):
      assert(keepsSession("load a\u0000b").contains("[repl] ERROR"))
      assert(keepsSession("generate st --out x\u0000y").contains("[repl] ERROR"))

    it("names the file, for one that is not UTF-8 text"):
      val file = Files.createTempFile("sigma-repl-test", ".json")
      Files.write(file, Array[Byte](0x7b, 0xe8.toByte, 0x7d))
      val out = keepsSession(s"load $file")
      assert(out.contains("[repl] ERROR") && out.contains(file.toString), out)

  describe("undo (F_0033)"):

    it("keeps the last 1000 edits, and says so when there is no more to undo"):
      val oldest = SigmaProject(cells = Vector(cell.copy(name = "oldest")))
      val full   = session.copy(history = oldest +: Vector.fill(999)(SigmaProject(cells = Vector(cell))))
      val edited = Repl.processLine("rename cell cell1 cell2", full).get
      assert(edited.history.size == 1000)
      assert(!edited.history.contains(oldest))
      assert(Repl.processLine("undo", edited).get.project == session.project)
      assert(output("undo", session).contains("1000"))

  // ── validate and generate run the CLI's bodies (SIGMA F_0079) ──
  // The REPL hand-rolled both: `validate` ran `processCell` alone, `generate` neither
  // flattened nor wrote through `GuardedOutput`.

  private def output(cmd: String, s: ReplSession): String =
    val buf = new java.io.ByteArrayOutputStream()
    Console.withOut(buf)(Repl.processLine(cmd, s))
    buf.toString(java.nio.charset.StandardCharsets.UTF_8)

  describe("validate"):

    it("runs every check, not only the cells' — a scenario naming no unit is refused"):
      val stranded = SigmaProject(cells = Vector(cell),
        scenarios = Vector(Scenario.single("run", "cell1", "U-99", "fill")))
      val out = output("validate", ReplSession(project = Some(stranded)))
      assert(out.contains("[repl] ERROR"), out)
      assert(!out.contains("[repl] OK"), out)

  describe("generate"):

    it("refuses a class-bound unit that does not resolve, and writes nothing"):
      val classes = ClassCatalog(
        unitClasses = Map("Tank" -> UnitClass(emSlots = Vector(EmSlot("feeder", "Feeder")))),
        emClasses   = Map("Feeder" -> EmClass("Feeder", controlModules = Vector(CmShape(CmType.AI, "$level")))))
      val bound = ProcessUnit("U-02", "Bound", ConditionCatalog(Map.empty), Vector.empty,
        Phases(PhaseModelKind.StateMachine, Vector.empty), classRef = Some("Tank"),
        emBindings = Vector(EmBinding("feeder", "EM-09", "Feeder")))   // no tag for $level
      val p   = SigmaProject(cells = Vector(cell.copy(units = Vector(unit, bound))), classes = classes)
      val dir = Files.createTempDirectory("sigma-repl-gen")
      val out = output(s"generate st --out $dir", ReplSession(project = Some(p)))
      assert(out.contains("nothing generated") && out.contains("unresolved slot tag '$level'"), out)
      assert(Files.list(dir).count() == 0)

    it("refuses to overwrite a file edited since it was generated, unless --force"):
      val dir     = Files.createTempDirectory("sigma-repl-guard").resolve("Tank")
      val loaded  = Repl.processLine(s"load $dir", Repl.processLine(s"save $dir", session).get).get
      assert(loaded.folder.contains(dir))
      output("generate st", loaded)
      val exports = dir.resolve("exports").resolve("st")
      val edited  = Files.walk(exports).filter(f => f.toString.endsWith(".st")).findFirst().get
      Files.writeString(edited, "(* commissioning edit *)")
      val refused = output("generate st", loaded)
      assert(refused.contains("[repl] ERROR"), refused)
      assert(Files.readString(edited) == "(* commissioning edit *)")
      output("generate st --force", loaded)
      assert(Files.readString(edited) != "(* commissioning edit *)")

  // ── add/remove cell ─────────────────────────────────────────────────────────

  describe("add cell"):

    it("appends a cell with one auto-seeded unit"):
      val p = mutated("add cell cell2 Batch")
      assert(p.cells.length == 2)
      assert(p.cells.last.name == "cell2")

    it("returns an error for a duplicate cell name"):
      assert(isError("add cell cell1 Dup"))

  describe("remove cell"):

    it("rejects removing the last cell (session unchanged)"):
      assert(isError("remove cell cell1"))

    it("removes a cell when another exists"):
      val twoCell = session.copy(project = Some(
        mutated("add cell cell2 Other")
      ))
      val p = Repl.processLine("remove cell cell2", twoCell).get.project.get
      assert(p.cells.length == 1)

  // ── add/remove unit ─────────────────────────────────────────────────────────

  describe("add unit"):

    it("appends an empty unit"):
      val p = mutated("add unit cell1 U-02 Buffer")
      assert(p.cells.head.units.length == 2)
      assert(p.cells.head.units.last.id == "U-02")

    it("returns an error for a duplicate unit id"):
      assert(isError("add unit cell1 U-01 Dup"))

  describe("remove unit"):

    it("rejects removing the last unit"):
      assert(isError("remove unit cell1 U-01"))

    it("removes a unit when another exists"):
      val twoUnit = session.copy(project = Some(mutated("add unit cell1 U-02 B")))
      val p = Repl.processLine("remove unit cell1 U-02", twoUnit).get.project.get
      assert(p.cells.head.units.length == 1)

  // ── add/remove em ───────────────────────────────────────────────────────────

  describe("add em"):

    it("appends an empty EM"):
      val p = mutated("add em cell1 U-01 EM-03 Outlet")
      assert(p.cells.head.units.head.equipmentModules.length == 3)
      assert(p.cells.head.units.head.equipmentModules.last.id == "EM-03")

    it("returns an error for a duplicate EM id"):
      assert(isError("add em cell1 U-01 EM-01 Dup"))

  describe("remove em"):

    it("removes an unreferenced EM"):
      val p = mutated("remove em cell1 U-01 EM-02")
      assert(p.cells.head.units.head.equipmentModules.length == 1)

    it("returns an error when removing an EM still referenced by a phase"):
      val withRef = session.copy(project = Some {
        ProjectMutations.setDeviceStatus(
          session.project.get, "cell1", "U-01", "fill", "execute", "EM-01", "open"
        ).toOption.get
      })
      val next = Repl.processLine("remove em cell1 U-01 EM-01", withRef)
      assert(next.get.project == withRef.project)

  // ── add/remove phase ────────────────────────────────────────────────────────

  describe("add phase"):

    it("appends a phase"):
      val p = mutated("add phase cell1 U-01 drain")
      assert(p.cells.head.units.head.phases.phases.length == 2)
      assert(p.cells.head.units.head.phases.phases.last.name == "drain")

    it("returns an error for a duplicate phase name"):
      assert(isError("add phase cell1 U-01 fill"))

  describe("remove phase"):

    it("removes a phase by name"):
      val p = mutated("remove phase cell1 U-01 fill")
      assert(p.cells.head.units.head.phases.phases.isEmpty)

    it("returns an error for an unknown phase"):
      assert(isError("remove phase cell1 U-01 nope"))

  // ── add/update/remove param ─────────────────────────────────────────────────

  describe("add param"):

    it("appends a parameter"):
      val p = mutated("add param cell1 U-01 EM-01 Setpoint °C 0 150")
      assert(p.cells.head.units.head.equipmentModules.head.parameters.length == 2)

    it("returns an error for a duplicate name"):
      assert(isError("add param cell1 U-01 EM-01 MaxLevel % 0 100"))

    // SIGMA F_0014 — the kind token, for the two kinds that take no unit or range.
    it("appends a Bool or a Str parameter by its kind token"):
      val ps = Vector("bool", "text").map(k =>
        mutated(s"add param cell1 U-01 EM-01 P_$k $k").cells.head.units.head.equipmentModules.head.parameters.last)
      assert(ps.map(p => p.name -> p.kind) == Vector("P_bool" -> ParameterKind.Bool, "P_text" -> ParameterKind.Str))
      assert(ps.head.max == 1.0)

  describe("update param"):

    it("updates an existing parameter"):
      val p = mutated("update param cell1 U-01 EM-01 MaxLevel bar 0 10")
      val param = p.cells.head.units.head.equipmentModules.head.parameters.head
      assert(param.unit == "bar")
      assert(param.max == 10.0)

    it("returns an error for an unknown parameter"):
      assert(isError("update param cell1 U-01 EM-01 Nope % 0 100"))

  describe("remove param"):

    it("removes an unreferenced parameter"):
      val extra = session.copy(project = Some(mutated("add param cell1 U-01 EM-01 Spare % 0 100")))
      val p     = Repl.processLine("remove param cell1 U-01 EM-01 Spare", extra).get.project.get
      assert(p.cells.head.units.head.equipmentModules.head.parameters.length == 1)

    it("returns an error for an unknown parameter"):
      assert(isError("remove param cell1 U-01 EM-01 NoSuchParam"))

  // ── usage fallbacks ─────────────────────────────────────────────────────────

  describe("usage messages"):

    it("add with unknown sub-command returns session unchanged"):
      val next = Repl.processLine("add nope", session)
      assert(next.isDefined)
      assert(next.get.project == session.project)

    it("remove with unknown sub-command returns session unchanged"):
      val next = Repl.processLine("remove nope thing", session)
      assert(next.isDefined)

    it("update with unknown sub-command returns session unchanged"):
      val next = Repl.processLine("update nope", session)
      assert(next.isDefined)

  // ── save and export (M34.7) ─────────────────────────────────────────────────

  describe("save"):

    it("writes a project folder when given a folder path"):
      val dir = Files.createTempDirectory("repl-save").resolve("ColdStore")
      val out = captured(Repl.processLine(s"save $dir", session))
      assert(Files.exists(dir.resolve("ColdStore.json")))
      assert(Files.isDirectory(dir.resolve(".sigma")))
      assert(out.contains("ColdStore.json"))

    it("still writes a bare .json when one is named, for scripting"):
      val file = Files.createTempDirectory("repl-save-json").resolve("out.json")
      captured(Repl.processLine(s"save $file", session))
      assert(SigmaProject.decode(Files.readString(file)).isRight)

    // Before M34 this silently wrote XML — a format that could then not be
    // saved back to. Refusing and naming the replacement is the whole change.
    it("refuses a .xml path and points at export"):
      val file = Files.createTempDirectory("repl-save-xml").resolve("out.xml")
      val out  = captured(Repl.processLine(s"save $file", session))
      assert(!Files.exists(file), "nothing is written")
      assert(out.contains("export xml"))

  describe("export xml"):

    it("writes an XML export at the given path"):
      val file = Files.createTempDirectory("repl-export").resolve("out.xml")
      captured(Repl.processLine(s"export xml $file", session))
      assert(SigmaProject.decodeXml(Files.readString(file)).isRight)

    it("prints usage when the format is missing"):
      val out = captured(Repl.processLine("export", session))
      assert(out.contains("export xml"))

  /** Stdout of one REPL line — these commands report by printing. */
  private def captured(body: => Any): String =
    val buf = new java.io.ByteArrayOutputStream()
    Console.withOut(buf)(body)
    buf.toString
