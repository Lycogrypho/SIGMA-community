package it.grypho.scala.sigma.persistence

/** Format-version migration for SIGMA project files.
  *
  * Identity (a version to itself), plus a step per adjacent version pair, between 1 and
  * [[SigmaProject.CurrentFormatVersion]]; any other version is refused:
  *
  *   - **V1→V2** — a version-stamp rewrite and nothing else. V2 only *adds* the
  *     `Condition.Ref` variant (M35.2), so every V1 document is already a valid
  *     V2 document. The step exists anyway rather than being folded into the
  *     identity case, because "the migration is empty" is a fact about this pair
  *     of versions that a reader should be told, not something to infer from a
  *     missing case.
  *   - **V2→V3** — renames the `binding` key to `ioMap` (M36.1), and nothing
  *     else.
  *   - **V3→V4** — a version-stamp rewrite, like V1→V2 and for the same reason.
  *     V4 only *adds* `Phase.parameters` and `DeviceStatus.params` (M37.1), both
  *     with empty defaults, so every V3 document is already a valid V4 document.
  *   - **V4→V5** — a version-stamp rewrite. V5 only *adds* `scenarios` (M38.6),
  *     with an empty default, so every V4 document is already a valid V5 one.
  *   - **V5→V6** — a version-stamp rewrite. V6 only *adds* the EM-level binding
  *     fields (M40.1), all with empty defaults, so every V5 document is already a
  *     valid V6 one: an EM with no `classRef` is standalone, which is what every
  *     V5 EM was.
  *   - **V6→V7** — the first step that **rewrites content** (M42.2). A phase's
  *     seven named slot keys move inside a `slotsByState` object, so that all
  *     seventeen PackML states can carry logic. Every earlier step either stamped
  *     a version or renamed a single key, which is why this one is structural and
  *     parses the document rather than editing its text.
  *   - **V7→V8** — a version-stamp rewrite. V8 only *adds* `modes` (M42.10),
  *     defaulted to the three standard PackML modes, so every V7 document is
  *     already a valid V8 one.
  *   - **V8→V9** — a stamp: `CmShape.configParams` (1.24b1), empty by default.
  *   - **V9→V10** — rewrites a promoted class's physical condition tags to slot tags
  *     (1.25d).
  *   - **V10→V11** — qualifies a bare EM parameter in a condition with its module
  *     (SIGMA F_0004).
  *   - **V11→V12** — turns a scenario's unit and phase into its one start (SIGMA F_0047).
  *   - **V12→V13** — a stamp: `controllers` and the cell's and unit's `controller`
  *     (SIGMA F_0048).
  *   - **V13→V14** — a stamp: `interfaces`, and a controller's `id` and `conn`
  *     (SIGMA F_0056).
  *   - **V14→V15** — a stamp: an interface's `initiator` and `wordOrder`, and the Modbus and
  *     OPC UA fields of a controller's `conn` (SIGMA F_0061).
  *   - **V15→V16** — a stamp: a unit class's `interfaces` and a unit's `interfaceBindings`
  *     (SIGMA F_0062).
  *   - **V16→V17** — a stamp: `deviceInterfaces` (SIGMA F_0063).
  *   - **V17→V18** — a stamp: an EM state's `children` (SIGMA F_0074).
  *   - **V18→V19** — a stamp: a parameter's `kind` and `initialText` (SIGMA F_0014), absent meaning
  *     `Real` and none — what every earlier parameter was.
  *   - **V19→V20** — a stamp: a control module's and a module shape's `configText` (SIGMA F_0010).
  *   - **V20→V21** — a stamp: `Condition.CmFault` and `Condition.CommLost` (SIGMA F_0101).
  *   - **V21→V22** — a stamp: a module's and a shape's `ac`, and the project's `acas` (SIGMA F_0095).
  *   - **V22→V23** — a CV's one `learnLimit` becomes `learnLower` or `learnUpper` (SIGMA F_0104).
  *   - **V23→V24** — a stamp: `CommandValue.Ac` (SIGMA F_0096), which no earlier file contains.
  *   - **V24→V25** — the one I/O map becomes one per controller (SIGMA F_0143).
  *   - **V25→V26** — a stamp: a controller's OPC UA security policy, mode, identity and user
  *     (SIGMA F_0109).
  *   - **V26→V27** — a stamp: a `CM_AC`'s hypothesis (SIGMA F_0158).
  *
  * Non-adjacent upgrades compose by stepping one version at a time rather than
  * getting cases of their own; spelling every pair out separately is how a
  * migration chain grows a hole — and it is why adding V3→V4 needed no new
  * composite case for V1→V4.
  *
  * Downgrades are refused. A V2 file may contain a construct V1 has no
  * representation for, and quietly relabelling it would produce a file that
  * claims to be readable by an older SIGMA and is not.
  */
object Migration:

  /** Migrate a JSON project string to `toVersion`.
    *
    * @param json      the serialized [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]] JSON
    * @param toVersion target format version (default: [[it.grypho.scala.sigma.persistence.SigmaProject.CurrentFormatVersion SigmaProject.CurrentFormatVersion]])
    * @return the migrated JSON string, or a [[MigrateError]]
    */
  def migrateJson(
    json:      String,
    toVersion: Int = SigmaProject.CurrentFormatVersion
  ): Either[MigrateError, String] =
    parseJsonVersion(json).flatMap(from => migrate(from, toVersion, json))

  /** Migrate an XML project string to `toVersion`.
    *
    * @param xml       the serialized [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]] XML
    * @param toVersion target format version (default: [[it.grypho.scala.sigma.persistence.SigmaProject.CurrentFormatVersion SigmaProject.CurrentFormatVersion]])
    * @return the migrated XML string, or a [[MigrateError]]
    */
  def migrateXml(
    xml:       String,
    toVersion: Int = SigmaProject.CurrentFormatVersion
  ): Either[MigrateError, String] =
    parseXmlVersion(xml).flatMap(from => migrate(from, toVersion, xml))

  // ── Version extraction ───────────────────────────────────────────────────

  // SIGMA F_0147 — the steps walk the document a level at a time; one too deep is refused first.
  private def parseJsonVersion(json: String): Either[MigrateError, Int] =
    Nesting.check(json, xml = false).left.map(MigrateError.ParseError(_)).flatMap(_ => jsonVersion(json))

  private def jsonVersion(json: String): Either[MigrateError, Int] =
    try
      val raw = ujson.read(json)
      raw.obj.get("sigmaFormatVersion").map(_.num.toInt) match
        case Some(v) => Right(v)
        case None    => Left(MigrateError.ParseError("missing sigmaFormatVersion field"))
    catch
      case e: Exception => Left(MigrateError.ParseError(e.getMessage))

  private def parseXmlVersion(xml: String): Either[MigrateError, Int] =
    Nesting.check(xml, xml = true).left.map(MigrateError.ParseError(_)).flatMap(_ => xmlVersion(xml))

  private def xmlVersion(xml: String): Either[MigrateError, Int] =
    try
      val root = SafeXml.loadString(xml)
      val text = (root \ "@sigmaFormatVersion").text
      if text.isEmpty then Left(MigrateError.ParseError("missing sigmaFormatVersion attribute"))
      else Right(text.toInt)
    catch
      case e: Exception => Left(MigrateError.ParseError(e.getMessage))

  // ── Migration dispatch ───────────────────────────────────────────────────

  private def migrate(from: Int, to: Int, content: String): Either[MigrateError, String] =
    // F_0011 — only versions a build has written: `(0, 1)` matches no step below, and the composing
    // case would call itself on it until the stack ends.
    def known(v: Int) = SigmaProject.isVersionSupported(v)
    (from, to) match
      case (f, t) if !known(f) || !known(t) => Left(MigrateError.UnsupportedMigration(f, t))
      case (f, t) if f == t => Right(content)   // identity: a version to itself
      case (1, 2)           => Right(stampVersion(content, 2))
      case (2, 3)           => Right(renameBindingKey(stampVersion(content, 3)))
      case (3, 4)           => Right(stampVersion(content, 4))
      case (4, 5)           => Right(stampVersion(content, 5))
      case (5, 6)           => Right(stampVersion(content, 6))
      case (6, 7)           => nestPhaseSlots(content).map(stampVersion(_, 7))
      case (7, 8)           => Right(stampVersion(content, 8))
      // 1.24b1: CmShape.configParams is additive with an empty default, so a v8
      // document is already a valid v9 one and only the stamp changes.
      case (8, 9)           => Right(stampVersion(content, 9))
      case (9, 10)          => slotTagClassConditions(content).map(stampVersion(_, 10))
      case (10, 11)         => qualifyEmParams(content).map(stampVersion(_, 11))
      case (11, 12)         => scenarioStarts(content).map(stampVersion(_, 12))
      // SIGMA F_0048 — controllers are additive with empty defaults: a stamp.
      case (12, 13)         => Right(stampVersion(content, 13))
      // SIGMA F_0056 — interfaces, controller IDs and connections, likewise.
      case (13, 14)         => Right(stampVersion(content, 14))
      // SIGMA F_0061 — an interface's initiator and word order, Modbus and OPC UA connection data.
      case (14, 15)         => Right(stampVersion(content, 15))
      // SIGMA F_0062 — a unit class's interfaces and an instance's wiring of them, likewise.
      case (15, 16)         => Right(stampVersion(content, 16))
      // SIGMA F_0063 — interfaces to devices outside the project, additive: a stamp.
      case (16, 17)         => Right(stampVersion(content, 17))
      // SIGMA F_0074 — an EM state's children, additive: a stamp. A phase still naming an inner EM
      // is refused by validation, naming the parent to edit — no migration could know which
      // of the parent's states should carry the assignment.
      case (17, 18)         => Right(stampVersion(content, 18))
      // SIGMA F_0014 — a parameter's kind and text start, defaulted to what every earlier one was.
      case (18, 19)         => Right(stampVersion(content, 19))
      // SIGMA F_0010 — a module's text configuration, additive with an empty default: a stamp.
      case (19, 20)         => Right(stampVersion(content, 20))
      // SIGMA F_0101 — two new condition variants, which no earlier file contains: a stamp.
      case (20, 21)         => Right(stampVersion(content, 21))
      // SIGMA F_0095 — a CM_AC's configuration and the project's ACAs, additive: a stamp.
      case (21, 22)         => Right(stampVersion(content, 22))
      // SIGMA F_0104 — a CV's learning limit, per side.
      case (22, 23)         => learnLimitSides(content).map(stampVersion(_, 23))
      // SIGMA F_0096 — a command value handed to a controller, a new variant: a stamp.
      case (23, 24)         => Right(stampVersion(content, 24))
      // SIGMA F_0143 — the I/O map per controller: each address placed on its tag's controller.
      case (24, 25)         => ioMapsPerController(content).map(stampVersion(_, 25))
      // SIGMA F_0109 — a controller's OPC UA security, additive with defaults: a stamp.
      case (25, 26)         => Right(stampVersion(content, 26))
      case (26, 27)         => Right(stampVersion(content, 27))
      // Composed rather than given their own cases: V1→V4 is V1→V2, V2→V3, V3→V4,
      // and spelling each pair out separately is how a migration chain grows a hole.
      case (f, t) if f < t  => migrate(f, f + 1, content).flatMap(migrate(f + 1, t, _))
      case _                => Left(MigrateError.UnsupportedMigration(from, to))

  /** V9→V10: a unit class's condition tags become slot references (SIGMA §1.25d).
    *
    * `promoteToClass` copied a unit's conditions into the class verbatim until
    * SIGMA §1.25a, so a promoted class names the promoting instance's *physical* tags.
    * `Flatten` rewrites a condition tag only when it starts with `$`, so every other
    * instance of that class drove its own control modules while reading the first
    * instance's field signals. This repairs the classes already written to disk.
    *
    * **Only a tag that is a slot tag of the class's own EM slots is rewritten**, at
    * any nesting depth, because that is the only tag a binding can vary per instance.
    * Anything else — a tag already in `$` form, or one belonging to nothing the class
    * declares — is left exactly as it is: the migration repairs what it can prove and
    * touches nothing it cannot.
    *
    * Structural, so parsed rather than edited textually, and unlike V6→V7 both
    * formats need it: a class's conditions are carried in each. */
  private def slotTagClassConditions(content: String): Either[MigrateError, String] =
    if content.trim.startsWith("<") then slotTagClassConditionsXml(content)
    else slotTagClassConditionsJson(content)

  private def slotTagClassConditionsJson(json: String): Either[MigrateError, String] =
    try
      val root      = ujson.read(json)
      val classes   = root.obj.get("classes").map(_.obj)
      val emClasses = classes.flatMap(_.get("emClasses")).map(_.obj)

      /** The slot tags an EM class declares, its inner classes' included. `seen` stops
        * a cyclic class graph, which no editor can build but a hand-edited file can. */
      def slotTagsOf(ecName: String, seen: Set[String]): Set[String] =
        if seen(ecName) then Set.empty
        else
          emClasses.flatMap(_.get(ecName)).map(_.obj).fold(Set.empty[String]): ec =>
            val own = ec.get("controlModules").toSet[ujson.Value]
              .flatMap(_.arr.flatMap(_.obj.get("slotTag")).map(_.str))
            val inner = ec.get("innerEmSlots").toSet[ujson.Value]
              .flatMap(_.arr.flatMap(_.obj.get("emClassName")).map(_.str))
              .flatMap(slotTagsOf(_, seen + ecName))
            own ++ inner

      var changed = false
      for
        unitClasses <- classes.flatMap(_.get("unitClasses")).map(_.obj).toSeq
        uc          <- unitClasses.values
      do
        val slots = uc.obj.get("emSlots").toSet[ujson.Value]
          .flatMap(_.arr.flatMap(_.obj.get("emClassName")).map(_.str))
          .flatMap(slotTagsOf(_, Set.empty))
        for
          byName <- uc.obj.get("conditions").flatMap(_.obj.get("byName")).toSeq
          cond   <- byName.obj.values
        do if slotTagJson(cond, slots) then changed = true

      Right(if changed then ujson.write(root, indent = 2) else json)
    catch case e: Exception => Left(MigrateError.ParseError(e.getMessage))

  /** Rewrite one condition's tag in place, recursing through the combinators, and say
    * whether anything moved — so an untouched document is returned as it was written
    * rather than reformatted by a re-serialisation that changed nothing. */
  private def slotTagJson(cond: ujson.Value, slots: Set[String]): Boolean =
    var changed = false
    for t <- cond.obj.get("tag").map(_.str) do
      if !t.startsWith("$") && slots(t) then
        cond.obj("tag") = ujson.Str(s"$$$t")
        changed = true
    for
      key   <- Vector("inner", "left", "right")
      child <- cond.obj.get(key)
    do if slotTagJson(child, slots) then changed = true
    changed

  private def slotTagClassConditionsXml(xml: String): Either[MigrateError, String] =
    try
      val root      = SafeXml.loadString(xml)
      val emClasses = (root \ "classes" \ "emClasses" \ "emClass")
        .map(e => (e \ "@name").text -> e).toMap

      def slotTagsOf(ecName: String, seen: Set[String]): Set[String] =
        if seen(ecName) then Set.empty
        else
          emClasses.get(ecName).fold(Set.empty[String]): ec =>
            val own   = (ec \ "controlModules" \ "cmShape").map(s => (s \ "@slotTag").text).toSet
            val inner = (ec \ "innerEmSlots" \ "emSlot").map(s => (s \ "@emClassName").text).toSet
              .flatMap(slotTagsOf(_, seen + ecName))
            own ++ inner

      val slotsByClass = (root \ "classes" \ "unitClasses" \ "unitClass").map: uc =>
        (uc \ "@name").text -> (uc \ "emSlots" \ "emSlot")
          .map(s => (s \ "@emClassName").text).toSet.flatMap(slotTagsOf(_, Set.empty))
      .toMap

      // Rewriting one attribute textually would reach a unit's conditions as well as a
      // class's; walking the tree keeps the change scoped to `<unitClass>` subtrees.
      val rule = new scala.xml.transform.RewriteRule:
        override def transform(n: scala.xml.Node): Seq[scala.xml.Node] = n match
          case e: scala.xml.Elem if e.label == "unitClass" =>
            val slots = slotsByClass.getOrElse((e \ "@name").text, Set.empty[String])
            if slots.isEmpty then e else slotTagXml(e, slots)
          case other => other

      val out = new scala.xml.transform.RuleTransformer(rule).transform(root).head
      Right(out.toString)
    catch case e: Exception => Left(MigrateError.ParseError(e.getMessage))

  /** V10→V11: a condition's bare `param(x)` that meant an EM parameter becomes `emId.x`
    * (SIGMA F_0004, SIGMA DesignNotes §5.44).
    *
    * Version 10 validated a bare name against the unit's **top-level** EM parameters, pooled;
    * version 11 reads a bare name as the running phase's. So a bare `x` that exactly one
    * top-level EM declares is rewritten to that EM — `slotName.x` in a unit class — which is
    * what the file meant. One that several EMs declare is left bare: the old rule hid the
    * ambiguity, and guessing would put a wrong answer in the file; the validator now names
    * it instead. A name already qualified is left alone. A class-bound EM's parameters are
    * read from its class.
    *
    * Structural, so parsed; untouched documents are returned as written. */
  private def qualifyEmParams(content: String): Either[MigrateError, String] =
    if content.trim.startsWith("<") then qualifyEmParamsXml(content) else qualifyEmParamsJson(content)

  /** `owner.x` for a bare `x` exactly one owner declares; anything else unchanged. */
  private def qualify(owners: Map[String, Set[String]])(ref: String): String =
    val qualified = owners.exists((o, ps) => ref.startsWith(s"$o.") && ps(ref.drop(o.length + 1)))
    owners.collect { case (o, ps) if ps(ref) => o }.toList match
      case List(only) if !qualified => s"$only.$ref"
      case _                        => ref

  private def qualifyEmParamsJson(json: String): Either[MigrateError, String] =
    try
      val root      = ujson.read(json)
      val classes   = root.obj.get("classes").map(_.obj)
      val emClasses = classes.flatMap(_.get("emClasses")).map(_.obj)
      def names(params: Option[ujson.Value]): Set[String] =
        params.toSet.flatMap(_.arr.flatMap(_.obj.get("name")).map(_.str))
      def classParams(ecName: String): Set[String] =
        emClasses.flatMap(_.get(ecName)).fold(Set.empty[String])(ec => names(ec.obj.get("parameters")))
      var changed = false
      def rewrite(cond: ujson.Value, owners: Map[String, Set[String]]): Unit =
        for th <- cond.obj.get("threshold") if th.obj.get("$type").exists(_.str == "Param") do
          val ref = th("ref")("name").str
          val to  = qualify(owners)(ref)
          if to != ref then { th("ref")("name") = ujson.Str(to); changed = true }
        for key <- Vector("inner", "left", "right"); child <- cond.obj.get(key) do rewrite(child, owners)
      for
        cell <- root.obj.get("cells").toSeq.flatMap(_.arr)
        unit <- cell.obj.get("units").toSeq.flatMap(_.arr)
      do
        val owners = unit.obj.get("equipmentModules").toSeq.flatMap(_.arr).map { em =>
          val own = em.obj.get("classRef").flatMap(_.strOpt).fold(names(em.obj.get("parameters")))(classParams)
          em("id").str -> own
        }.toMap
        for byName <- unit.obj.get("conditions").flatMap(_.obj.get("byName")).toSeq; cond <- byName.obj.values do
          rewrite(cond, owners)
      for uc <- classes.flatMap(_.get("unitClasses")).toSeq.flatMap(_.obj.values) do
        val owners = uc.obj.get("emSlots").toSeq.flatMap(_.arr)
          .map(s => s("slotName").str -> classParams(s("emClassName").str)).toMap
        for byName <- uc.obj.get("conditions").flatMap(_.obj.get("byName")).toSeq; cond <- byName.obj.values do
          rewrite(cond, owners)
      Right(if changed then ujson.write(root, indent = 2) else json)
    catch case e: Exception => Left(MigrateError.ParseError(e.getMessage))

  private def qualifyEmParamsXml(xml: String): Either[MigrateError, String] =
    try
      val root      = SafeXml.loadString(xml)
      val classParams: Map[String, Set[String]] = (root \ "classes" \ "emClasses" \ "emClass")
        .map(ec => (ec \ "@name").text -> (ec \ "parameters" \ "parameter").map(p => (p \ "@name").text).toSet)
        .toMap
      def ownersOfUnit(u: scala.xml.Node): Map[String, Set[String]] =
        (u \ "equipment" \ "em").map { em =>
          val cls = (em \ "@classRef").text
          (em \ "@id").text ->
            (if cls.nonEmpty then classParams.getOrElse(cls, Set.empty)
             else (em \ "parameters" \ "parameter").map(p => (p \ "@name").text).toSet)
        }.toMap
      def ownersOfClass(uc: scala.xml.Node): Map[String, Set[String]] =
        (uc \ "emSlots" \ "emSlot")
          .map(s => (s \ "@slotName").text -> classParams.getOrElse((s \ "@emClassName").text, Set.empty)).toMap
      var changed = false
      def inConditions(scope: scala.xml.Node, owners: Map[String, Set[String]]): scala.xml.Node =
        val rule = new scala.xml.transform.RewriteRule:
          override def transform(n: scala.xml.Node): Seq[scala.xml.Node] = n match
            case e: scala.xml.Elem if (e.label == "condition" || e.label == "cond") && (e \ "@thresholdKind").text == "param" =>
              val ref = (e \ "@thresholdParam").text
              val to  = qualify(owners)(ref)
              if to == ref then e
              else { changed = true; e % scala.xml.Attribute(None, "thresholdParam", scala.xml.Text(to), scala.xml.Null) }
            case other => other
        new scala.xml.transform.RuleTransformer(rule).transform(scope).head
      // Scoped to `<unit>` and `<unitClass>` so each catalog is rewritten against its own EMs.
      val rule = new scala.xml.transform.RewriteRule:
        override def transform(n: scala.xml.Node): Seq[scala.xml.Node] = n match
          case e: scala.xml.Elem if e.label == "unit" && (e \ "@classRef").text.isEmpty => inConditions(e, ownersOfUnit(e))
          case e: scala.xml.Elem if e.label == "unitClass" => inConditions(e, ownersOfClass(e))
          case other => other
      val out = new scala.xml.transform.RuleTransformer(rule).transform(root).head
      Right(if changed then out.toString else xml)
    catch case e: Exception => Left(MigrateError.ParseError(e.getMessage))

  /** V11→V12: a scenario's `unit` and `phase` become its one start (SIGMA F_0047, SIGMA DesignNotes
    * §5.50). Its expectations name no unit, which means the only unit started — exactly
    * what they meant. Structural, so parsed; a document without scenarios is returned as
    * written. */
  private def scenarioStarts(content: String): Either[MigrateError, String] =
    try
      if content.trim.startsWith("<") then
        val root    = SafeXml.loadString(content)
        var changed = false
        val rule = new scala.xml.transform.RewriteRule:
          override def transform(n: scala.xml.Node): Seq[scala.xml.Node] = n match
            case e: scala.xml.Elem if e.label == "scenario" && (e \ "@unit").nonEmpty =>
              changed = true
              val start = <start unit={(e \ "@unit").text} phase={(e \ "@phase").text}/>
              e.copy(attributes = e.attributes.remove("unit").remove("phase"), child = start +: e.child)
            case other => other
        val out = new scala.xml.transform.RuleTransformer(rule).transform(root).head
        Right(if changed then out.toString else content)
      else
        val root    = ujson.read(content)
        var changed = false
        for sc <- root.obj.get("scenarios").toSeq.flatMap(_.arr) do
          for unit <- sc.obj.remove("unit") do
            val phase = sc.obj.remove("phase").getOrElse(ujson.Str(""))
            sc.obj("starts") = ujson.Arr(ujson.Obj("unit" -> unit, "phase" -> phase))
            changed = true
        Right(if changed then ujson.write(root, indent = 2) else content)
    catch case e: Exception => Left(MigrateError.ParseError(e.getMessage))

  /** V22→V23: a `CM_AC` CV's one `learnLimit` moves to the side its role names (SIGMA F_0104): a
    * `lower` CV's to `learnLower`, any other's to `learnUpper`. A `within` CV had one limit for two
    * sides, so which it meant is not recorded: the upper side is the guess, and validation names
    * nothing wrong with it — a project with one is worth a look. A setpoint's limit, refused
    * already, stays refused. Structural, both formats; a document without one is returned as
    * written. */
  private def learnLimitSides(content: String): Either[MigrateError, String] =
    def side(role: String) = if role == "lower" then "learnLower" else "learnUpper"
    try
      if content.trim.startsWith("<") then
        val root    = SafeXml.loadString(content)
        var changed = false
        val rule = new scala.xml.transform.RewriteRule:
          override def transform(n: scala.xml.Node): Seq[scala.xml.Node] = n match
            case e: scala.xml.Elem if e.label == "cv" && (e \ "@learnLimit").nonEmpty =>
              changed = true
              e.copy(attributes = e.attributes.remove("learnLimit")) %
                scala.xml.Attribute(None, side((e \ "@role").text), scala.xml.Text((e \ "@learnLimit").text), scala.xml.Null)
            case other => other
        val out = new scala.xml.transform.RuleTransformer(rule).transform(root).head
        Right(if changed then out.toString else content)
      else
        val root    = ujson.read(content)
        var changed = false
        def walk(v: ujson.Value): Unit = v match
          case o: ujson.Obj =>
            if o.value.contains("kindVersion") then
              for cv <- o.value.get("cvs").toSeq.flatMap(_.arr); limit <- cv.obj.remove("learnLimit") do
                val role = cv.obj.get("role").flatMap(_.strOpt).getOrElse("")
                cv.obj("learnLower") = if side(role) == "learnLower" then limit else ujson.Null
                cv.obj("learnUpper") = if side(role) == "learnUpper" then limit else ujson.Null
                changed = true
            o.value.values.foreach(walk)
          case a: ujson.Arr => a.value.foreach(walk)
          case _            => ()
        walk(root)
        Right(if changed then ujson.write(root, indent = 2) else content)
    catch case e: Exception => Left(MigrateError.ParseError(e.getMessage))

  /** V24→V25: the one project-wide I/O map becomes one per controller (SIGMA F_0143). Each entry and
    * exemption goes to the controller of its tag, as `IoMaps.distribute` decides from the
    * cells — decoded with the current codecs, whose cell shape version 24 already has. Both
    * formats; a document without an I/O map is returned as written. */
  private def ioMapsPerController(content: String): Either[MigrateError, String] =
    import it.grypho.scala.sigma.core.behavior.{IoMap, IoMaps, ProcessCell}
    import Codecs.given
    try
      if content.trim.startsWith("<") then Right(XmlCodecs.ioMapsPerController(content))
      else
        val root = ujson.read(content)
        root.obj.get("ioMap").filterNot(_ == ujson.Null) match
          case None => Right(content)
          case Some(old) =>
            val cells = upickle.default.read[Vector[ProcessCell]](root("cells"))
            root("ioMap") = upickle.default.writeJs(IoMaps.distribute(cells, upickle.default.read[IoMap](old)))
            Right(ujson.write(root, indent = 2))
    catch case e: Exception => Left(MigrateError.ParseError(e.getMessage))

  /** Rewrite every `tag` attribute of a `<condition>` in this subtree. */
  private def slotTagXml(node: scala.xml.Node, slots: Set[String]): scala.xml.Node =
    val rule = new scala.xml.transform.RewriteRule:
      override def transform(n: scala.xml.Node): Seq[scala.xml.Node] = n match
        case e: scala.xml.Elem if e.label == "condition" =>
          val t = (e \ "@tag").text
          if t.nonEmpty && !t.startsWith("$") && slots(t) then
            e % scala.xml.Attribute(None, "tag", scala.xml.Text(s"$$$t"), scala.xml.Null)
          else e
        case other => other
    new scala.xml.transform.RuleTransformer(rule).transform(node).head

  /** V6→V7: a phase's seven named slot keys move into `slotsByState` (M42.2).
    *
    * Structural, and therefore parsed rather than edited textually — the opposite
    * of every other step here, which is the whole reason this one is called out.
    * XML needs no counterpart: its phase slots were already elements named after
    * the state, so widening from seven states to seventeen changed no shape.
    *
    * Only the seven keys a v6 document can contain are moved, and only when
    * present: a phase that never authored `holding` gains no entry, because an
    * absent slot and an empty one mean the same thing to every consumer.
    */
  private def nestPhaseSlots(json: String): Either[MigrateError, String] =
    val slotKeys = Set("execute", "aborting", "resetting", "starting", "completing", "holding", "held")
    // XML is already keyed by element name, so a v6 XML document is a valid v7
    // one and this step is a stamp for it — the same both-formats sniff
    // `renameBindingKey` uses, since one dispatcher serves both.
    if json.trim.startsWith("<") then Right(json)
    else try
      val root    = ujson.read(json)
      var changed = false
      for
        cell  <- root.obj.get("cells").toSeq.flatMap(_.arr)
        unit  <- cell.obj.get("units").toSeq.flatMap(_.arr)
        phase <- unit.obj.get("phases").flatMap(_.obj.get("phases")).toSeq.flatMap(_.arr)
      do
        val moved = slotKeys.toVector.flatMap(k => phase.obj.remove(k).map(k -> _))
        if moved.nonEmpty then
          phase.obj("slotsByState") = ujson.Obj.from(moved)
          changed = true
      // Re-serialising reformats the whole document, so it is done only when
      // something actually moved. A project with no phases then migrates as a
      // version stamp, like every step before this one.
      Right(if changed then ujson.write(root, indent = 2) else json)
    catch case e: Exception => Left(MigrateError.ParseError(e.getMessage))

  /** V2→V3: `binding` became `ioMap` (M36.1), and nothing else changed.
    *
    * Textual, like [[stampVersion]] and for the same reason: parse-and-re-encode
    * would reformat the document and push every field through the current codec,
    * so a migration that renames one key would produce a diff nobody can review.
    *
    * Anchored to the key position — `"binding":` in JSON, `<binding>` as an
    * element in XML — so a *tag* or a description that happens to contain the
    * word is untouched. Only the first occurrence is rewritten, because there is
    * only ever one project-level key.
    */
  private def renameBindingKey(content: String): String =
    if content.trim.startsWith("<") then
      content.replaceFirst("""<binding>""", "<ioMap>").replaceFirst("""</binding>""", "</ioMap>")
    else
      content.replaceFirst(""""binding"(\s*):""", """"ioMap"$1:""")

  /** Rewrite the declared format version, leaving the document otherwise alone.
    *
    * Textual rather than parse-and-re-encode on purpose: re-encoding would
    * silently reformat the file and rewrite every field through the current
    * codec, so a migration that is supposed to change one number would produce
    * a large diff and could quietly drop anything the codec round-trips
    * imperfectly.
    */
  private def stampVersion(content: String, to: Int): String =
    if content.trim.startsWith("<") then
      content.replaceFirst("""sigmaFormatVersion="\d+"""", s"""sigmaFormatVersion="$to"""")
    else
      content.replaceFirst("""("sigmaFormatVersion"\s*:\s*)\d+""", s"$$1$to")
