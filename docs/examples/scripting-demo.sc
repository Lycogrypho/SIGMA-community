//> using scala 3.9.0
//> using repository ivy2Local
//> using dep it.grypho.scala.sigma::sigma-dsl:0.0.0-LOCAL
//> using dep it.grypho.scala.sigma::sigma-generators-iec:0.0.0-LOCAL
//> using dep it.grypho.scala.sigma::sigma-generators-docs:0.0.0-LOCAL
//> using dep it.grypho.scala.sigma::sigma-persistence:0.0.0-LOCAL

// SIGMA used as a plain library from a Scala CLI script (SIGMA DesignNotes §5.20).
//
// The build's version is derived from git and moves with every commit (SIGMA F_0018),
// so publish the checkout under a fixed local version the lines above can name:
//
//   sbt 'set ThisBuild / version := "0.0.0-LOCAL"' publishLocal   # once, in the checkout
//   scala-cli run docs/examples/scripting-demo.sc
//
// Nothing SIGMA-specific is needed beyond the four `using dep` lines: no
// embedded interpreter, no plugin, no classpath wiring.

import it.grypho.scala.sigma.dsl.*
import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.generators.{StGenerator, MarkdownGenerator}

// ── build a project with the DSL ─────────────────────────────────────────────

val tank = equipmentModule("EM-01", "Feed tank")(
  parameters(parameter("setpoint", "degC", 0.0, 120.0)),
  controls(
    ai(Tag("LT-01"), "Level transmitter"),
    dOut(Tag("XV-01"), "Inlet valve")
  ),
  states(
    state("Idle")(),
    state("Filling")(command(cm(Tag("XV-01")), "Open", cmdLiteral(1.0)))
  )
)

val unit = processUnit("U-01", "Mix tank")(
  conditions      = conditionCatalog(),
  equipment       = Vector(tank),
  phases          = phases(PhaseModelKind.StateMachine)(
    phase("Fill")(
      execute(device(emRef("EM-01"), stateRef("Filling"))),
      aborting(device(emRef("EM-01"), stateRef("Idle")))
    )
  )
)

val project = SigmaProject(cells = Vector(processCell("cell1", "Primary")(unit)))

// ── validate ─────────────────────────────────────────────────────────────────

Validate.processCell(project.cells.head) match
  case Left(errors) =>
    errors.foreach(e => println(s"INVALID: ${e.message}"))
    sys.exit(1)
  case Right(_) =>
    println(s"valid: ${project.cells.head.units.size} unit(s)")

// ── generate ─────────────────────────────────────────────────────────────────

val st = StGenerator.generate(project)
val md = MarkdownGenerator.generate(project)

println(s"StGenerator      -> ${st.size} files")
st.foreach(f => println(s"   ${f.path}  (${f.content.linesIterator.size} lines)"))
println(s"MarkdownGenerator-> ${md.size} files")

// Batch generation across many projects — the SIGMA §4.2 use case — is now just a
// `for` loop over this script's body.
