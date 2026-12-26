package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.core.behavior.{AcContract, AcRecord, AcSection}
import it.grypho.scala.sigma.hmicore.{SimAcNode, SimAcRequest}
import it.grypho.scala.sigma.runtime.AcRecordState

/** SIGMA F_0097 — each `CM_AC` of a run's unit as the simulation panel's faceplate shows it, built
  * from the records the run's scan leaves (`RuntimeValueSource.acRecords`). Every code becomes
  * its label here, from the vendored contract's lists (`AcContract.codes`), so the browser
  * retypes none and a code the contract does not list says so. */
private[hmi] object AcFaceplate:

  /** Code `code` of the contract's list `list`, by name; `code <n>` for one it does not list. */
  def label(list: String, code: Int): String =
    AcContract.codes(list).collectFirst { case (`code`, name) => name }.getOrElse(s"code $code")

  /** The record's faults, by member name: every `Fault_*` of its status. */
  private val faultMembers: Vector[String] =
    AcRecord.scalars.filter(m => m.section == AcSection.Status && m.pattern.startsWith("Fault_")).map(_.pattern)

  /** The latched fault an action from the ACA's own page raises (the contract's event 18). */
  private val PageAction = "Fault_PageAction"

  /** Each controller of `records`, by tag. */
  def nodes(records: Map[String, AcRecordState]): Vector[SimAcNode] =
    records.toVector.sortBy(_._1).map(node)

  def node(tag: String, r: AcRecordState): SimAcNode =
    def int(m: String) = r(m).round.toInt
    SimAcNode(
      tag          = tag,
      active       = r.flag(AcRecord.Active),
      mode         = label("mode", int("Mode")),
      station      = label("station", int("Station")),
      acaMode      = label("mode", int("Status_Mode")),
      acaStation   = label("station", int("Status_Station")),
      phase        = label("phase", int("Status_Phase")),
      refusal      = label("refusal", int("Status_Refusal")),
      ready        = r.flag("Status_Ready"),
      modelVersion = int("Model_Version"),
      modelFitness = r("Model_Fitness"),
      bestVersion  = int("Best_Version"),
      bestFitness  = r("Best_Fitness"),
      autotune     = SimAcRequest(int("Autotune_Request"), int("Autotune_Answered"), label("result", int("Autotune_Result"))),
      restore      = SimAcRequest(int("Restore_Request"), int("Restore_Answered"), label("result", int("Restore_Result"))),
      event        = label("event", int("Event_Code")),
      eventCount   = int("Event_Count"),
      pageAction   = r.flag(PageAction),
      faults       = faultMembers.filter(r.flag).map(_.stripPrefix("Fault_"))
    )
