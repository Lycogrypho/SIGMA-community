package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*

/** A `CM_AC` record in a run: every
  * [[it.grypho.scala.sigma.core.behavior.AcRecord AcRecord]] member's value, by name; a member never set
  * holds its initial value. A flag is 0 or 1, as everywhere a run carries one. */
final case class AcRecordState(values: Map[String, Double] = Map.empty):
  def apply(name: String): Double = values.getOrElse(name, AcRecord.find(name).fold(0.0)(_.initial))
  def flag(name: String): Boolean = apply(name) != 0.0
  def set(name: String, v: Double): AcRecordState = copy(values = values.updated(name, v))
  def set(name: String, b: Boolean): AcRecordState = set(name, if b then 1.0 else 0.0)
  def setAll(kv: Iterable[(String, Double)]): AcRecordState = copy(values = values ++ kv)

/** One scan of a `CM_AC`, as its template runs it (SIGMA F_0096 step 8; SIGMA DesignNotes J.11) — the same
  * sections in the same order, so a run and a PLC agree member for member:
  *
  *  1. commands' rising edges: acknowledge, and each request counter advanced once;
  *  2. pacing: a heartbeat every second, every `Config_Ts` seconds the inputs latched and
  *     `Plc_Cycle` advanced;
  *  3. range checks of the inputs and CVs in use;
  *  4. the ACA's freshness and contract, and whether the controller is active;
  *  5. in the scan `Aca_Cycle` changes, the targets taken and — from the second such scan — a page
  *     action and an unasked model change latched (one that no answered request, learn or hybrid
  *     mode, parameter edit by the PLC or allowed tuning explains);
  *  6. each output's applied value: clamped, dead-banded and rate-limited while active, tracking
  *     its AO while not;
  *  7. the staged edit, checked and applied whole.
  *
  * A scan is one call; `tick` is the scan's `Tick_1s`. What [[wire]] writes before it is the
  * backends' wiring (`CmWiring`).
  */
object AcStep:

  private val N = AcContract.Capacity
  private def slots = 1 to N

  /** A record as a download leaves it: each member's initial value, then what `a` configures,
    * `checksum` being SIGMA F_0098's. */
  def initial(a: AcConfig, checksum: Int): AcRecordState =
    AcRecordState(AcRecord.members.map((n, m) => n -> m.initial).toMap ++ AcRecord.initial(a, checksum))

  /** The wiring before the scan: each input's live value from its AI, each CV's as its terms,
    * each output's AO value. `read` is a module's value by tag. */
  def wire(s: AcRecordState, a: AcConfig, read: Tag => Double): AcRecordState =
    val ins  = a.inputs.zipWithIndex.map((i, k) => s"Input${k + 1}_Live" -> read(i.source.tag))
    val live = ins.toMap
    val cvs  = AcRecord.terms(a).zipWithIndex.map((terms, k) =>
      s"Cv${k + 1}_Live" -> terms.map((w, slot) => w * live.getOrElse(s"Input${slot}_Live", 0.0)).sum)
    val outs = a.outputs.zipWithIndex.map((o, k) => s"Output${k + 1}_AoValue" -> read(o.target.tag))
    s.setAll(ins ++ cvs ++ outs)

  def scan(s0: AcRecordState, tick: Boolean): AcRecordState =
    var s = s0
    def v(n: String)  = s(n)
    def f(n: String)  = s.flag(n)
    def put(n: String, x: Double | Boolean): Unit = x match
      case d: Double  => s = s.set(n, d)
      case b: Boolean => s = s.set(n, b)
    def edge(cmd: String, prev: String): Boolean =
      val e = f(cmd) && !f(prev)
      put(prev, f(cmd))
      put(cmd, false)
      e

    // 1 Commands
    val ack = edge("Commands_AlmAck", "Prev_AlmAck")
    if edge("Commands_Autotune", "Prev_Autotune") then put("Autotune_Request", v("Autotune_Request") + 1)
    if edge("Commands_Restore", "Prev_Restore") then put("Restore_Request", v("Restore_Request") + 1)

    // 2 Pacing
    var publish = false
    if tick then
      put("Plc_Heartbeat", v("Plc_Heartbeat") + 1)
      put("Pace_Elapsed", v("Pace_Elapsed") + 1)
      if v("Pace_Elapsed") >= v("Config_Ts") then
        put("Pace_Elapsed", 0.0)
        publish = true
    if publish then
      slots.foreach(n => put(s"Input${n}_Value", v(s"Input${n}_Live")))
      put("Plc_Cycle", v("Plc_Cycle") + 1)

    // 3 Range checks
    def outside(x: String, lo: String, hi: String) = v(x) < v(lo) || v(x) > v(hi)
    put("Fault_InputRange", slots.exists(n => n <= v("Config_Inputs") &&
      outside(s"Input${n}_Live", s"Input${n}_RangeLo", s"Input${n}_RangeHi")))
    put("Fault_CvRange", slots.exists(n => n <= v("Config_Cvs") &&
      outside(s"Cv${n}_Live", s"Cv${n}_RangeLo", s"Cv${n}_RangeHi")))

    // 4 The ACA
    val staleAfter = v("Config_StaleCycles") * v("Config_Ts")
    if v("Aca_Heartbeat") != v("Prev_AcaHeartbeat") then
      put("Prev_AcaHeartbeat", v("Aca_Heartbeat"))
      put("Stale_Elapsed", 0.0)
    else if tick && v("Stale_Elapsed") < staleAfter then put("Stale_Elapsed", v("Stale_Elapsed") + 1)
    val stale       = v("Stale_Elapsed") >= staleAfter
    val major       = v("Config_ContractMajor") * 100
    val contractBad = v("Aca_Contract") < major || v("Aca_Contract") >= major + 100
    val on          = v("Mode") != 0
    put("Fault_AcaStale", on && stale)
    put("Fault_Contract", on && !stale && contractBad)
    put("Fault_Refused", on && v("Status_Refusal") != 0)
    val active = on && v("Station") == 0 && !stale && !contractBad && v("Status_Refusal") == 0
    put("Status_Active", active)
    put("Val_Eff", active)

    // 5 What the ACA wrote
    if v("Aca_Cycle") != v("Prev_AcaCycle") then
      put("Prev_AcaCycle", v("Aca_Cycle"))
      slots.foreach(n => put(s"Output${n}_Taken", v(s"Output${n}_Target")))
      if f("Prev_Seen") then
        def event(code: Int) = v("Event_Count") != v("Prev_EventCount") && v("Event_Code") == code
        if event(18) then put("Fault_PageAction", true)
        val answered = v("Autotune_Answered") != v("Prev_AutotuneAnswered") || v("Restore_Answered") != v("Prev_RestoreAnswered")
        val learning = v("Status_Mode") == 1 || v("Status_Mode") == 3
        val asked    = answered || learning || event(19) || (event(12) && f("Adaptation_Allowed"))
        if v("Model_Version") != v("Prev_ModelVersion") && !asked then put("Fault_ModelUnasked", true)
      put("Prev_Seen", true)
      Seq("EventCount" -> "Event_Count", "ModelVersion" -> "Model_Version",
        "AutotuneAnswered" -> "Autotune_Answered", "RestoreAnswered" -> "Restore_Answered")
        .foreach((p, m) => put(s"Prev_$p", v(m)))
    if ack then
      put("Fault_PageAction", false)
      put("Fault_ModelUnasked", false)

    // 6 Outputs
    slots.foreach { n =>
      val o = s"Output$n"
      if active then
        val (lo, hi) = if v("Status_Phase") == 2 then (v(s"${o}_LearnLo"), v(s"${o}_LearnHi"))
                       else (v(s"${o}_RangeLo"), v(s"${o}_RangeHi"))
        val want  = math.min(math.max(v(s"${o}_Taken"), lo), hi)
        val delta = want - v(s"${o}_Applied")
        val band  = v(s"${o}_DeadBand")
        if delta > band || delta < -band then
          val rate = v(s"${o}_Rate")
          if rate <= 0.0 then put(s"${o}_Applied", want)
          else if tick then put(s"${o}_Applied", v(s"${o}_Applied") + math.min(math.max(delta, -rate), rate))
      else
        put(s"${o}_Applied", v(s"${o}_AoValue"))
        put(s"${o}_Taken", v(s"${o}_AoValue"))
    }

    // 7 The staged edit
    if f("Commands_ParamApply") && !f("Prev_ParamApply") then
      def e(n: String) = v(AcRecord.staged(n))
      def inside(x: String, lo: String, hi: String) = !(e(x) < e(lo) || e(x) > e(hi))
      val valid =
        slots.forall(n => e(s"Input${n}_RangeLo") < e(s"Input${n}_RangeHi")) &&
        slots.forall { n =>
          val c = s"Cv$n"
          e(s"${c}_RangeLo") < e(s"${c}_RangeHi") &&
            (!f(s"${c}_LearnLowerOn") || inside(s"${c}_LearnLower", s"${c}_RangeLo", s"${c}_RangeHi")) &&
            (!f(s"${c}_LearnUpperOn") || inside(s"${c}_LearnUpper", s"${c}_RangeLo", s"${c}_RangeHi")) &&
            (!(f(s"${c}_LearnLowerOn") && f(s"${c}_LearnUpperOn")) || e(s"${c}_LearnLower") < e(s"${c}_LearnUpper"))
        } &&
        slots.forall { n =>
          val o = s"Output$n"
          e(s"${o}_RangeLo") < e(s"${o}_RangeHi") && e(s"${o}_LearnLo") < e(s"${o}_LearnHi") &&
            e(s"${o}_LearnLo") >= e(s"${o}_RangeLo") && e(s"${o}_LearnHi") <= e(s"${o}_RangeHi") &&
            e(s"${o}_Rate") >= 0.0 && e(s"${o}_DeadBand") >= 0.0
        }
      if valid then
        AcRecord.members.collect { case (n, m) if m.section == AcSection.Parameters && n != "Param_Revision" => n }
          .foreach(n => put(n, e(n)))
        put("Param_Revision", v("Param_Revision") + 1)
        put("Fault_ParamRefused", false)
      else put("Fault_ParamRefused", true)
    put("Prev_ParamApply", f("Commands_ParamApply"))
    put("Commands_ParamApply", false)
    s
