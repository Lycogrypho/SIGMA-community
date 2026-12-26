package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.{CM_CV, CM_M2S, CM_MFD, CM_V2S, ControlModule, CmType, PrimitiveCM, Tag}
import scala.util.matching.Regex

/** A mapping rule: DXF block names that match [[pattern]] (tested against the
  * uppercased block name via `Regex.matches`) are turned into a [[it.grypho.scala.sigma.core.behavior.ControlModule ControlModule]]
  * by calling [[factory]] with `(tag, description)` strings.
  */
case class SymbolRule(pattern: Regex, label: String, factory: (String, String) => ControlModule)

/** Default P&ID symbol-to-CM-type mapping.
  *
  * Rules are evaluated in order; the **first** matching rule wins.  Block names
  * are uppercased before matching so the patterns need not account for case.
  *
  * Composite CM sub-tags are derived by appending a role suffix to the
  * instrument tag (e.g. tag `XV-01` → `XV-01_OPEN` / `XV-01_CLOSED_FB`).
  * These names follow a common ISA-5.1 convention and can be renamed after import.
  */
object PidSymbolMap:

  val default: Vector[SymbolRule] = Vector(

    SymbolRule(
      ".*CONTROL.*VALVE.*|.*CTRL.*VALVE.*".r,
      "Control Valve (AO+AI)",
      (tag, desc) => CM_CV(Tag(s"${tag}_CMD"), Tag(s"${tag}_POS"), desc)
    ),

    SymbolRule(
      ".*VALVE.*|.*XV.*|.*HV.*|.*MV.*".r,
      "Two-States Valve (DO+DI)",
      (tag, desc) => CM_V2S(Tag(s"${tag}_OPEN"), Tag(s"${tag}_CLOSED_FB"), desc)
    ),

    SymbolRule(
      ".*VFD.*".r,
      "VFD Motor (AO+AI)",
      (tag, desc) => CM_MFD(Tag(s"${tag}_SPEED_CMD"), Tag(s"${tag}_SPEED_FB"), desc)
    ),

    SymbolRule(
      ".*PUMP.*|.*MOTOR.*".r,
      "Two-States Motor (DO+DI)",
      (tag, desc) => CM_M2S(Tag(s"${tag}_RUN_CMD"), Tag(s"${tag}_RUN_FB"), desc)
    ),

    SymbolRule(
      ".*TEMP.*|.*THERM.*|^TT.*|^TE.*".r,
      "Temperature (AI)",
      (tag, desc) => PrimitiveCM(CmType.AI, Tag(tag), desc)
    ),

    SymbolRule(
      ".*LEVEL.*|^LT.*|^LE.*".r,
      "Level (AI)",
      (tag, desc) => PrimitiveCM(CmType.AI, Tag(tag), desc)
    ),

    SymbolRule(
      ".*PRESS.*|^PT.*|^PE.*".r,
      "Pressure (AI)",
      (tag, desc) => PrimitiveCM(CmType.AI, Tag(tag), desc)
    ),

    SymbolRule(
      ".*FLOW.*|^FT.*|^FE.*".r,
      "Flow (AI)",
      (tag, desc) => PrimitiveCM(CmType.AI, Tag(tag), desc)
    ),

    // Catch-all: unknown symbol type → generic digital output
    SymbolRule(
      ".*".r,
      "Generic (DO)",
      (tag, desc) => PrimitiveCM(CmType.DO, Tag(tag), desc)
    )
  )

  /** Returns the [[it.grypho.scala.sigma.core.behavior.ControlModule ControlModule]] produced by the first rule whose pattern
    * matches `blockName` (uppercased, full-string match).
    *
    * Falls back to the last rule (catch-all) if nothing else matches —
    * the default set always ends with `".*"` so this path is only reached
    * when a custom `rules` list lacks a catch-all. */
  def resolve(
      blockName:   String,
      tag:         String,
      description: String,
      rules:       Vector[SymbolRule] = default
  ): ControlModule =
    val upper = blockName.toUpperCase
    rules
      .find(r => r.pattern.matches(upper))
      .getOrElse(rules.last)
      .factory(tag, description)
