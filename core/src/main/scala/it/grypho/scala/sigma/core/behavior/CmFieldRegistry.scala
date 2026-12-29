package it.grypho.scala.sigma.core.behavior

/** PLC data type of a CM Config field — governs how the value is emitted in generated code. */
enum CmFieldType:
  /** `DInt` is a count (SIGMA F_0010): Logix has no unsigned type, and a `DINT` of seconds lasts 68 years. */
  case Real, Bool, UInt, Int, DInt

  /** Why a field of this type cannot hold `value`, if it cannot (F_0028): the generated literal would
    * not compile, or would be another number. A `Bool` holds any, as every backend reads nonzero as
    * `TRUE`. A value that is no number is `FiniteNumbers`' to report. */
  def refusal(value: Double): Option[String] =
    def whole(plc: String, min: Long, max: Long) =
      Option.when(!value.isWhole || value < min || value > max)(s"$plc holds a whole number from $min to $max")
    if value.isNaN || value.isInfinite then None
    else this match
      case Bool => None
      case Real => Option.when(value.abs > Float.MaxValue)(s"a REAL holds at most ${Float.MaxValue}")
      case UInt => whole("a UINT", 0, 65535)
      case Int  => whole("an INT", Short.MinValue, Short.MaxValue)
      case DInt => whole("a DINT", scala.Int.MinValue, scala.Int.MaxValue)

/** Descriptor of a single Config_* field in a primitive CM UDT. */
final case class CmFieldDef(name: String, plcType: CmFieldType, default: Double)

/** What a text configuration field names (SIGMA F_0010; SIGMA DesignNotes §5.63). */
enum CmTextRef:
  /** A state of the equipment module that holds the control module. */
  case EmState
  /** A control module of the same unit, of one of `types`. */
  case Module(types: Set[CmType])

/** A text configuration field: design-time, read by the generator and `Validate`, never by the
  * PLC — so it is no UDT member. `required` fields must be set for the module to validate.
  *
  * @param wires the record member the generator feeds from what the field names, before each
  *              FB call: an EM state's `State = <index>`, a module's `Val_Eff` — the one rule
  *              of an internal module's input, which every backend spells (SIGMA DesignNotes §5.63)
  */
final case class CmTextField(name: String, refers: CmTextRef, wires: String, required: Boolean = true)

/** The authoritative registry of numeric/boolean Config_* fields for each [[CmType]].
  *
  * String fields (Config_Tag, Config_Desc, Config_ChannelAddr, Config_Unit) are excluded
  * because they are auto-generated from the SIGMA model; they must not appear in
  * [[PrimitiveCM.configParams]].
  *
  * All callers (Validate, generators, CmExecutor, HMI) share this single source.
  */
object CmFieldRegistry:

  val fields: Map[CmType, Vector[CmFieldDef]] = Map(
    CmType.DO -> Vector(
      CmFieldDef("Config_Invert",        CmFieldType.Bool, 0.0),
      CmFieldDef("Config_AlmOn",         CmFieldType.Bool, 1.0),
      CmFieldDef("Config_DiagInterlock", CmFieldType.Bool, 0.0),
      CmFieldDef("Config_AlmClass",      CmFieldType.Int,  1.0)
    ),
    CmType.DI -> Vector(
      CmFieldDef("Config_Invert",        CmFieldType.Bool, 0.0),
      CmFieldDef("Config_AlmOn",         CmFieldType.Bool, 1.0),
      CmFieldDef("Config_AlmPersist",    CmFieldType.Bool, 0.0),
      CmFieldDef("Config_AlmInterlock",  CmFieldType.Bool, 0.0),
      CmFieldDef("Config_DiagInterlock", CmFieldType.Bool, 0.0),
      CmFieldDef("Config_AlmClass",      CmFieldType.Int,  1.0)
    ),
    CmType.AO -> Vector(
      CmFieldDef("Config_Min",            CmFieldType.Real, 0.0),
      CmFieldDef("Config_Max",            CmFieldType.Real, 100.0),
      CmFieldDef("Config_MinOut",         CmFieldType.Real, 0.0),
      CmFieldDef("Config_MaxOut",         CmFieldType.Real, 100.0),
      CmFieldDef("Config_LinearScale",    CmFieldType.Bool, 1.0),
      CmFieldDef("Config_AlmOn",          CmFieldType.Bool, 1.0),
      CmFieldDef("Config_DiagInterlock",  CmFieldType.Bool, 0.0),
      CmFieldDef("Config_RangeInterlock", CmFieldType.Bool, 0.0),
      CmFieldDef("Config_AlmClass",       CmFieldType.Int,  1.0)
    ),
    CmType.AI -> Vector(
      CmFieldDef("Config_MinRaw",      CmFieldType.Real, 0.0),
      CmFieldDef("Config_MaxRaw",      CmFieldType.Real, 100.0),
      CmFieldDef("Config_MinAct",      CmFieldType.Real, 0.0),
      CmFieldDef("Config_MaxAct",      CmFieldType.Real, 100.0),
      CmFieldDef("Config_LinearScale", CmFieldType.Bool, 1.0),
      CmFieldDef("Config_AlmOn",       CmFieldType.Bool, 1.0),
      CmFieldDef("Config_AlmClass",    CmFieldType.Int,  1.0),
      CmFieldDef("Config_LL",          CmFieldType.Real, 0.0),
      CmFieldDef("Config_L",           CmFieldType.Real, 10.0),
      CmFieldDef("Config_H",           CmFieldType.Real, 90.0),
      CmFieldDef("Config_HH",          CmFieldType.Real, 100.0),
      CmFieldDef("Config_LLDelay",     CmFieldType.UInt, 0.0),
      CmFieldDef("Config_LDelay",      CmFieldType.UInt, 0.0),
      CmFieldDef("Config_HDelay",      CmFieldType.UInt, 0.0),
      CmFieldDef("Config_HHDelay",     CmFieldType.UInt, 0.0),
      CmFieldDef("Config_LLDeadband",  CmFieldType.Real, 0.0),
      CmFieldDef("Config_LDeadband",   CmFieldType.Real, 0.0),
      CmFieldDef("Config_HDeadband",   CmFieldType.Real, 0.0),
      CmFieldDef("Config_HHDeadband",  CmFieldType.Real, 0.0),
      CmFieldDef("Config_Enable_LL",   CmFieldType.Bool, 1.0),
      CmFieldDef("Config_Enable_L",    CmFieldType.Bool, 1.0),
      CmFieldDef("Config_Enable_H",    CmFieldType.Bool, 1.0),
      CmFieldDef("Config_Enable_HH",   CmFieldType.Bool, 1.0),
      CmFieldDef("Config_LLInterlock", CmFieldType.Bool, 0.0),
      CmFieldDef("Config_LInterlock",  CmFieldType.Bool, 0.0),
      CmFieldDef("Config_HInterlock",  CmFieldType.Bool, 0.0),
      CmFieldDef("Config_HHInterlock", CmFieldType.Bool, 0.0)
    ),
    // SIGMA F_0010 — the accumulators (SIGMA DesignNotes §5.42, §5.63). 0 means "none" for an interval
    // or a preset, as the templates read it.
    CmType.RunHour -> Vector(
      CmFieldDef("Config_MaintInterval", CmFieldType.DInt, 0.0),
      CmFieldDef("Config_AlmOn",         CmFieldType.Bool, 1.0),
      CmFieldDef("Config_AlmClass",      CmFieldType.Int,  1.0)
    ),
    CmType.Totalizer -> Vector(
      CmFieldDef("Config_RateTimeBase", CmFieldType.Real, 1.0),
      CmFieldDef("Config_LowCutoff",    CmFieldType.Real, 0.0),
      CmFieldDef("Config_Preset",       CmFieldType.Real, 0.0)
    ),
    CmType.Counter -> Vector(
      CmFieldDef("Config_Preset", CmFieldType.DInt, 0.0)
    )
  )

  def fieldNames(cmType: CmType): Set[String] =
    fields.getOrElse(cmType, Vector.empty).map(_.name).toSet

  /** Each type's text configuration fields (SIGMA F_0010), the one place they are declared. */
  val textFields: Map[CmType, Vector[CmTextField]] = Map(
    CmType.RunHour   -> Vector(CmTextField("Config_TriggerState", CmTextRef.EmState, wires = "Val_Input")),
    CmType.Totalizer -> Vector(CmTextField("Config_SourceTag", CmTextRef.Module(Set(CmType.AI)), wires = "Val_Rate")),
    CmType.Counter   -> Vector(CmTextField("Config_SourceTag", CmTextRef.Module(Set(CmType.DI, CmType.DO)), wires = "Val_Input"))
  )

  def textFieldsOf(cmType: CmType): Vector[CmTextField] = textFields.getOrElse(cmType, Vector.empty)

  /** `text` with each field that names a module renamed through `rename` — a slot tag to the tag
    * it is bound to, or back — and every other field as it was; a name `rename` does not know
    * is kept, for `Validate` to report (SIGMA F_0010). The one rule instantiation, promotion and
    * folding share, as they share the rewrite of a command's target. */
  def renameModuleRefs(cmType: CmType, text: Map[String, String], rename: String => Option[String]): Map[String, String] =
    renameModuleRefs(textFieldsOf(cmType), text, rename)

  /** As above, against `fields` — so the rule is testable before a type declares any. */
  private[behavior] def renameModuleRefs(
      fields: Vector[CmTextField], text: Map[String, String], rename: String => Option[String]
  ): Map[String, String] =
    val modules = fields.collect { case f if f.refers.isInstanceOf[CmTextRef.Module] => f.name }.toSet
    text.map((k, v) => k -> (if modules(k) then rename(v).getOrElse(v) else v))

  /** Returns the full config map for a CM: stored value if present, registry default otherwise. */
  def resolve(cmType: CmType, configParams: Map[String, Double]): Map[String, Double] =
    fields.getOrElse(cmType, Vector.empty).map { fd =>
      fd.name -> configParams.getOrElse(fd.name, fd.default)
    }.toMap
