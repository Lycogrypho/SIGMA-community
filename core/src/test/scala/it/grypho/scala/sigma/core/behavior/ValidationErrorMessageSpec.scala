package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import scala.compiletime.constValue
import scala.deriving.Mirror

/** Covers [[ValidationError.message]], the single core-side renderer introduced in
  * SIGMA §2.12 to replace the two hand-maintained exhaustive matches in `cli/Validate`
  * and `hmi/ProjectMutations`.
  *
  * Exhaustiveness is already a compile error, so what these tests add is the part
  * the compiler cannot check: that each case renders *its own* fields.  Every
  * fixture below uses sentinel values unique across the whole table, so a
  * copy-paste that interpolates the wrong field, or drops one, fails here.
  */
class ValidationErrorMessageSpec extends AnyFunSpec with Matchers:

  import ValidationError.*

  /** `(error, every sentinel that must appear in its message)`.
    *
    * Sentinels are deliberately unlike real model names: a message that happened
    * to contain a plausible word would not prove the field was interpolated.
    */
  val cases: List[(ValidationError, List[String])] = List(
    UnknownCondition("LOC-01", "COND-A")                  -> List("LOC-01", "COND-A"),
    UnknownParameter("LOC-02", "PARAM-A")                 -> List("LOC-02", "PARAM-A"),
    UnknownControlModule("LOC-03", "TAG-A")               -> List("LOC-03", "TAG-A"),
    UnknownEquipmentModule("LOC-04", "EMID-A")            -> List("LOC-04", "EMID-A"),
    UnknownState("LOC-05", "EMID-B", "STATE-A")           -> List("LOC-05", "EMID-B", "STATE-A"),
    UnknownSubStatus("LOC-06", "SUB-A")                   -> List("LOC-06", "SUB-A"),
    UnknownOuterStateKey("LOC-07", "KEY-A")               -> List("LOC-07", "KEY-A"),
    // SIGMA F_0143 — the controller whose map lacks or holds the entry.
    UnboundTag("TAG-B", "CTRL-61")                        -> List("TAG-B", "CTRL-61"),
    OrphanAddress("TAG-C", "CTRL-62")                     -> List("TAG-C", "CTRL-62"),
    InvalidConditionParameter("LOC-08", "COND-B", "REASON-A")
                                                          -> List("LOC-08", "COND-B", "REASON-A"),
    UnknownUnitClass("LOC-09", "UCLASS-A")                -> List("LOC-09", "UCLASS-A"),
    UnknownEmClass("LOC-10", "ECLASS-A")                  -> List("LOC-10", "ECLASS-A"),
    UnboundEmSlot("LOC-11", "SLOT-A")                     -> List("LOC-11", "SLOT-A"),
    UnresolvedSlotTag("LOC-12", "$SLOT-B")                -> List("LOC-12", "$SLOT-B"),
    UnknownOverrideParameter("LOC-13", "OVR-A")           -> List("LOC-13", "OVR-A"),
    BoundEmHasInlineData("LOC-40", "states")              -> List("LOC-40", "states"),
    UnknownTimer("LOC-14", "TIMER-A")                     -> List("LOC-14", "TIMER-A"),
    UnknownCmConfigField("LOC-15", "FIELD-A")             -> List("LOC-15", "FIELD-A"),
    // SIGMA F_0010 — the field, and for a reference what it names and why that fails.
    MissingCmConfigText("LOC-50", "FIELD-50")             -> List("LOC-50", "FIELD-50"),
    InvalidScopeName("WHAT-53", "NAME-53")                -> List("WHAT-53", "NAME-53"),
    InvalidCmConfigValue("LOC-52", "FIELD-52", 52.5, "REASON-52")
                                                          -> List("LOC-52", "FIELD-52", "52.5", "REASON-52"),
    InvalidCmConfigRef("LOC-51", "FIELD-51", "VALUE-51", "REASON-51")
                                                          -> List("LOC-51", "FIELD-51", "VALUE-51", "REASON-51"),
    InvalidEmId("LOC-16", "BAD/ID-A")                     -> List("LOC-16", "BAD/ID-A"),
    // SIGMA F_0142
    InvalidCmTag("LOC-60", "BAD/CMTAG")                   -> List("LOC-60", "BAD/CMTAG"),
    DuplicateInnerEmId("LOC-17", "DUP-A")                 -> List("LOC-17", "DUP-A"),
    // Sentinel is "depth 3", not "3": a bare digit occurs inside other sentinels
    // ("LOC-03") and would make the foreign-sentinel check below fire spuriously.
    EmNestingTooDeep("PATH-A/X/Y", 3)                     -> List("PATH-A/X/Y", "depth 3"),
    UnknownEmRef("LOC-18", "REF-A/INNER")                 -> List("LOC-18", "REF-A/INNER"),
    // SIGMA F_0074 — the path and the parent the author must edit instead.
    PhaseCommandsInnerEm("LOC-40", "PATH-B/INNER", "PARENT-A") -> List("LOC-40", "PATH-B/INNER", "PARENT-A"),
    NotAChildEm("LOC-41", "EMID-D", "CHILD-A")           -> List("LOC-41", "EMID-D", "CHILD-A"),
    IncompatibleChildParameterRange("LOC-42", "FROM-A", "TO-A", "DETAIL-A")
                                                          -> List("LOC-42", "FROM-A", "TO-A", "DETAIL-A"),
    UnknownInnerEmParam("LOC-19", "EMID-C", "PARAM-B")    -> List("LOC-19", "EMID-C", "PARAM-B"),
    UnknownCellClass("LOC-20", "CCLASS-A")                -> List("LOC-20", "CCLASS-A"),
    NameCollision("LOC-21", "NORM-A", List("NAME-A", "NAME-B"))
                                                          -> List("LOC-21", "NORM-A", "NAME-A", "NAME-B"),
    UnknownPhaseTarget("LOC-22", "PHASE-A")               -> List("LOC-22", "PHASE-A"),
    // The whole path, not just one participant: naming a single condition would
    // not tell the operator which link to break (M35.3).
    ConditionCycle("LOC-23", Vector("COND-A", "COND-B", "COND-A"))
      -> List("LOC-23", "COND-A", "COND-B"),
    ConditionTooLarge("LOC-53", "COND-53", "REASON-53")   -> List("LOC-53", "COND-53", "REASON-53"),
    NonFiniteNumber("LOC-54", "FIELD-54", "VALUE-54")     -> List("LOC-54", "FIELD-54", "VALUE-54"),
    // M42.16b — the near-miss names the reserved spelling, so the fix is in the message.
    ReservedConditionNearMiss("LOC-24", "COND-NEAR", "equipmentBlocked")
      -> List("LOC-24", "COND-NEAR", "equipmentBlocked", "Status.EquipmentBlocked"),
    ReservedConditionReadsTimer("LOC-25", "COND-RES", "TIMER-A")
      -> List("LOC-25", "COND-RES", "TIMER-A"),
    // SIGMA F_0004 — the range is in the message, so the fix is visible without opening the model.
    ParameterInitialOutOfRange("LOC-26", "PARAM-26", 95.0, 20.0, 90.0)
      -> List("LOC-26", "PARAM-26", "95.0", "20.0..90.0"),
    // The fix — qualifying with the EM — is spelled out with the parameter's own name.
    PhaseParameterOutsidePhase("LOC-27", "COND-27", "PARAM-27")
      -> List("LOC-27", "COND-27", "PARAM-27", "<emId>.PARAM-27"),
    PhaseParameterNotDeclared("LOC-28", "COND-28", "PHASE-28", "PARAM-28")
      -> List("LOC-28", "COND-28", "PHASE-28", "PARAM-28"),
    // The expected shape is quoted verbatim, so the message says what the brand
    // wants rather than only that the address is wrong (M36.5).
    InvalidIoAddress("TAG-24", "ADDR-24", "SHAPE-24", "CTRL-63")
      -> List("TAG-24", "ADDR-24", "SHAPE-24", "CTRL-63"),
    // M37.3 — phase parameters and their wiring into EM parameters.
    DuplicateParameter("LOC-25", "PARAM-C")               -> List("LOC-25", "PARAM-C"),
    UnknownPhaseParameter("LOC-26", "PARAM-D")            -> List("LOC-26", "PARAM-D"),
    UnknownEmParameter("LOC-27", "EMID-D", "PARAM-E")     -> List("LOC-27", "EMID-D", "PARAM-E"),
    // Both ends *and* the detail: a range message that named only one of them
    // would leave the reader to work out which side to widen.
    IncompatibleParameterRange("LOC-28", "PARAM-F", "PARAM-G", "DETAIL-28")
      -> List("LOC-28", "PARAM-F", "PARAM-G", "DETAIL-28"),
    // M38.6 — a scenario names its own subject, so the message leads with it
    // rather than with a location.
    InvalidScenario("SCEN-29", "REASON-29")               -> List("SCEN-29", "REASON-29"),
    // M42.11 — a mode names itself, since a mode is project-wide and has no
    // location to blame.
    InvalidUnitMode("MODE-41", "REASON-41")               -> List("MODE-41", "REASON-41"),
    // ...but its guard does have one: the unit whose catalog could not resolve it,
    // which is the whole reason this is separate from InvalidUnitMode (M42.11).
    UnknownModeGuard("MODE-42", "CMD-42", "LOC-42", "COND-42")
      -> List("MODE-42", "CMD-42", "LOC-42", "COND-42"),
    // SIGMA F_0048 — the controller layout.
    UnknownController("LOC-43", "CTRL-43")                 -> List("LOC-43", "CTRL-43"),
    ControllerCollision("CTRL-44", "REASON-44")            -> List("CTRL-44", "REASON-44"),
    CrossControllerReference("LOC-45", "TAG-45", "REASON-45") -> List("LOC-45", "TAG-45", "REASON-45"),
    // SIGMA F_0179 — both spellings and what each member mirrors.
    ScadaMemberCollision("LOC-52", "BLOCK-52", List("NAME-52A", "NAME-52B"), List("SRC-52A", "SRC-52B"))
      -> List("LOC-52", "BLOCK-52", "NAME-52A", "NAME-52B", "SRC-52A", "SRC-52B"),
    // SIGMA F_0056 — interfaces.
    InvalidControllerId("CTRL-46", "ID-46", "REASON-46")   -> List("CTRL-46", "ID-46", "REASON-46"),
    InterfaceProblem("IFACE-47", "REASON-47")              -> List("IFACE-47", "REASON-47"),
    // SIGMA F_0014 — parameter kinds.
    ParameterKindError("LOC-48", "PARAM-48", "REASON-48")  -> List("LOC-48", "PARAM-48", "REASON-48"),
    InvalidCommandValue("LOC-49", "TAG-49", "REASON-49")   -> List("LOC-49", "TAG-49", "REASON-49"),
    // SIGMA F_0095 — advanced controllers.
    AdvancedControllerProblem("LOC-50", "REASON-50")       -> List("LOC-50", "REASON-50"),
    // SIGMA F_0109 - a controller's connection data.
    ConnectionProblem("CTRL-51", "REASON-51")              -> List("CTRL-51", "REASON-51")
  )

  describe("ValidationError.message"):

    it("renders every field of every case"):
      cases.foreach: (err, sentinels) =>
        withClue(s"${err.productPrefix}: "):
          sentinels.foreach(s => err.message should include(s))

    it("never renders an empty message or a stray null"):
      cases.foreach: (err, _) =>
        withClue(s"${err.productPrefix}: "):
          err.message.trim should not be empty
          err.message should not include "null"

    // Guards against cross-wiring: a case that interpolated a neighbour's field
    // would still pass the per-case check above if that neighbour's sentinel
    // happened to be present, so assert no message carries a foreign sentinel.
    it("renders no sentinel belonging to another case"):
      val allSentinels = cases.flatMap(_._2).distinct
      cases.foreach: (err, own) =>
        val foreign = allSentinels.filterNot(own.contains)
        withClue(s"${err.productPrefix} — '${err.message}' leaks a foreign sentinel: "):
          foreign.filter(err.message.contains) shouldBe empty

    // The compiler already forces a new case to be *handled* by `message`; this
    // forces it to be *tested*.  The count comes from the enum's `Mirror.SumOf`,
    // resolved at compile time — reflection is no use here, because Scala 3 does
    // not emit the JVM `PermittedSubclasses` attribute for an enum.
    it("covers every case of the enum"):
      val mirror   = summon[Mirror.SumOf[ValidationError]]
      val declared = constValue[Tuple.Size[mirror.MirroredElemTypes]]
      withClue("a ValidationError case is missing from this spec's `cases` table: "):
        cases.map(_._1.productPrefix).distinct should have size declared

  describe("Validate.MaxEmDepth"):

    it("is the value quoted in the nesting-limit message"):
      EmNestingTooDeep("a/b/c", 3).message should include(s"max ${Validate.MaxEmDepth}")
