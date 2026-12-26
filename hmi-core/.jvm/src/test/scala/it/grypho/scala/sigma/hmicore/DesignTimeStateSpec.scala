package it.grypho.scala.sigma.hmicore

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M33.1 / M33 exit criterion — the design-time state query.
  *
  * A JVM test although the query is used by the browser: it is a pure function
  * over the DTO, so jsdom buys nothing and this runs in `sbt test` where it is
  * seen most often. In `hmi-core`'s JVM half, beside what it tests, so
  * `testOnly it.grypho.scala.sigma.hmicore.*` selects it (SIGMA D_0091); it was in `hmi`.
  *
  * The exit criterion asks for *"a phase state commanding a valve closed and a
  * pump running"*, so the fixture is exactly that, and the last group changes the
  * selection to show the answer moves with it.
  */
class DesignTimeStateSpec extends AnyFunSpec with Matchers:

  private val valve = CmNode("DO", Vector("XV-01"), "Feed valve")
  private val pump  = CmNode("DO", Vector("M-01"), "Feed pump")
  private val level = CmNode("AI", Vector("LT-01"), "Level")

  private val valveEm = EmNode(
    id = "valve", role = "Feed valve",
    parameters = Vector.empty,
    states = Vector(
      StateNode("Open",   Vector(CommandNode("XV-01", "Open",  Some("literal"), None, Some(1.0)))),
      StateNode("Closed", Vector(CommandNode("XV-01", "Close", Some("literal"), None, Some(0.0))))
    ),
    cms = Vector(valve)
  )

  /** Carries a param-valued command, for the P18 boundary. */
  private val pumpEm = EmNode(
    id = "pump", role = "Feed pump",
    parameters = Vector(ParameterNode("speed", "rpm", 0.0, 3000.0)),
    states = Vector(
      StateNode("Stopped", Vector(CommandNode("M-01", "Stop"))),
      StateNode("Running", Vector(CommandNode("M-01", "Start", Some("param"), Some("speed"), None)))
    ),
    cms = Vector(pump),
    innerEms = Vector(EmNode("gauge", "Level gauge", Vector.empty,
      Vector(StateNode("Idle")), Vector(level)))
  )

  /** `execute` is Flat; `held` is a Machine with two sub-statuses. */
  private val fill = PhaseNode(
    name = "Fill",
    slots = Map(
      "execute" -> PhaseSlotNode("Flat",
        statuses = Vector(DeviceStatusNode("valve", "Open"), DeviceStatusNode("pump", "Running")),
        subStatuses = Vector.empty, transitions = Vector.empty),
      "held" -> PhaseSlotNode("Machine",
        statuses = Vector.empty,
        subStatuses = Vector(
          SubStatusNode("Settling", Vector(DeviceStatusNode("valve", "Closed"),
                                           DeviceStatusNode("pump", "Running"))),
          SubStatusNode("Stopped",  Vector(DeviceStatusNode("valve", "Closed"),
                                           DeviceStatusNode("pump", "Stopped")))
        ),
        transitions = Vector.empty)
    )
  )

  private val unit = UnitNode("U-01", "Feed unit", Vector.empty, Vector(valveEm, pumpEm), Vector(fill))

  private def stateOf(rs: Vector[DesignTimeState.EmCommanded], em: String): Option[String] =
    rs.find(_.emPath == em).flatMap(_.state)

  describe("resolving a Flat phase state"):

    it("returns exactly the commanded states"):
      val r = DesignTimeState.resolve(unit, "Fill", "execute")
      stateOf(r, "valve") shouldBe Some("Open")
      stateOf(r, "pump")  shouldBe Some("Running")

    // Every EM comes back, commanded or not: the caller is drawing a P&ID and has
    // to show the silent ones greyed rather than omitting them.
    it("returns uncommanded EMs with no state rather than dropping them"):
      val r = DesignTimeState.resolve(unit, "Fill", "execute")
      r.map(_.emPath) should contain("pump/gauge")
      stateOf(r, "pump/gauge") shouldBe None
      r.find(_.emPath == "pump/gauge").map(_.isCommanded) shouldBe Some(false)

    it("resolves each commanded EM's own commands"):
      val r = DesignTimeState.resolve(unit, "Fill", "execute")
      r.find(_.emPath == "valve").map(_.commands.map(_.action)) shouldBe Some(Vector("Open"))
      r.find(_.emPath == "pump").map(_.commands.map(_.cmTag))   shouldBe Some(Vector("M-01"))

  describe("resolving a Machine phase state"):

    // The plan said "phase + phase state"; a Machine slot assigns per sub-status,
    // so that pair does not determine the answer on its own.
    it("uses the named sub-status"):
      val settling = DesignTimeState.resolve(unit, "Fill", "held", Some("Settling"))
      val stopped  = DesignTimeState.resolve(unit, "Fill", "held", Some("Stopped"))
      stateOf(settling, "pump") shouldBe Some("Running")
      stateOf(stopped,  "pump") shouldBe Some("Stopped")
      // The valve is closed in both, so a difference in one EM is not an artefact
      // of the whole answer changing.
      stateOf(settling, "valve") shouldBe Some("Closed")
      stateOf(stopped,  "valve") shouldBe Some("Closed")

    it("falls back to the first sub-status when none is named"):
      DesignTimeState.resolve(unit, "Fill", "held") shouldBe
        DesignTimeState.resolve(unit, "Fill", "held", Some("Settling"))

    it("lists the sub-statuses of a Machine slot and none for a Flat one"):
      DesignTimeState.subStatusesOf(unit, "Fill", "held")    shouldBe Vector("Settling", "Stopped")
      DesignTimeState.subStatusesOf(unit, "Fill", "execute") shouldBe empty

  describe("changing the selection changes the answer"):

    // The exit criterion's second clause, stated directly.
    it("a different phase state gives a different commanded set"):
      val exec = DesignTimeState.resolve(unit, "Fill", "execute")
      val held = DesignTimeState.resolve(unit, "Fill", "held", Some("Stopped"))
      stateOf(exec, "valve") shouldBe Some("Open")
      stateOf(held, "valve") shouldBe Some("Closed")
      exec should not equal held

    it("an outer state the phase does not define commands nothing"):
      val r = DesignTimeState.resolve(unit, "Fill", "aborting")
      r.map(_.emPath) should contain("valve")     // still listed…
      r.forall(_.state.isEmpty) shouldBe true     // …and silent

    it("an unknown phase commands nothing"):
      DesignTimeState.resolve(unit, "NoSuchPhase", "execute")
        .forall(_.state.isEmpty) shouldBe true

  // P18: a parameter has no design-time value, so the display names the parameter
  // instead of inventing a number.
  describe("the P18 boundary — discrete state only"):

    // SIGMA F_0096: rendered by `Doubles.render`, one form on the JVM and in the browser (SIGMA F_0089), where
    // `toString` had shown `1.0` here and `1` in the browser.
    it("shows a literal's value"):
      DesignTimeState.commandLabel(CommandNode("XV-01", "Open", Some("literal"), None, Some(1.0))) shouldBe
        "XV-01 Open=1"

    it("names the parameter rather than showing a value"):
      DesignTimeState.commandLabel(CommandNode("M-01", "Start", Some("param"), Some("speed"), None)) shouldBe
        "M-01 Start=<speed>"

    it("shows a valueless command as the action alone"):
      DesignTimeState.commandLabel(CommandNode("M-01", "Stop")) shouldBe "M-01 Stop"
