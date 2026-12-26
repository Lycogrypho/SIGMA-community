package it.grypho.scala.sigma.hmifrontend.views

import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.{AppState, MonitoringService, Selection, TestFixture}
import it.grypho.scala.sigma.hmifrontend.TestFixture.*
import org.scalajs.dom
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M33.2 / M33.3 — the P&ID showing what the model *commands*.
  *
  * The query itself is covered by `DesignTimeStateSpec` on the JVM; this covers
  * the wiring, which is where the two modes could be confused. Overlay colour is
  * asserted as an attribute rather than visually — jsdom applies no stylesheet,
  * and the fill is set inline precisely so it is answerable here.
  */
class PidDesignTimeSpec extends AnyFunSpec with Matchers with BeforeAndAfterEach:

  /** Two overlays on the fixture unit: `arbiter` is commanded in Fill/execute's
    * first sub-status, `arbiter/pump01` is not. */
  private val layout = LayoutSidecar(overlays = Vector(
    OverlayObject("o1", "cell1", "U-01", "arbiter",        0.25, 0.25),
    OverlayObject("o2", "cell1", "U-01", "arbiter/pump01", 0.75, 0.25)
  ))

  override def beforeEach(): Unit =
    TestFixture.resetState()
    AppState.layoutVar.set(layout)
    AppState.pidAvailableVar.set(true)
    AppState.selSubStatusVar.set(None)
    AppState.selectionVar.set(Selection.Unit("cell1", "U-01"))
    AppState.selPhaseVar.set(Some("Fill"))
    AppState.selStateVar.set("execute")

  private def fills(root: dom.Element): Vector[String] =
    root.findAll("circle").map(_.getAttribute("fill")).toVector

  private def captions(root: dom.Element): Vector[String] =
    root.findAll("text").map(_.textContent).filter(_.nonEmpty).toVector

  describe("colouring from the model (M33.2)"):

    // Fill/execute is a Machine slot whose first sub-status, Priming, commands
    // `arbiter` to Idle and says nothing about the inner pump.
    it("greens a commanded EM and greys one the phase state does not mention"):
      withMounted(PidTab.render): root =>
        val f = fills(root)
        f.size shouldBe 2
        f should contain("#2a2")   // arbiter — commanded
        f should contain("#888")   // pump01  — silent here

    // Grey means opposite things in the two modes: "no reading" when live, "not
    // commanded here" when design-time. That is why the mode is labelled.
    it("captions the commanded EM with its state name"):
      withMounted(PidTab.render): root =>
        captions(root) should contain("Idle")

    it("says which question the colours answer"):
      withMounted(PidTab.render): root =>
        root.textContent should include("commanded by the model")

  describe("following the selection (M33.3)"):

    // The exit criterion's second clause, through the view: changing the state
    // changes the drawing.
    it("re-colours when the phase state changes"):
      withMounted(PidTab.render): root =>
        captions(root) should contain("Idle")
        // `held` is the fixture's Flat slot, which commands arbiter to Idle too —
        // so switch to a state the phase does not define at all and expect silence.
        AppState.selStateVar.set("aborting")
        captions(root) should not contain "Idle"
        fills(root).distinct shouldBe Vector("#888")

    it("re-colours when the sub-status changes"):
      withMounted(PidTab.render): root =>
        AppState.selSubStatusVar.set(Some("Filling"))
        // Filling commands arbiter → Feeding and pump01 → Running, so both are on.
        fills(root).distinct shouldBe Vector("#2a2")
        captions(root) should contain("Feeding")
        captions(root) should contain("Running")

    it("offers a sub-status selector only for a Machine slot"):
      withMounted(PidTab.render): root =>
        // Fill/execute is a Machine slot: phase, outer state and sub-status.
        root.findAll(".pid-state-sel select").size shouldBe 3
        AppState.selStateVar.set("held")   // Flat — no sub-status to choose
        root.findAll(".pid-state-sel select").size shouldBe 2

  describe("live values still win when a PLC is attached"):

    // The design-time view exists for when there is no PLC (P19). With one
    // attached, what it actually reports beats what the model intended.
    it("falls back to the monitoring colours while connected"):
      withMounted(PidTab.render): root =>
        MonitoringService.connected.set(true)
        try
          root.textContent should include("live values")
          // No design-time captions while live: the numbers on screen are readings.
          captions(root) should not contain "Idle"
        finally MonitoringService.connected.set(false)
