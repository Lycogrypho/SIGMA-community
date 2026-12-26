package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.{
  ConditionCatalog, EquipmentModule, PhaseModelKind, Phases, ProcessCell, ProcessUnit
}
import it.grypho.scala.sigma.persistence.SigmaProject

/** Converts the entities extracted from an ASCII DXF P&ID drawing into a
  * partial [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]].
  *
  * Each INSERT entity becomes an [[it.grypho.scala.sigma.core.behavior.EquipmentModule EquipmentModule]] containing exactly one
  * [[it.grypho.scala.sigma.core.behavior.ControlModule]] whose type is inferred
  * from the block name via [[PidSymbolMap]].  All EMs are placed in a single
  * [[it.grypho.scala.sigma.core.behavior.ProcessUnit ProcessUnit]] ("U-01") — the operator is expected to re-group them after
  * import.  Phases are always empty; phase authoring is a manual step.
  *
  * Tag labels are resolved in priority order:
  *   1. First ATTRIB entity attached to the INSERT (group 1)
  *   2. Nearest TEXT / MTEXT entity within 50 drawing units (group 1 / 3)
  *   3. Auto-generated fallback `CM-AUTO-{n}` (n = 1-based insert index)
  *
  * Tag strings are sanitised: only letters, digits, `-`, and `_` are kept;
  * the result must be non-empty or the fallback is used.
  */
object PidImporter:

  def importDxf(
      content:  String,
      cellName: String,
      rules:    Vector[SymbolRule] = PidSymbolMap.default
  ): SigmaProject =
    val entities = DxfReader.read(content)
    val ems      = buildEms(entities, rules)
    val unit = ProcessUnit(
      id               = "U-01",
      role             = "Imported Unit",
      conditions       = ConditionCatalog(Map.empty),
      equipmentModules = ems,
      phases           = Phases(PhaseModelKind.StateMachine, Vector.empty)
    )
    val cell = ProcessCell(name = cellName, role = "Imported Cell", units = Vector(unit))
    SigmaProject(cells = Vector(cell))

  // ── Internals ─────────────────────────────────────────────────────────────

  private def buildEms(
      entities: Vector[DxfEntity],
      rules:    Vector[SymbolRule]
  ): Vector[EquipmentModule] =
    gatherInserts(entities).zipWithIndex.map { case ((insert, attribs), idx) =>
      // A value keeps its spaces (SIGMA F_0144); a block name is matched against the rules, so trimmed.
      val blockName    = insert.groups.get(2).map(_.trim).filter(_.nonEmpty).getOrElse("UNKNOWN")
      val (tag, desc)  = extractTagAndDesc(insert, attribs, entities, idx + 1)
      val cm           = PidSymbolMap.resolve(blockName, tag, desc, rules)
      EquipmentModule(id = tag, role = blockName, controlModules = Vector(cm))
    }

  /** Pairs each INSERT with its directly-following ATTRIBs (up to SEQEND).
    * If the INSERT has no group 66 = "1" flag, the attrib list is empty. */
  private def gatherInserts(
      entities: Vector[DxfEntity]
  ): Vector[(DxfEntity, Vector[DxfEntity])] =
    var result = Vector.empty[(DxfEntity, Vector[DxfEntity])]
    var i      = 0
    while i < entities.size do
      val e = entities(i)
      if e.entityType == "INSERT" then
        val hasAttribs = e.groups.get(66).map(_.trim).contains("1")
        if hasAttribs then
          var attribs = Vector.empty[DxfEntity]
          var j = i + 1
          while j < entities.size && entities(j).entityType != "SEQEND" do
            if entities(j).entityType == "ATTRIB" then attribs = attribs :+ entities(j)
            j += 1
          result = result :+ (e, attribs)
          i = j + 1 // advance past SEQEND
        else
          result = result :+ (e, Vector.empty)
          i += 1
      else
        i += 1
    result

  private def extractTagAndDesc(
      insert:  DxfEntity,
      attribs: Vector[DxfEntity],
      all:     Vector[DxfEntity],
      counter: Int
  ): (String, String) =
    val rawTag =
      attribs.headOption.flatMap(_.groups.get(1))
        .orElse(nearestText(insert, all))
        .getOrElse(s"CM-AUTO-$counter")
    val tag = rawTag.filter(c => c.isLetterOrDigit || c == '-' || c == '_').trim
    val cleanTag = if tag.isEmpty then s"CM-AUTO-$counter" else tag
    val desc =
      attribs.lift(1).flatMap(_.groups.get(1))
        .orElse(insert.groups.get(2))
        .getOrElse("")
    (cleanTag, desc)

  private def nearestText(insert: DxfEntity, all: Vector[DxfEntity]): Option[String] =
    val ix = insert.x
    val iy = insert.y
    all
      .collect {
        case e if e.entityType == "TEXT" || e.entityType == "MTEXT" =>
          val dist = math.hypot(e.x - ix, e.y - iy)
          val text = e.groups.get(1).orElse(e.groups.get(3)).getOrElse("").trim
          (dist, text)
      }
      .filter { case (dist, text) => dist < 50.0 && text.nonEmpty }
      .sortBy(_._1)
      .headOption
      .map(_._2)
