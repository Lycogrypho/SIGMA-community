package it.grypho.scala.sigma.persistence

import it.grypho.scala.sigma.core.behavior.{
  AcaInstance, AcValidation, AddressGrammar, ClassCatalog, ControllerDecl, ControllerLayout, DeviceInterface, FiniteNumbers, Flatten, Interface, Interfaces,
  InterfaceWiring,
  IoInventory,
  IoMap, IoMaps, PlcBrand,
  ProcessCell, Scenario, UnitMode, Validate, ValidationError}

/** Top-level envelope for a persisted SIGMA project file.
  *
  * Two independent version axes are recorded:
  *
  *   - `sigmaFormatVersion` — the JSON schema version.  The codec validates
  *     this first and rejects documents whose format version exceeds
  *     [[it.grypho.scala.sigma.persistence.SigmaProject.CurrentFormatVersion SigmaProject.CurrentFormatVersion]].  Increment only when the JSON
  *     structure changes in a way older readers cannot handle.
  *
  *   - `sigmaVersion` — the SIGMA software version that wrote the file
  *     (e.g. `"0.0.0-M2.1"`).  Informational only: useful for bug reports
  *     and migration notes; never used to accept or reject a document.
  *
  * A project may contain any number of process cells (e.g. a plant with
  * several reactors or tanks).  The ISA-88 layers above the cell
  * (Enterprise → Site → Area) are organizational metadata that can be added
  * as fields in a future format version without touching `ProcessCell`.
  *
  * == JSON conventions established for M2 ==
  *
  *   - `sigmaFormatVersion` — integer, always first; `1` is the initial format
  *   - `sigmaVersion`       — string, SIGMA build that wrote the file
  *   - `cells`              — JSON array of [[it.grypho.scala.sigma.core.behavior.ProcessCell]] objects
  *   - ADT variants         — discriminated by a `"\$type"` key (uPickle default)
  *     Example: `{"\$type":"Clock","period":{"millis":1000}}`
  *   - Opaque types         — [[it.grypho.scala.sigma.core.behavior.Tag]] and
  *     [[it.grypho.scala.sigma.core.behavior.IOAddress]] encode as plain strings
  *   - Optional fields      — JSON `null` when `None`; never omitted
  */
final case class SigmaProject(
    sigmaFormatVersion: Int                    = SigmaProject.CurrentFormatVersion,
    sigmaVersion:       String                 = SigmaProject.BuildVersion,
    cells:              Vector[ProcessCell],
    platform:           Option[PlatformConfig] = None,
    /** Every controller's I/O map (SIGMA F_0143). */
    ioMap:              Option[IoMaps]         = None,
    classes:            ClassCatalog           = ClassCatalog.empty,
    /** Repeatable simulation runs with expected results (M38.6). Design
      * verification, so it travels with the design. */
    scenarios:          Vector[Scenario]       = Vector.empty,
    /** The PackML unit modes this project's machines run in (M42.10).
      *
      * Project-level rather than per-unit: a mode is a named set of states and
      * command guards, and repeating that on every unit would buy nothing but a
      * way for two units to disagree about what "Maintenance" means. Defaults to
      * the three standard modes, so a project that never mentions modes behaves
      * exactly as it did before they existed. */
    modes:              Vector[UnitMode]       = UnitMode.standard,
    /** The PLCs of the plant (SIGMA F_0048). Empty: every cell is its own implicit controller. */
    controllers:        Vector[Controller]     = Vector.empty,
    /** What crosses between controllers (SIGMA F_0056; SIGMA DesignNotes §5.52). */
    interfaces:         Vector[Interface]      = Vector.empty,
    /** What a controller exchanges with devices outside the project (SIGMA F_0063; SIGMA DesignNotes §5.56). */
    deviceInterfaces:   Vector[DeviceInterface] = Vector.empty,
    /** The instances of AIACE's Advanced Controller Application that run the project's
      * `CM_AC`s, one configuration file each (SIGMA F_0095; SIGMA DesignNotes §5.65). */
    acas:               Vector[AcaInstance]    = Vector.empty
):
  /** Controller `name`'s connection data: its declaration's, or every default for a controller
    * nothing declares (a cell's implicit one). */
  def connectionOf(name: String): Connection = controllers.find(_.name == name).fold(Connection())(_.conn)

  /** The PLC configuration of controller `name`: its own, else the project's (SIGMA F_0048). */
  def plcOf(name: String): Option[PlcConfig] =
    controllers.find(_.name == name).flatMap(_.plc).orElse(platform.flatMap(_.plc))

  /** What a run or a generator needs to carry the interfaces: them, and each declared
    * controller's ID by name (SIGMA F_0056). */
  def wiring: InterfaceWiring =
    InterfaceWiring(interfaces, controllers.flatMap(c => c.id.map(c.name -> _)).toMap, deviceInterfaces)

  /** The declared controllers as core validation sees them: name, ID, and the PLC family
    * each resolves to through [[plcOf]] (SIGMA F_0056). */
  def controllerDecls: Vector[ControllerDecl] =
    controllers.map(c => ControllerDecl(c.name, c.id, plcOf(c.name).flatMap(p => PlcBrand.parse(p.brand))))

  /** The mode named `name`, if this project declares one. */
  def mode(name: String): Option[UnitMode] = modes.find(_.name == name)

  /** The mode a machine starts in: Produce if declared, else the lowest-numbered.
    * PackML fixes Produce at 1, so "lowest" is the standard's own ordering rather
    * than an arbitrary tie-break. */
  def defaultMode: Option[UnitMode] = modes.sortBy(_.number).headOption

  /** Resolve every class-bound [[it.grypho.scala.sigma.core.behavior.ProcessUnit]] in every cell
    * to its standalone equivalent via [[it.grypho.scala.sigma.core.behavior.Flatten.cell Flatten.cell]].
    *
    * Fast path: if no unit carries a `classRef` the original project is returned as-is without
    * any allocation. Returns `Left(errors)` only for invalid projects; projects that have passed
    * [[it.grypho.scala.sigma.core.behavior.Validate.classCatalog]] always return `Right`.
    */
  def flattenAll: Either[List[ValidationError], SigmaProject] =
    if !cells.exists(_.units.exists(Flatten.needsResolution)) then Right(this)
    else
      val results = cells.map(Flatten.cell(_, classes))
      val errors  = results.collect { case Left(errs) => errs }.flatten.toList
      if errors.nonEmpty then Left(errors)
      // SIGMA F_0062 — each bound instance's class interfaces become ordinary ones here, the one
      // place every generator, the simulation and both gates take their interfaces from.
      else Right(copy(cells = results.collect { case Right(c) => c },
        interfaces = interfaces ++ Interfaces.fromClasses(cells, classes)))

  /** The interfaces as everything downstream sees them: the project's own, and those its
    * unit classes declare for each bound instance given consumers (SIGMA F_0062). */
  def allInterfaces: Vector[Interface] = flattenAll.map(_.interfaces).getOrElse(interfaces)

  /** The PLC address grammar this project's declared brand implies, if any.
    *
    * `None` when no platform, no PLC, or a brand SIGMA does not recognise — all
    * three meaning "no opinion about I/O addresses" rather than an error. Lives
    * here rather than in `core` because `PlatformConfig` is a persistence type
    * while `AddressGrammar` is a model one; this is the seam between them. */
  def addressGrammar: Option[AddressGrammar] =
    AddressGrammar.forBrandString(platform.flatMap(_.plc).map(_.brand))

  /** The grammar of `controller`'s PLC (SIGMA F_0048): its own brand's, else the project's. Each
    * controller's addresses are checked in its own notation (SIGMA F_0143). */
  def addressGrammarOf(controller: String): Option[AddressGrammar] =
    AddressGrammar.forBrandString(plcOf(controller).map(_.brand)).orElse(addressGrammar)

  /** What each declared controller's connection data would have its clients refuse (SIGMA F_0109):
    * read by both validation gates, [[validate]] and the HMI's mutation gate. */
  def connectionErrors: List[ValidationError] =
    controllers.toList.flatMap(c => c.conn.securityProblems.map(ValidationError.ConnectionProblem(c.name, _)))

  /** Every structural check SIGMA has, in one call (M36.6).
    *
    * Cells, the class catalog, and — when the project has one — the I/O map,
    * validated against the grammar its PLC brand implies.
    *
    * This exists because three call sites already hand-rolled the first two and
    * the I/O map check was hand-rolled by none of them: `Validate.ioMap` was
    * written, tested, documented and **never invoked**, so the completeness check
    * it performs had never once run on a real project. A composer is how that
    * stops being possible to forget.
    */
  def validate: Either[List[ValidationError], SigmaProject] =
    val cellErrors    = cells.flatMap(c => Validate.processCell(c).left.getOrElse(Nil)).toList
    val catalogErrors = Validate.classCatalog(classes, cells).left.getOrElse(Nil)
    val ioErrors      = ioMap.fold(List.empty[ValidationError]): m =>
      Validate.ioMap(cells, m, addressGrammarOf).left.getOrElse(Nil)
    val scenarioErrors = Validate.scenarios(scenarios, cells).left.getOrElse(Nil)
    val modeErrors     = Validate.unitModes(modes, cells).left.getOrElse(Nil)
    // SIGMA F_0048 — on the resolved cells, so a class-bound unit's conditions name physical tags.
    val flattened = flattenAll
    val controllerErrors =
      Validate.controllers(flattened.map(_.cells).getOrElse(cells), controllerDecls, allInterfaces, deviceInterfaces)
    // SIGMA D_0040 — a class-bound unit that does not resolve is an error here, not only when
    // `generate` refuses it: `getOrElse(cells)` above used to drop the reason silently. Read
    // only over a sound catalog, whose own errors already name a missing class.
    val flattenErrors = if catalogErrors.nonEmpty then Nil else flattened.left.getOrElse(Nil)
    // SIGMA F_0095 — on the resolved cells too, so a class's CM_AC is checked in each instance.
    val acErrors = AcValidation.errors(flattened.map(_.cells).getOrElse(cells), acas).toList
    val all = cellErrors ++ catalogErrors ++ flattenErrors ++ ioErrors ++ scenarioErrors ++ modeErrors ++
      controllerErrors ++ connectionErrors ++ acErrors
    if all.isEmpty then Right(this) else Left(all)

object SigmaProject:

  /** JSON schema version this build of SIGMA writes.
    *
    * Increment (and add a migration step) whenever the JSON structure changes
    * incompatibly.  The software version (`BuildVersion`) may change freely
    * without touching this constant.
    *
    * **26 since SIGMA F_0109** — a controller's connection data gains its OPC UA security policy, mode,
    * identity and user. Additive with defaults meaning what SIGMA wrote before; the bump exists
    * because a v25 reader would drop them, and write an anonymous controller back as one reached
    * with a certificate.
    *
    * **27 since SIGMA F_0158** — a `CM_AC`'s configuration may name its hypothesis (a `fuzzy`
    * controller's rule base). Additive; a v26 reader would drop it, and a `fuzzy` controller
    * would then be refused.
    *
    * **25 since SIGMA F_0143** — `ioMap` holds one map per controller, keyed by its name, so two
    * controllers may each address a tag of their own. The V24→V25 step places each address on
    * its tag's controller (`IoMaps.distribute`); a v24 reader would read the controllers'
    * names as tags.
    *
    * **24 since SIGMA F_0096** — `CommandValue.Ac`, an AO handed to an advanced controller's output,
    * is a new variant of a command's value: a version-23 reader would fail on it in JSON and, in
    * XML, read its `literal` alone and drop the hand-over in silence.
    *
    * **22 since SIGMA F_0095** — a control module's and a module shape's `ac`, a `CM_AC`'s
    * configuration, and the project's `acas`. Additive with empty defaults; the bump exists
    * because a v21 reader would drop them, and lose every controller's identity with them.
    *
    * **21 since SIGMA F_0101** — `Condition.CmFault` and `Condition.CommLost`, two new variants of
    * the `Condition` discriminator. Additive; the bump exists because a v20 reader has no case
    * for them and would fail on the file rather than say it is newer than it understands.
    *
    * **20 since SIGMA F_0010** — a control module's and a module shape's `configText`, the text
    * configuration an accumulator names its trigger or source with. Additive with an empty
    * default; the bump exists because a v19 reader would drop it, and generate an accumulator
    * wired to nothing.
    *
    * **17 since SIGMA F_0063** — `deviceInterfaces`, what a controller exchanges with devices outside
    * the project. Additive with an empty default; the bump exists because a v16 reader would
    * drop them, and logic reading a device's points would read names no block fills.
    *
    * **16 since SIGMA F_0062** — a unit class's `interfaces` and a class-bound unit's
    * `interfaceBindings`. Additive; the bump exists because a v15 reader would drop them and
    * generate consumers reading names no block fills.
    *
    * **15 since SIGMA F_0061** — an interface's `initiator` and `wordOrder`, and Modbus and OPC UA
    * connection data. Additive with defaults under which a v14 interface means what it meant;
    * the bump exists because a v14 reader would drop who initiates, and generate a Modbus
    * master on the wrong end.
    *
    * **14 since SIGMA F_0056** — `interfaces`, and a controller's `id` and `conn`. Additive with
    * empty defaults, under which nothing crosses controllers as before; the bump exists
    * because a v13 reader would drop the interfaces and generate consumers reading names no
    * block fills.
    *
    * **13 since SIGMA F_0048** — `controllers`, and a cell's and a unit's `controller`. Additive
    * with empty defaults, under which every cell is its own controller as before; the bump
    * exists because a v13 file can assign units to PLCs a v12 reader would drop, generating
    * one program where the plant has two.
    *
    * **12 since SIGMA F_0047** — a scenario runs a whole cell: its `unit` and `phase` became
    * `starts`, one per unit started, and an expectation may name its unit (SIGMA DesignNotes
    * §5.50). The V11→V12 step turns a scenario's unit and phase into its one start; a v11
    * reader would find neither key in a v12 scenario.
    *
    * **11 since SIGMA F_0004** — `Parameter` gained `initial`, and a condition's `param(x)` gained
    * a namespace: `emId.x` an equipment module's parameter, bare `x` the running phase's
    * (SIGMA DesignNotes §5.44). Version 10 validated a bare name against the unit's EM parameters,
    * so the V10→V11 step qualifies a bare name exactly one top-level EM declares —
    * preserving what the file meant — and a v10 reader would drop `initial` silently.
    *
    * **10 since 1.25d** — a promoted `UnitClass`'s conditions named the promoting
    * instance's *physical* tags, which [[it.grypho.scala.sigma.core.behavior.Flatten Flatten]] passes through untouched, so
    * every other instance of that class evaluated its interlocks against the first
    * instance's field signals. SIGMA §1.25a fixed promotion; this bump carries the V9→V10
    * step that repairs the classes already on disk, rewriting such a tag to
    * `$slotTag` wherever it matches a slot tag reachable from that class's own EM
    * slots. Values change, not shape — a v9 document is structurally a valid v10
    * one — so the bump exists to make the repair run exactly once.
    *
    * **9 since 1.24b1** — `CmShape` gained `configParams`, so an EM *class* can
    * describe a configured control module. Additive with an empty default, so a
    * version-8 document reads unchanged; the bump exists because a v9 file can
    * carry the scaling, alarm limits and delays of a class's CMs that a v8 reader
    * would drop — leaving every instance of that class generated with the
    * registry defaults instead, silently and plausibly.
    *
    * **8 since M42.10** — `modes` is a new field carrying the project's PackML
    * unit modes. Additive with the three standard modes as its default, so a
    * version-7 document reads unchanged; the bump exists because a v8 file can
    * carry a mode vocabulary a v7 reader would drop, and with it the state
    * restrictions and command guards a machine depends on.
    *
    * **7 since M42.2** — `Phase` stores its outer states in a `slotsByState` map
    * instead of seven named fields, so that all seventeen PackML states can carry
    * logic. **This is the project's first migration that rewrites content rather
    * than stamping a number**: a v6 document's `execute`, `aborting`, `resetting`,
    * `starting`, `completing`, `holding` and `held` keys move inside
    * `slotsByState`, and a v6 reader handed a v7 document would find none of them.
    *
    * **6 since M40.1** — `EquipmentModule` gained `classRef`, `tagBindings`,
    * `paramOverrides` and `innerBindings`, and `EmBinding` gained
    * `innerBindings`. Additive with empty defaults, so a version-5 document reads
    * unchanged; the bump exists because a v6 file can describe a class-bound EM
    * that a v5 reader would load as an *empty* EM — structure silently gone
    * rather than merely unresolved, which is the worst of the failure modes these
    * bumps exist to prevent.
    *
    * **5 since M38.6** — `scenarios` is a new field. Additive with an empty
    * default like the M37 pair, so a version-4 document reads unchanged; the
    * bump exists because a v5 file can carry scenarios a v4 reader would drop.
    *
    * **4 since M37.1** — `Phase.parameters` and `DeviceStatus.params` are new
    * fields. Both are additive with empty defaults, so a version-3 document is
    * already a valid version-4 one and reads unchanged; the bump exists because
    * the reverse is not true. A file written by this build can carry wiring a
    * version-3 reader has no field for and would drop in silence, which is the
    * same reason M35 and M36 bumped.
    *
    * **3 since M36.1** — the `binding` key was renamed to `ioMap`, so a file
    * written by this build uses a key a version-2 reader does not look for and
    * would silently read as "no I/O addresses". Silence is the reason to bump:
    * an older SIGMA now says the file is newer than it understands instead of
    * quietly dropping every address.
    *
    * **2 since M35.1** — `Condition.Ref` is a new variant of the `Condition`
    * discriminator, so a file written by this build may contain a construct a
    * version-1 reader has no case for.
    *
    * Every earlier version still reads. Both changes are additive from this
    * build's side — the decoder accepts the old `binding` key as well as the new
    * one — and `Migration` carries an explicit step per version pair, so a file
    * is only rewritten when someone asks for it.
    */
  val CurrentFormatVersion: Int = 27

  /** SIGMA software version embedded in every file for diagnostic purposes. */
  val BuildVersion: String = it.grypho.scala.sigma.BuildInfo.version

  /** `true` when a document's `sigmaFormatVersion` can be read by this build. */
  def isVersionSupported(v: Int): Boolean = v > 0 && v <= CurrentFormatVersion

  /** Human-readable error for unsupported format versions. */
  def versionError(found: Int): String =
    s"Unsupported project format version $found " +
    s"(this build supports up to format version $CurrentFormatVersion). " +
    s"Please upgrade SIGMA."

  /** Serialize `project` to a JSON string.
    *
    * @param project the project to encode
    * @param indent  spaces per indentation level; `0` (default) produces compact JSON
    */
  def encode(project: SigmaProject, indent: Int = 0): String =
    import Codecs.given
    upickle.default.write(project, indent)

  /** Serialize `project` to an XML string (delegates to [[XmlCodecs.encodeXml]]).
    *
    * @param project the project to encode
    * @param indent  spaces per indentation level; `0` produces compact output; default is `2`
    */
  def encodeXml(project: SigmaProject, indent: Int = 2): String =
    XmlCodecs.encodeXml(project, indent)

  /** Deserialize an XML string to a [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]] (delegates to [[XmlCodecs.decodeXml]]).
    *
    * @return `Right` on success; `Left` with a [[DecodeError]] on any failure — never throws
    */
  def decodeXml(xml: String): Either[DecodeError, SigmaProject] =
    XmlCodecs.decodeXml(xml)

  /** Read a document of any version this build supports: [[Migration]] brings it to
    * [[CurrentFormatVersion]], then it is decoded. **The one way to read a project document**;
    * [[decode]] and [[decodeXml]] read the current shape only.
    *
    * A folder's project was read this way since SIGMA §1.26, while a legacy single file and a file
    * dropped on the HMI were decoded directly until SIGMA D_0040 — so every step that rewrites
    * content (V6→V7, V9→V10, V10→V11, V11→V12) was skipped for them, and the project came
    * back claiming its old version.
    *
    * @param text the document
    * @param xml  `true` for the XML format, `false` for JSON
    * @return the project at the current format version, or why it cannot be read: a
    *         version newer than this build is reported by the decoder, whose message says
    *         to upgrade; any other failure to migrate is the migration's own message
    */
  def readAnyVersion(text: String, xml: Boolean): Either[String, SigmaProject] =
    def decodeAs(s: String) = (if xml then decodeXml(s) else decode(s)).left.map(_.message)
    (if xml then Migration.migrateXml(text) else Migration.migrateJson(text)) match
      case Right(current) => decodeAs(current)
      case Left(e)        => decodeAs(text).flatMap(_ => Left(e.message))

  /** Deserialize a JSON string to a [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]].
    *
    * The function checks `sigmaFormatVersion` before attempting a full parse so
    * that documents written by a future SIGMA release produce a clear
    * [[DecodeError.UnsupportedVersion]] rather than a cryptic schema error.
    *
    * @return [[scala.util.Right Right]] on success, [[scala.util.Left Left]] with a
    *         [[DecodeError]] on any failure — never throws.
    */
  def decode(json: String): Either[DecodeError, SigmaProject] =
    // SIGMA F_0147 — every step below recurses a level at a time; a document too deep is refused first.
    Nesting.check(json, xml = false).left.map(DecodeError.ParseError(_)).flatMap(_ => decodeBounded(json)).flatMap(finite)

  /** `p`, or a refusal naming each of its numbers that is NaN or infinite (F_0014). Both decoders
    * end here: a project opened from a folder or given to `sigma simulate` runs unvalidated, and
    * an interlock against NaN never trips. */
  private[persistence] def finite(p: SigmaProject): Either[DecodeError, SigmaProject] =
    FiniteNumbers.errors("project", p) match
      case Nil  => Right(p)
      case errs => Left(DecodeError.ParseError(errs.map(_.message).mkString("; ")))

  private def decodeBounded(json: String): Either[DecodeError, SigmaProject] =
    import Codecs.given
    try
      val raw = ujson.read(json)
      raw.obj.get("sigmaFormatVersion").map(_.num.toInt) match
        case Some(fv) if !isVersionSupported(fv) =>
          Left(DecodeError.UnsupportedVersion(fv))
        case _ =>
          Right(upickle.default.read[SigmaProject](raw))
    catch
      case e: Exception => Left(DecodeError.ParseError(messageOf(e)))

  /** `e`'s message and its causes', in order and each once. uPickle wraps a codec's own
    * exception — whose message says what is wrong, `unknown CM_AC identity 'AC01'` — in one whose
    * message is only the JSON path, `$` (SIGMA F_0095). */
  private def messageOf(e: Throwable): String =
    Iterator.iterate(Option(e))(_.flatMap(t => Option(t.getCause))).takeWhile(_.isDefined).flatten
      .flatMap(t => Option(t.getMessage)).toVector.distinct.mkString(": ")
