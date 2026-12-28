package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.{CompositeCm, EquipmentModule, PrimitiveCM, ProcessCell}

/** The words Structured Text keeps for itself, refused where a model's name would stand alone
  * as an identifier (F_0016).
  *
  * A PLC compiler ignores case, so `time` is `TIME`. Most names are written with a prefix or a
  * suffix (`STATE_time`, `FB_Phase_U1_time`) and may be any of these; [[check]] covers only the
  * ones written bare. In this backend alone, since what is reserved is the language's own.
  */
private[generators] object StReservedWords:

  /** Keywords, elementary types, and the operators and standard functions CODESYS reserves. The
    * Instruction List operators (`LD`, `ST`, `S`, `R`, …) are left out: Structured Text has none. */
  val all: Set[String] =
    """ACTION ARRAY AT BY CASE CONFIGURATION CONSTANT DO ELSE ELSIF END_ACTION END_CASE END_CONFIGURATION
      |END_FOR END_FUNCTION END_FUNCTION_BLOCK END_IF END_PROGRAM END_REPEAT END_RESOURCE END_STRUCT
      |END_TYPE END_VAR END_WHILE EXIT FALSE FOR FUNCTION FUNCTION_BLOCK IF OF PERSISTENT POINTER PROGRAM
      |READ_ONLY READ_WRITE REPEAT RESOURCE RETAIN RETURN STRUCT TASK THEN TO TRUE TYPE UNTIL VAR VAR_ACCESS
      |VAR_CONFIG VAR_CONSTANT VAR_EXTERNAL VAR_GLOBAL VAR_INPUT VAR_IN_OUT VAR_OUTPUT VAR_TEMP WHILE WITH
      |BOOL BYTE DATE DATE_AND_TIME DINT DT DWORD INT LINT LREAL LTIME LWORD REAL SINT STRING TIME
      |TIME_OF_DAY TOD UDINT UINT ULINT USINT WORD WSTRING
      |ABS ACOS ADD ADR AND ASIN ATAN BITADR COS DIV EQ EXP EXPT GE GT INDEXOF LE LN LOG LT MAX MIN MOD
      |MOVE MUL MUX NE NOT OR ROL ROR SEL SHL SHR SIN SIZEOF SQRT SUB TAN TRUNC XOR""".stripMargin.split("\\s+").toSet

  /** Refuses the names of `cell` that are written bare and are reserved: a module's tags, a tag
    * only a condition reads, an equipment module inside another, a phase's parameters, and an
    * equipment module's parameters its block takes as inputs. */
  def check(cell: ProcessCell): Unit =
    val ofUnits = cell.units.flatMap { u =>
      val wired = ParamVars.wiredParams(u)
      EquipmentModule.tree(u.equipmentModules).flatMap { (path, em) =>
        em.equipmentModules.map("equipment module" -> _.id) ++
          ParamVars.emInputs(em, wired.getOrElse(path, Set.empty)).map("parameter" -> _) ++
          em.controlModules.flatMap {
            case p: PrimitiveCM => Vector(p.tag.value)
            case c              => CompositeCm.channels(c).map(_.tag.value)
          }.map("tag" -> _)
      } ++ u.phases.phases.flatMap(_.parameters.map("parameter" -> _.name))
    }
    val bad = (ofUnits ++ TagReads.conditionOnly(cell).map((t, _) => "tag" -> t))
      .filter((_, n) => all(PlcIdentifiers.ident(n).toUpperCase(java.util.Locale.ROOT))).distinct
    if bad.nonEmpty then
      throw IllegalArgumentException(
        s"${bad.map((what, n) => s"$what '$n'").mkString(", ")} in cell '${cell.name}' is a word " +
          "Structured Text reserves, in any case: rename it")
