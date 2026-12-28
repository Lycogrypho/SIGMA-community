package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*

/** How an internal module's input is wired before its FB call (SIGMA F_0010; SIGMA DesignNotes §5.63): one
  * rule, each backend supplying only how it spells an EM's state, a module's value and a record.
  *
  * Each text field of the module's type feeds the record member it [[CmTextField.wires]]: one
  * naming a state of the module's EM as `(<that EM's State> = <the state's index>)`, one naming
  * a module as that module's `Val_Eff` — the read a condition makes of it. A reference that
  * resolves nowhere, which `Validate` refuses, wires nothing, and says so in a `SIGMA:TODO`.
  */
private[generators] object CmWiring:

  /** Every primitive module of `cell`'s tree, by tag, with the EM holding it and that EM's path. */
  def owners(cell: ProcessCell): Map[String, (String, EquipmentModule)] =
    (for
      unit       <- cell.units
      (path, em) <- EquipmentModule.tree(unit.equipmentModules)
      cm         <- em.controlModules.collect { case p: PrimitiveCM => p }
    yield cm.tag.value -> (path, em)).toMap

  /** The statements wiring `cm`'s inputs, `rec` its record.
    *
    * @param state how the backend reads the `State` of the EM at a path
    * @param read  how the backend reads a module's value, by tag — its condition read
    */
  def statements(
      cm: PrimitiveCM, owner: Option[(String, EquipmentModule)], rec: String,
      state: String => Option[String], read: String => Option[String]
  ): Vector[String] =
    cm.ac.fold(textFields(cm, owner, rec, state, read))(advanced(_, rec, read))

  /** A `CM_AC`'s wiring (SIGMA F_0096 step 6): each input's live value from its AI, each CV's as its
    * terms over the inputs' live values, each output's AO value — what it tracks while inactive.
    * The slots are [[AcRecord]]'s, in the order of the configuration's lists. */
  private def advanced(a: AcConfig, rec: String, read: String => Option[String]): Vector[String] =
    def wire(target: String, what: String, tag: Tag) =
      // F_0012 — the alias in `what` and the tag are the user's text, escaped here for every caller.
      val said = GeneratedText.comment(s"$what '${tag.value}'")
      read(tag.value).fold(s"(* SIGMA:TODO $rec.$target: $said resolves to nothing, so nothing is wired *)")(
        e => s"$rec.$target := $e;  (* $said *)")
    val inputs = a.inputs.zipWithIndex.map((i, k) => wire(s"Input${k + 1}_Live", s"input '${i.alias}' reads", i.source.tag))
    val cvs = a.cvs.zip(AcRecord.terms(a)).zipWithIndex.map { case ((c, terms), k) =>
      val sum = terms.zipWithIndex.map { case ((w, slot), j) =>
        val term = s"${GeneratedText.real(math.abs(w))} * $rec.Input${slot}_Live"
        if j == 0 then (if w < 0 then s"-$term" else term) else (if w < 0 then s" - $term" else s" + $term")
      }.mkString
      s"$rec.Cv${k + 1}_Live := ${if sum.isEmpty then "0.0" else sum};  (* CV '${GeneratedText.comment(c.alias)}' *)"
    }
    val outputs = a.outputs.zipWithIndex.map((o, k) => wire(s"Output${k + 1}_AoValue", s"output '${o.alias}' drives", o.target.tag))
    inputs ++ cvs ++ outputs

  private def textFields(
      cm: PrimitiveCM, owner: Option[(String, EquipmentModule)], rec: String,
      state: String => Option[String], read: String => Option[String]
  ): Vector[String] =
    CmFieldRegistry.textFieldsOf(cm.cmType).flatMap { f =>
      cm.configText.get(f.name).map { v =>
        val target = s"$rec.${f.wires}"
        val expr = f.refers match
          case CmTextRef.EmState => owner.flatMap { (path, em) =>
            Option(em.states.indexWhere(_.name == v)).filter(_ >= 0).flatMap(i => state(path).map(s => s"($s = $i)"))
          }
          case CmTextRef.Module(_) => read(v)
        expr.fold(s"(* SIGMA:TODO $target: ${f.name} '${GeneratedText.comment(v)}' resolves to nothing, so nothing is wired *)")(
          e => s"$target := $e;  (* ${f.name} '${GeneratedText.comment(v)}' *)")
      }
    }
