package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.dsl.*

/** The extended reference project — a single stirred tank with heating,
  * agitation, level measurement and inlet/outlet feed — authored in the
  * prototype hybrid DSL (`core.behavior`).
  *
  * Differences from the original free-form sketch, all made to be valid Scala
  * and internally consistent so it passes `Validate.processCell`:
  *   - `<#CELL#>` template tokens are replaced by a `cellId` parameter and
  *     string interpolation ([[formulationTank]]);
  *   - condition kinds, control-module types and phase model are typed;
  *   - every cross-link (interlock, guard, command target/value, phase device
  *     and status) is a typed reference that resolves;
  *   - the mixer parameter typo `Hign speed` -> `High speed`, the filling valve
  *     (`XV-…-03-01`, not `-02-01`) and the dangling phase statuses are fixed;
  *     equipment states referenced by phases are actually defined.
  *
  * Structure (official ISA-88 order Cell -> Unit -> EM -> CM):
  * {{{
  *   tank_cell
  *   └── TK-01
  *       ├── EM-01 Heater      (TT temperature, HT heater[interlock])
  *       ├── EM-02 Mixer       (M motor, ST speed) + speed parameters
  *       └── EM-03 Tank        (LT level, XV inlet, XV outlet) + level parameters
  * }}}
  */
object ReferenceProjectExtended:

  /** The reference stirred-tank cell for `cellId` (e.g. "01"). */
  def formulationTank(cellId: String): ProcessCell =
    val heaterEm = s"EM-$cellId-01"
    val mixerEm  = s"EM-$cellId-02"
    val tankEm   = s"EM-$cellId-03"

    val tt = Tag(s"TT-$cellId-01-01") // fluid temperature
    val ht = Tag(s"HT-$cellId-01-01") // heater
    val mm = Tag(s"M-$cellId-02-01")  // mixer motor
    val st = Tag(s"ST-$cellId-02-01") // mixer speed
    val lt  = Tag(s"LT-$cellId-03-01")  // tank level (AI)
    val lsh = Tag(s"LSH-$cellId-03-01") // high-level safety switch (DI)
    val xi  = Tag(s"XV-$cellId-03-01")  // inlet valve
    val xo  = Tag(s"XV-$cellId-03-02")  // outlet valve

    val catalog = conditions(
      "Timer 1s"                 -> clock(Duration(1000L)),
      "Outlet valve open"        -> status(xo),
      "Level over minimum"       -> overThreshold(lt, param(s"$tankEm.Min level")),
      "Level below refill"       -> belowThreshold(lt, param(s"$tankEm.Refill level")),
      "Level below maximum"      -> belowThreshold(lt, param(s"$tankEm.Max level")),
      "Level not null"           -> overThreshold(lt, value(0.0)),
      "Level in operating range" -> (overThreshold(lt, param(s"$tankEm.Min level")) && belowThreshold(lt, param(s"$tankEm.Max level"))),
      "Tank high level"          -> status(lsh),
      "Tank not at high level"   -> !status(lsh)
    )

    val heater = equipmentModule(heaterEm, "Heater")(
      controls(
        ai(tt, "Fluid Temperature"),
        dOut(ht, "Heater", interlock = condRef("Level over minimum"))
      ),
      states(
        state("heating")(command(cm(ht), "start", condRef("Level over minimum"))),
        state("off")(command(cm(ht), "stop"))
      )
    )

    val mixer = equipmentModule(mixerEm, "mixing")(
      parameters(
        parameter("Slow speed", "RPM", 0.0, 300.0),
        parameter("High speed", "RPM", 0.0, 300.0),
        parameter("Stirring speed", "RPM", 0.0, 300.0)
      ),
      controls(
        aOut(mm, "Mixer motor"),
        ai(st, "Mixer Actual Speed")
      ),
      states(
        state("mixing low speed")(
          command(cm(mm), "start", cmdParam("Slow speed"), condRef("Level over minimum"))
        ),
        state("mixing high speed")(
          command(cm(mm), "start", cmdParam("High speed"), condRef("Level over minimum"))
        ),
        state("stirring")(
          command(cm(mm), "start", cmdParam("Stirring speed"), condRef("Timer 1s"), condRef("Level over minimum"))
        ),
        state("off")(command(cm(mm), "stop"))
      )
    )

    val tank = equipmentModule(tankEm, "Tank")(
      parameters(
        parameter("Refill level", "l", 0.0, 10000.0),
        parameter("Min level", "l", 0.0, 10000.0),
        parameter("Max level", "l", 0.0, 10000.0)
      ),
      controls(
        ai(lt, "Tank Level"),
        dIn(lsh, "Tank High-Level Safety Switch"),
        dOut(xi, "Inlet Valve", interlock = condRef("Tank not at high level")),
        dOut(xo, "Outlet Valve")
      ),
      states(
        state("filling")(command(cm(xi), "Open", condRef("Level below maximum"))),
        state("draining")(command(cm(xo), "Open", condRef("Level not null"))),
        state("holding")(command(cm(xi), "Close"), command(cm(xo), "Close"))
      )
    )

    val tankProcess = phases(stateMachine)(
      phase("fill")(
        execute(
          device(emRef(tankEm), stateRef("filling"))
        ),
        aborting(
          device(emRef(tankEm), stateRef("draining"))
        )
      ),
      phase("preparation")(
        execute(
          device(emRef(heaterEm), stateRef("heating")),
          device(emRef(mixerEm), stateRef("mixing low speed")),
          device(emRef(tankEm), stateRef("holding"))
        ),
        aborting(
          device(emRef(heaterEm), stateRef("off")),
          device(emRef(tankEm), stateRef("draining"))
        )
      ),
      phase("production")(
        execute(
          device(emRef(heaterEm), stateRef("heating")),
          device(emRef(mixerEm), stateRef("mixing high speed")),
          device(emRef(tankEm), stateRef("holding"))
        ),
        aborting(
          device(emRef(heaterEm), stateRef("off")),
          device(emRef(tankEm), stateRef("draining"))
        )
      )
    )

    processCell("tank_cell", "Formulation Tank")(
      processUnit(s"TK-$cellId", "stirred-tank")(
        catalog,
        equipment(heater, mixer, tank),
        tankProcess
      )
    )

  /** The reference tank instantiated for cell "01". */
  val tank: ProcessCell = formulationTank("01")

  /** Illustrative cell that exercises the SIGMA §3.5.5b composite CM taxonomy.
    * No phases or states — the goal is to lock the CM type hierarchy before
    * generators diverge.  Generator emission for composite CMs is deferred to
    * SIGMA §4.2.5; generators emit a `(* SIGMA:TODO … *)` placeholder for now. */
  def compositeCmExample(cellId: String): ProcessCell =
    val openCmd   = Tag(s"XV-$cellId-01")
    val closedFb  = Tag(s"ZC-$cellId-01")
    val posCmd    = Tag(s"FC-$cellId-01")
    val posFb     = Tag(s"FT-$cellId-01")
    val runCmd    = Tag(s"M-$cellId-01")
    val runFb     = Tag(s"ZS-$cellId-01")
    val speedCmd  = Tag(s"VSD-$cellId-01")
    val speedFb   = Tag(s"VSD-$cellId-01-FBK")

    processCell(s"composite_cell_$cellId", "Composite CM taxonomy example")(
      processUnit(s"U-$cellId", "valve-motor assembly")(
        ConditionCatalog(Map.empty),
        equipment(
          equipmentModule(s"EM-$cellId-01", "Valve assembly")(
            controls(
              cmV2S(openCmd,  closedFb,  "Feed Valve"),
              cmCV( posCmd,   posFb,     "Flow Controller"),
              cmM2S(runCmd,   runFb,     "Feed Pump"),
              cmMFD(speedCmd, speedFb,   "Variable Speed Drive")
            )
          )
        ),
        phases(stateMachine)()
      )
    )

  /** Composite CM example instantiated for cell "01". */
  val compositeCmCell: ProcessCell = compositeCmExample("01")
