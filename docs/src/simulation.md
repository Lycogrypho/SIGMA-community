---
title: Simulation
nav_order: 8
---

<img src="logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# Simulation

The `runtime` module executes a project's control logic without a controller: phases through
the PackML state model, equipment modules commanding their control modules, conditions,
timers and interlocks, all as the generated code computes them. The same engine backs the
HMI's simulation mode, the OPC UA server behind it, and the headless scenario runner. API:
[`it.grypho.scala.sigma.runtime`](https://lycogrypho.github.io/SIGMA-community/api/it/grypho/scala/sigma/runtime.html).

## Decisions to know first

- **A run is one cell, every unit of it on one clock.** `CellRun` holds one runtime per
  phased unit and steps them all in the same tick, in unit order. A unit with no phase is
  not simulated. Several cells together are not simulated (SIGMA F_0059).
- **A runtime name is scoped to its unit.** Phase state, commands, EM states and parameters
  are published under `<cell>/<unit>/` (`RuntimeTags.unitScope`), so two units never share a
  node. Instrument tags are not scoped: a field signal is the cell's, seen by every unit.
- **SIGMA simulates the logic, not the process.** Outputs and accumulators are computed; an
  input changes only when someone writes it. There is no model of material flowing between
  equipment (SIGMA F_0013).
- **Command flows down the EM tree one level at a time, and a child its parent does not
  name keeps its last state** — as a PLC's `State` variable does.
- **A value from another cell is forced by the user.** Interfaces between controllers of
  the same cell are exchanged by the run; a signal whose producer is in another cell has
  nothing to come from, and is set like an injection.
- **Simulated time is the tick, not the wall clock.** Each tick advances the clock by
  exactly its period (1000 ms by default), and one tick is one count of a phase timer, so a
  run is reproducible whatever the scheduler does. An operator command is an out-of-band
  step: it advances no timer, and it settles through any transitional states at once.
- **One step at a time, its changes in order.** A tick and a write take the run's lock, so a
  signal written during a tick reaches every unit before it or after it, never between two
  units' steps. Listeners, the OPC nodes among them, are told of each tag's changes in the
  order they were made, after the lock is released.
- **A scan that throws is reported.** It is counted, its message logged to the console and
  shown in the HMI's simulation panel. The clock keeps moving; a failing scan is a defect of
  the simulation, not of the model being tested.
- **A control module starts enabled and in auto**, unlike the generated templates, which
  start disabled until an operator enables them.
- **The input is the resolved project.** Class-bound units are flattened
  (`SigmaProject.flattenAll`) before a run is built; the HMI and the CLI do it for you.

## A cell to run

Two units on one line. `FILL` has a filler whose `filling` state opens its valve and
commands its inner pump to `run`; its `paused` state closes the valve and says nothing about
the pump. `CAP` caps for three ticks, timed by a phase timer, then completes.

```scala mdoc:silent
import it.grypho.scala.sigma.dsl.*
import it.grypho.scala.sigma.core.behavior.{BoolSignal, InterfaceWiring, Interfaces, RealSignal, RuntimeTags}
import it.grypho.scala.sigma.runtime.{CellRun, PhaseCommand, RuntimeValueSource, ScenarioRunner}

val xv = Tag("XV-01")
val p1 = Tag("P-01")
val m2 = Tag("M-02")

val pump = equipmentModule("EM-PUMP", "Transfer pump")(
  controls(dOut(p1, "Pump motor")),
  states(
    state("run")(command(cm(p1), "start")),
    state("stop")(command(cm(p1), "stop"))
  )
)

val filler = equipmentModule("EM-FILL", "Filler")(
  controls(dOut(xv, "Inlet valve")),
  states(
    state("filling")(command(cm(xv), "open")).commanding(device(emRef("EM-PUMP"), stateRef("run"))),
    state("paused")(command(cm(xv), "close"))
  ),
  innerEms(pump)
)

val fillUnit = processUnit("FILL", "Filler")(
  conditions(),
  equipment(filler),
  phases(stateMachine)(
    phase("fill")(
      execute(device(emRef("EM-FILL"), stateRef("filling"))),
      held(device(emRef("EM-FILL"), stateRef("paused")))
    )
  )
)

val capUnit = processUnit("CAP", "Capper")(
  conditions("Capped" -> timerOver("t", value(3.0))),
  equipment(
    equipmentModule("EM-CAP", "Capping head")(
      controls(dOut(m2, "Capping motor")),
      states(
        state("on")(command(cm(m2), "start")),
        state("off")(command(cm(m2), "stop"))
      )
    )
  ),
  phases(stateMachine)(
    phase("cap")(
      machine("execute")(
        machineSlot(subStatus("capping")(device(emRef("EM-CAP"), stateRef("on"))))(
          transition(condRef("Capped"), toOuterState("completing"))
        )
      ),
      completing(device(emRef("EM-CAP"), stateRef("off"))),
      timers(timer("t", phaseDuration))
    )
  )
)

val line = processCell("Line", "Bottling line")(fillUnit, capUnit)
```

## Building a run

`CellRun(cell, modes)` builds the run of one cell; `CellRun.of(cells, name, modes, wiring)`
finds the cell by name and carries the interfaces as well. Each unit starts in the phase
the `phases` map names for it, or in its first. A unit or phase that does not exist is
refused rather than replaced by something else:

```scala mdoc
CellRun(line, UnitMode.standard, phases = Map("CAP" -> "seal")).left.toOption
```

```scala mdoc:silent
val run = CellRun(line, UnitMode.standard).getOrElse(sys.error("no run"))
val fill = run.source("FILL").getOrElse(sys.error("no FILL"))
val cap = run.source("CAP").getOrElse(sys.error("no CAP"))
```

Each unit is a `RuntimeValueSource` under its own scope:

```scala mdoc
run.units.map((unit, source) => unit -> source.scope)
```

## Commanding a phase

A unit is commanded by writing `true` to `<cell>/<unit>/phase/cmd/<Command>` — the name
the OPC server binds and the HMI's buttons write. From `Stopped`, `Start` alone does
nothing: `Reset` reaches `Idle` first. Each command settles through the transitional states
it enters (`Resetting`, `Starting`, …) before the write returns.

```scala mdoc:silent
def send(run: CellRun, unit: String, c: PhaseCommand): Unit =
  run.write(Tag(RuntimeTags.unitScope(run.cell, unit) + RuntimeValueSource.cmdTag(c)), BoolSignal(true))
```

```scala mdoc
send(run, "FILL", PhaseCommand.Reset)
send(run, "FILL", PhaseCommand.Start)
fill.snapshot.phaseState
fill.snapshot.activations
run.read(xv)
run.read(p1)
```

The phase commanded only `EM-FILL`; `EM-FILL/EM-PUMP` is there because the filler's
`filling` state names it (`EmHierarchy.expand`, the simulation's one copy of the rule the
generated `CASE` branches follow). A phase never commands an inner EM directly — validation
refuses it. Holding the phase puts the filler in `paused`, which does not name the pump:

```scala mdoc
send(run, "FILL", PhaseCommand.Hold)
fill.snapshot.phaseState
fill.snapshot.activations
run.read(xv)
run.read(p1)
```

The valve closed and the pump kept running. A command a unit mode does not offer, or one
held back by the mode's guard condition, is not an exception: the snapshot's `refusal` says
which, and the state stays where it was. The seventeen states, the commands and the modes
are described on [The model](model.md); the arcs come from one table shared with the
generators, so the simulation cannot take a transition the PLC code would not.

## Ticks, conditions and timers

`stepOnce` advances every unit of the run by one tick; `startTicking` and `stopTicking` run
the same step on a daemon thread, which is what the HMI does. `CAP` is started and stepped
by hand:

```scala mdoc
send(run, "CAP", PhaseCommand.Reset)
send(run, "CAP", PhaseCommand.Start)
(1 to 4).map { _ =>
  run.stepOnce()
  (run.tickCount, cap.snapshot.phaseState, cap.snapshot.timerCounts)
}
```

The timer counts once per tick while the phase is running, so `Capped` — `timerOver("t",
3)` — holds on the third tick, the inner machine's arc to `completing` fires, and the phase
settles to `Complete` within that tick. Every timer is zeroed in `Resetting`. The comparison is
the PLC's: a literal threshold is a whole number of ticks (`3.5` reads as `3`), a parameter is
compared with its whole value, so a count of 5 does not reach a parameter of 5.5.

Conditions are evaluated by `ConditionEvaluator`, the function the inner machines, command
guards and interlocks all use. A digital signal is off at 0 and on otherwise; a signal
never written reads as 0. `clock` compares the time since the active phase took control;
`periodicPulse` fires on the tick that crosses a period boundary, so it works for periods
the tick does not divide. A parameter is read by the name a condition writes for it,
`EM-01.x` for an equipment module's and a bare `x` for the running phase's.

## Injecting and forcing signals

Writing an instrument tag to the run sets that field signal in every unit, as an input
card would; the HMI's `inject` does exactly this, and the next tick reads it. An output
module's value belongs to the unit that computes it and is shared with the others after
each tick. An output can be put in manual through `<cell>/<unit>/cm/<tag>/auto` and
`…/manIn`, the interlock still winning, and a parameter set through
`<cell>/<unit>/param/…`; a value out of range lands on the snapshot's `refusal` instead of
being applied.

A control module's faults are held by the unit that computes them, under
`fault/<tag>/<member>` — what a `cmFault(tag, member)` condition reads. A fault is on while its
template's cause stands (an analog input past an enabled limit, an analog output's value outside
`Config_Min..Config_Max`, a run-hour meter past `Config_MaintInterval`, an advanced controller's
own record flag) or while it is forced by
writing `true` to its name; writing `false` releases the forcing, not the cause. A diagnostic
fault has no cause a simulation can see, so it is raised by forcing alone. An interface's lost
link is the signal `iface/<name>/CommLost`, off until written — a scenario injects either one as
it injects an instrument tag. The OPC server's fault nodes show the run's value; its interface
status nodes stay FALSE.

An advanced controller (`CM_AC`) is scanned each tick as its generated logic runs, after its EM's
state has written its mode, station, permissions, requests and CV values; an AO handed to it takes
its applied value while it is active. Its record is read and written under
`<cell>/<unit>/ac/<tag>/<member>`, where an ACA, or a test standing in for one, writes its targets
and heartbeat; with none the controller goes stale and its AOs take their fallback
([CM_AC](control-modules/CM_AC.md) §12).

A scenario makes a run repeatable: units started, signals injected at given ticks, outer
states (and inner sub-statuses) expected at given ticks. `ScenarioRunner` replays it
headless against the same `CellRun`; `sigma simulate <project>` runs a project's scenarios
and exits 1 if any fails, so a scenario is an acceptance test in CI. A run is at most 86,400
ticks, a simulated day. An injection belongs to one of its ticks, from 1; an expectation too, or to
tick 0, the state before the first. A scenario with one outside them does not run, and says why.

```scala mdoc
val capperCompletes = cellScenario("capper completes", "Line", ticks = 3)(start("CAP", "cap"))()(
  expectOn("CAP", 2, "Execute"),
  expectOn("CAP", 3, "Complete")
)
ScenarioRunner.run(Vector(line), capperCompletes).passed
```

## Interfaces inside a cell

When a cell's units run on different controllers, what one sends the other reads under a
received name, `<producer ID>_<tag>`. `Interfaces.consumerView` rewrites each consumer's
conditions to read the received name — the same rewrite the generators use — and the run
copies each producer's signal to its received name at the tick boundary, as the generated
input copy does. Below, a level switch on `PLC-A` interlocks a feed pump on `PLC-B`:

```scala mdoc:silent
val ls = Tag("LS-01")
val p2 = Tag("P-02")

val tank = processUnit("TANK", "Buffer tank")(
  conditions(),
  equipment(equipmentModule("EM-LVL", "Level")(controls(dIn(ls, "High level")), states(state("watch")()))),
  phases(stateMachine)(phase("watch")(execute(device(emRef("EM-LVL"), stateRef("watch")))))
).on("PLC-A")

val feed = processUnit("FEED", "Feed")(
  conditions("Tank full" -> status(ls), "Tank not full" -> !ref("Tank full")),
  equipment(
    equipmentModule("EM-FEED", "Feed pump")(
      controls(dOut(p2, "Feed pump", interlock = condRef("Tank not full"))),
      states(state("feed")(command(cm(p2), "start")))
    )
  ),
  phases(stateMachine)(phase("feed")(execute(device(emRef("EM-FEED"), stateRef("feed")))))
).on("PLC-B")

val plant = processCell("Plant", "Two controllers")(tank, feed)
val level = Interface("Level", "PLC-A", Vector("PLC-B"), selections = Vector(ofSignal(ls)))
val wiring = InterfaceWiring(Vector(level), Map("PLC-A" -> "PLA", "PLC-B" -> "PLB"))
```

```scala mdoc
Interfaces.consumerView(Vector(plant), wiring.interfaces, wiring.ids)
  .flatMap(_.units).map(u => u.id -> u.conditions.byName.get("Tank full"))
val plantRun = CellRun.of(Vector(plant), "Plant", UnitMode.standard, wiring).getOrElse(sys.error("no run"))
plantRun.exchange
```

The feed is started with the switch off, then the switch is injected:

```scala mdoc
send(plantRun, "FEED", PhaseCommand.Reset)
send(plantRun, "FEED", PhaseCommand.Start)
plantRun.read(p2)
plantRun.write(ls, RealSignal(1.0f))
plantRun.stepOnce()
(plantRun.read(Tag("PLA_LS-01")), plantRun.read(p2))
plantRun.stepOnce()
plantRun.read(p2)
```

What the producer has at the end of tick N its consumer reads at tick N + 1, so the pump
stops one tick after the copy arrives. A value written to the received name directly
survives until the producer's signal next changes. A received name whose producer is in
another cell, or is a device outside the project, has no copy in the run:
`Interfaces.cellExchange` lists it among the *forced* names, and it is set by an injection,
in the HMI or in a scenario. Several cells on one clock, which would simulate that exchange
too, is SIGMA F_0059.

## The run behind the HMI and OPC UA

In the HMI's simulation mode, starting a run builds a `CellRun` from the live, flattened
project, starts the embedded OPC UA server, binds every unit of the run and starts the
clock. Each unit's nodes are under `<controller>/<cell>/<unit>/`: its control modules by
EM path, its runtime names under `runtime/`, its PackTags under `packml/`, and each
controller's SCADA blocks under the node ids its own server would publish. Units of other
cells keep their nodes, at zero, and route no write to the run. The clock can be paused,
stepped and resumed; injections made by hand can be recorded as a scenario; and after an
edit, the run can be rebuilt in place, keeping every unit's signals, outer state and
parameter values while timers and the tick count restart. A run rebuilt this way cannot be
recorded, because a scenario starts every unit from Stopped: stop it and start it again
first. The node layout and the operator screens are on [OPC UA and the HMI](opc-hmi.md).

## Further reading

- [Tutorial](tutorial.md) — running a simulation from the HMI, step by step.
- [Cheat sheet](cheatsheet.md) — condition builders, PackML commands and PackTags members.
- [Thesaurus](thesaurus.md) — phase, unit mode, PackTags and the other terms used here.
- [Code generation](generation.md) — the PLC code this engine mirrors.
- [`CellRun` in the API reference](https://lycogrypho.github.io/SIGMA-community/api/it/grypho/scala/sigma/runtime/CellRun.html).
