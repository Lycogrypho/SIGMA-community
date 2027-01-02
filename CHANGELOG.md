# Changelog

What each release changes for someone who uses SIGMA. Releases are tagged with the bare version,
`1.0.0`, and follow early-semver: from 1.0.0 on, a patch release keeps the libraries binary
compatible, and a minor one may not.

A release's section below, under `## <version>`, is also its GitHub Release's text.

## Unreleased

- **A generated phase can be started after a download.** In Structured Text, the block of a phase
  started in state 0, which is no PackML state, so it ignored every command and did nothing. 1.0.0
  has this fault; the simulation did not show it. A phase now starts in Stopped. **Generate your
  phases again.**
- **The command line refuses what it used to skip**: an option a command does not have, an option
  without its value, or an argument too many exits 1 and runs nothing. A script that passed one of
  these ran on a default, and now has to be corrected.
- `sigma new` refuses `.`, `..` and a name that ends with a dot, as the web interface does.
- **Structured Text declares every sub-status variable**: a phase with a sub-status machine in
  Clearing, Stopped, Idle, Suspended, Stopping, Aborted, Unholding, Suspending, Unsuspending or
  Complete used a `SubState_…` variable it did not declare, and did not compile. A phase with
  several machines now declares their variables in the order of the PackML state numbers.
- **A phase that was stopped starts its sequence again from the beginning**, in the simulation and in
  Structured Text. A phase aborted, stopped or completed in the middle of its sub-statuses started
  again from there after Reset and Start. Every state now starts from its first sub-status when it is
  entered; `execute` alone resumes, after a Hold or a Suspend, and Resetting clears it. A timer of
  the current sub-status no longer carries the time spent in one state into another. **Generate
  your phases again**, and check any that relied on continuing after an Abort or a Stop.
- **Structured Text takes a phase's inner transitions as the simulation does.** When two
  transitions of a sub-status machine held in the same scan, the PLC took the last one, or parts
  of both, and the simulation the first; the generated code now takes the first. A hand-off to
  another phase from a state that advances by itself, such as Completing, was obeyed by the PLC
  only; now neither obeys it. If you relied on one, put it in a stable state such as Execute.
- `sigma validate`, `sigma generate` and the web interface's generate say when a phase has a
  transition that does nothing: one to another state or phase, out of a state that advances by
  itself. It is a note, not an error: the project stays valid and the exit status does not change.
- **An interlock whose condition does not exist blocks its output** in Structured Text, where it
  never blocked. Validation refuses such a project, so this concerns only a program that calls
  `StGenerator` without validating.
- **Structured Text refuses a name that would be declared twice**: a phase or equipment module
  parameter called `State`, or a phase parameter called `PhaseTimer` or `RequestedPhase`, in any
  case, was written beside the block's own variable, and the block did not compile. A project that
  has one is no longer generated until the parameter is renamed.
- **Structured Text refuses a name that hides what the block needs**: a phase parameter called like
  a tag that the phase's conditions read, or a tag called `State` that an equipment module commands.
  The block used its own variable instead of the tag, so a condition could compare the parameter
  where the simulation compared the tag. If a project is refused for this, rename one of the two and
  generate again: the code generated before has the mistake.
- A "|" or a line break in a description, an address or a condition's name no longer breaks the
  table of the I/O lists generated with the Structured Text.
- **The generated OPC UA client connects again after an error.** In Structured Text, one failed
  connection or exchange stopped an interface until the PLC restarted. The client now closes its
  session, waits two seconds and connects again.
- **Reading an edited phase file back carries a deleted assignment.** A line deleted from a state
  was ignored when it was the only edit there, and otherwise removed from the project without a
  word. The preview and `sigma reverse` now list it as removed, and the import removes it. A line
  that sets a module's state in a form SIGMA does not read is listed as not readable, and the
  project keeps the state it has.
- A simulation run with more than 10,000 injections can no longer be recorded as a scenario: it is
  refused, and the run goes on. The interactive session's `undo` goes back 1,000 edits at most.
- **Browsing an OPC UA server finds every node, once.** `OpcClient.browse` stopped at the first page
  of a server that returns a few nodes at a time, and `browseVariables` never ended on folders that
  hold each other. `sigma smoke-check` had the same two faults.
- Connecting an `OpcClient` from several threads at once leaves one session, where the others stayed
  open on the server. `disconnect` waits 10 seconds at most.
- **What the simulation reports of several units is of one tick.** A read, a status or a recording made
  during a tick could show some units after it and the others before it, and an injection made then
  could be recorded one tick early.
- A condition too deep to evaluate is reported as a failure of the run, where it read as false.
- Stopping the simulation always ends the run, also when its OPC UA server does not close; and a
  listener that stops the run from a tick no longer waits two seconds.
- The simulation takes its port from an endpoint with an IPv6 address, `opc.tcp://[::1]:4841/sigma`.
- In the web interface, the marks of forced values end with the run, and a slow answer no longer
  hides the latest edit of the project.
- A simulation run that was reloaded after an edit can no longer be recorded as a scenario. The
  recording mixed the ticks from before and after the reload, so it did not replay the run.
- `RuntimeValueSource.stopTicking` stops the clock at once: a tick that had just started could still
  move it after the call returned.
- **Reading an edited phase file back keeps the rest of the phase.** `sigma reverse` and the web
  interface's import dropped the phase's timers, its parameters, the parameters its assignments
  pass to equipment modules, and what it commands in the ten states named above. For a phase with
  an assignment in one of those states, this happened even when the file had not been edited. If
  you used either with 1.0.0, compare the project with a copy from before: `sigma reverse` leaves
  one, a `.bak` file, for its last run only.
- **The advanced controller no longer raises an alarm at the end of every Learn.**
  `Fault_ModelUnasked` reports a model that changed with nothing from the PLC to explain it, and a
  Learn commanded by the PLC set it too, in Structured Text and in the simulation. Learn and hybrid
  mode, the PLC's own parameter edit and a tuning the PLC allows now count as explanations, beside
  an answered request. Generate the controller again to have it.
- **Check the first state of each equipment module.** After a download, the generated module is in
  the first state it declares, before any phase runs, and its outputs follow that state once they
  are enabled. Our own examples declared `heating` or `filling` first; they now declare the safe
  state first. `sigma validate`, `sigma generate` and the web interface's generate print a note for
  a module that would start with an output on. It is a note, not an error. Changing the order of the
  states changes their numbers in the generated code, so generate and download the whole controller.
- **A lost link stays reported as lost.** In Structured Text, the `CommLost` of an interface or a
  device went back to normal after about nine hours without an answer, and stayed so for nine more,
  with the link still down; an interlock on it then permitted on old values. 1.0.0 has this fault.
  Generate again any controller that has interfaces.
- **Conditions compare an analog input in its engineering units.** In Structured Text, a threshold, a
  totalizer, an advanced controller's input and the SCADA copy read the value before the scaling:
  with a raw range up to 27648 for 0 to 100 %, `LT > 80` held from 0.3 % on. 1.0.0 has this fault, and
  the simulation did not show it. An input whose two ranges are equal, the default, is not affected.
  If you wrote thresholds in raw units to work around it, write them in engineering units; then
  **generate the whole controller again.**
- **A logarithmic scale no longer takes the logarithm of 0**, on which some controllers stop. An
  output that nothing commands is at 0, so it happened at every start. A value of 0 or less, or a
  range that starts there, now gives the low end of the scale. `sigma validate` and `sigma generate`
  print a note for such a range, which is the default one: give it a minimum above 0.
- **An output goes off when its equipment module moves to a state that does not command it.** In
  Structured Text it kept its last command, so an inlet opened by `filling` stayed open in a
  `draining` that names only the outlet. 1.0.0 has this fault. An output now is off, or at 0, in
  every state that does not command it, as the simulation has always shown. **Generate the whole
  controller again**, and check any sequence that relied on an output staying on from one state to
  the next: command it in both.
- **An interlock on an analog output reaches the PLC.** The model accepted it and the simulation
  applied it, but the Structured Text left it out without a word, so the output went on. 1.0.0 has
  this fault. The generated block now holds the output at 0 while the interlock blocks it, and the
  I/O list names its condition. **If any of your analog outputs has an interlock, generate the
  controller again.** An interlock on an input does nothing, and a note now says so.

## 1.0.0

The first public release. It needs JDK 17 or later.

- **The model**: ISA-88 process cells, units, equipment and control modules, classes and
  instances, phases, conditions, controllers and the interfaces between them, with a validator
  that reports every error at once.
- **The Scala DSL** to author a project, and project folders stored as versioned JSON, with XML
  and Scala exports.
- **Code generation**: IEC 61131-3 Structured Text with its OPC tag list, a Markdown
  specification, and the project as Scala source. Structured Text edited outside SIGMA can be
  read back into the project.
- **Simulation** of every unit of a cell on one clock, with scenarios that pass or fail, behind
  an OPC UA server.
- **The web interface** to edit, simulate and monitor a project from the browser.
- **The command line**, `sigma.jar`, with an interactive mode.
- **OPC UA and Modbus TCP clients** as libraries of their own, `sigma-signals` and `sigma-comm`,
  usable without the model.

The modules are under the AGPL-3.0, `sigma-signals` and `sigma-comm` under the GPL-3.0. The code
SIGMA generates is yours, under terms of your choice.
