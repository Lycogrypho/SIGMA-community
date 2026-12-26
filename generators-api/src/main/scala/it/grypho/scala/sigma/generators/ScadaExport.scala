package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.{AcContract, AcContractPort, ScadaAddresses, ScadaBlocks}
import it.grypho.scala.sigma.persistence.{ScadaPoints, SigmaProject}

/** What the four SCADA exports share (SIGMA F_0066): the SCADA blocks' members, controller by
  * controller — one connection each, to the controller's own server — and the quoting a CSV
  * field needs once a Siemens node id brings its quotes. */
private[generators] object ScadaExport:

  /** Each controller's server with its points, in project order. */
  def byController(project: SigmaProject): Vector[(ScadaAddresses.Server, Vector[ScadaAddresses.Point])] =
    val points   = ScadaPoints.all(project)
    val byServer = points.groupBy(_.server)   // SIGMA F_0191 — grouped once, each in point order
    points.map(_.server).distinct.map(s => s -> byServer(s))

  /** The note beside a controller's tag file: endpoint, namespace, what SIGMA could not know. */
  def note(dir: String, s: ScadaAddresses.Server): GeneratedFile =
    GeneratedFile(s"$dir/${s.controller}/connection.txt", ScadaAddresses.connectionNote(s))

  /** SIGMA F_0097 — the one wording every export marks a signed member with (`ScadaMember.signed`): a
    * change to it is an authorised operator's, signed with an audit-trail record. How the
    * product enforces it is the integrator's. */
  val Signed: String = "SIGMA:SIGNED"

  /** What a member mirrors, for a tag's description; a signed member's starts with [[Signed]],
    * so a description cut short (iFIX keeps 40 characters) still carries it. */
  def describe(p: ScadaAddresses.Point): String =
    val what = s"${ScadaEmit.describe(p.member.source)}${if p.writable then " (written by the SCADA)" else ""}"
    if p.member.signed then s"$Signed $what" else what

  /** SIGMA F_0097 — the contract's code lists a `CM_AC`'s SCADA rows carry: `Mode` and `Station` the
    * PLC writes, `Status_Phase`, `Status_Refusal`, `Event_Code` and the answers' results the ACA
    * does. The ACA's exit codes are its process's, never on the PLC. */
  val AcCodeLists: Vector[String] = Vector("mode", "station", "phase", "refusal", "event", "result")

  /** `<dir>/ac-codes.csv` — `list,code,name`, every code of [[AcCodeLists]] as the vendored
    * contract gives it (`AcContract.codes`), never retyped: what an integrator turns into the
    * product's alarm texts and labels. Only for a project with a configured `CM_AC`, and only with
    * a contract behind the port (SIGMA F_0160 step 5a). */
  def acCodes(dir: String, project: SigmaProject): Option[GeneratedFile] =
    Option.when(AcContractPort.current.present &&
        project.cells.exists(_.units.exists(u => ScadaBlocks.acTags(u).nonEmpty))) {
      val rows = AcCodeLists.flatMap(l => AcContract.codes(l).map((c, n) => s"$l,$c,${GeneratedText.csv(n)}\n"))
      GeneratedFile(s"$dir/ac-codes.csv", "list,code,name\n" + rows.mkString)
    }
