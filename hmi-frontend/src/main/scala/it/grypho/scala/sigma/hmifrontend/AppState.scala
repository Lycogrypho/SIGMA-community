package it.grypho.scala.sigma.hmifrontend

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future

/** Reactive state shared by every view, plus the three helpers that mutate it.
  *
  * Extracted from `App` in SIGMA §2.13.2. Views reference these directly — by
  * `import AppState.*` — rather than receiving them as parameters. That is a
  * deliberate trade recorded in SIGMA DesignNotes.md §5.16: threading dependencies
  * explicitly would decouple the views and make them independently testable,
  * but the frontend has no tests to catch a mistake, so the file split comes
  * first and explicit wiring waits for the render harness of SIGMA §2.13b.
  *
  * Everything here is `private[hmifrontend]`: shared with the view files, but
  * not part of any public API.
  */
private[hmifrontend] object AppState:

  // ── global reactive state ───────────────────────────────────────────────────

  val hierVar     = Var[Option[HierarchyResponse]](None)
  val errorVar    = Var[Option[String]](None)
  /** The one selected thing (M30.4). See [[Selection]] for why it is one `Var`. */
  val selectionVar = Var[Selection](Selection.Empty)

  /** Sub-selection *within* a unit workspace — which phase tab and which ISA-88
    * outer state are showing. Separate from [[selectionVar]] on purpose: these
    * are not alternatives to the selection, they qualify it. */
  val selPhaseVar = Var[Option[String]](None)
  val selStateVar = Var("execute")

  /** Which sub-status of a Machine slot the design-time views are showing (M33).
    *
    * A `Flat` slot assigns device states directly, but a `Machine` slot assigns
    * them *per sub-status*, so phase + outer state alone does not determine what
    * any device is commanded to do. `None` means "the first one", which is what
    * `DesignTimeState` falls back to. */
  val selSubStatusVar = Var[Option[String]](None)

  /** Where each unit's workspace was left, by `"cell/unit"` (M31.4).
    *
    * P20: *iteration defines this workflow, so no step may be a one-way door.*
    * Before this, clicking a unit in the navigator ran `selPhaseVar.set(None)`,
    * so stepping into an EM and back meant re-finding the phase and the outer
    * state every time — the exact defect P20 names.
    *
    * Keyed per unit rather than kept as one global, because a single "last phase"
    * is wrong the moment two units have different phases: returning to unit A
    * would restore the phase you were last on in unit B.
    *
    * Session-only. SIGMA §5.24 anticipates this joining fold state in the sidecar; it is
    * left out for now because P20 is about navigating *within* a session, and the
    * sidecar would need a second mirrored DTO on both sides of the wire for a
    * benefit nobody has asked for. */
  val unitContextVar = Var[Map[String, (String, Option[String])]](Map.empty)

  /** Remember where the current unit workspace is, before navigating away. */
  def rememberUnitContext(): Unit =
    selectionVar.now().unitKey.foreach { key =>
      unitContextVar.update(_.updated(key, (selStateVar.now(), selPhaseVar.now())))
    }

  /** Restore a unit's phase and outer state, or fall back to its first phase. */
  def restoreUnitContext(cell: String, unit: String, firstPhase: => Option[String]): Unit =
    unitContextVar.now().get(s"$cell/$unit") match
      case Some((state, phase)) =>
        selStateVar.set(state)
        selPhaseVar.set(phase)
      case None =>
        selStateVar.set("execute")
        selPhaseVar.set(firstPhase)
  val genPlatVar  = Var("st")
  /** The platforms the server generates, in its order (SIGMA F_0125): what the toolbar's selector
    * offers. Fetched once, by the first [[refresh]]; empty until then. */
  val platformsVar  = Var[Vector[PlatformNode]](Vector.empty)
  /** Whether the server has a run. Set through [[simulationRunning]]. */
  val simRunningVar = Var(false)
  val libraryVar    = Var[Vector[LibraryEntryMetaNode]](Vector.empty)

  /** CM tags whose values have been latched by the inline force column.
    * Runtime-only — cleared on page reload, never written to the project. A run's marks end with it
    * (F_0035). Clearing a mark releases nothing: the value stays until something writes the tag. */
  val forcedVar = Var[Map[String, Double]](Map.empty)

  /** Take what the server says of the run. A run that started or ended has none of the values forced
    * before (F_0035). */
  def simulationRunning(running: Boolean): Unit =
    if running != simRunningVar.now() then forcedVar.set(Map.empty)
    simRunningVar.set(running)

  /** Fold state the user has set **explicitly**, by section key.
    *
    * Keys are namespaced by what they fold — `"em:cell/unit/emId"`,
    * `"nav:classes"`, `"sec:cell/unit/Conditions"` — so one map serves every
    * foldable thing without two sections colliding.
    *
    * A map of overrides rather than a set of folded keys, because the *default*
    * is content-dependent (M29.5): an empty section starts collapsed and a
    * populated one starts expanded. A set could only record "folded", so a
    * section that filled up would stay collapsed for ever, and one emptied would
    * stay open. Absent from the map means "whatever the content implies now".
    *
    * Persisted in the project sidecar (SIGMA §5.24), so fold changes made and not
    * saved are lost — deliberately: view state is not worth its own autosave.
    * Generalised from the M22 `emFoldVar` when M30.1 needed foldable navigator
    * regions. */
  val foldVar = Var[Map[String, Boolean]](Map.empty)

  /** Where the open project came from (M34.4).
    *
    * Decides what `Save` does: a folder project writes into its folder, while a
    * new or imported one has nowhere to write and must ask. `None` until the
    * first refresh. */
  val originVar = Var[Option[ProjectOriginNode]](None)

  /** What the right-hand inspector column is showing (M30.4). */
  val inspectorVar = Var[Inspector](Inspector.Empty)

  /** Select `s`, closing whatever the inspector was showing.
    *
    * Every selection change goes through here rather than writing `selectionVar`
    * directly, because the inspector's contents are *about* the selection: a
    * create-form left open after navigating away would still carry the old unit's
    * cell and id, and submitting it would silently write to something the user
    * can no longer see (M30.6). */
  // setSelection, not select: Laminar's select is the HTML tag, and every
  // view wildcard-imports both L.* and AppState.*.
  def setSelection(s: Selection): Unit =
    // Save where the unit workspace was *before* moving, so that coming back
    // restores it (M31.4). Stepping into one of the unit's own EMs is not
    // "leaving" — the same context applies when it returns.
    rememberUnitContext()
    selectionVar.set(s)
    inspectorVar.set(Inspector.Empty)
    s match
      case Selection.Unit(c, u) => restoreUnitContext(c, u, firstPhaseOf(c, u))
      case Selection.Em(c, u, _) => restoreUnitContext(c, u, firstPhaseOf(c, u))
      case _ => ()

  private def firstPhaseOf(cell: String, unit: String): Option[String] =
    hierVar.now()
      .flatMap(_.cells.find(_.name == cell))
      .flatMap(_.units.find(_.id == unit))
      .flatMap(_.phases.headOption).map(_.name)

  /** PackML commands offered by the live command panel; each maps to a WRITE_ONLY
    * `runtime/phase_cmd/{Name}` node in the OPC namespace.
    *
    * From `hmicore.PhaseCommandNames` since M42.12, which a JVM spec pins against
    * `CommandRegistry`. Written out here it had gone stale: M42 added `Unhold`,
    * `Suspend` and `Unsuspend` and this list never gained them, nor `Clear` or
    * `Done`, so five commands the controller accepts had no button. */
  val commandNames = PhaseCommandNames.all

  // ── M21 — P&ID layout state ─────────────────────────────────────────────────

  val layoutVar       = Var(LayoutSidecar())
  val pidAvailableVar = Var(false)
  val editModeVar     = Var(false)
  val activeTabVar    = Var("project")
  /** Bumped after each successful PID upload to force-reload the probe image. */
  val pidCacheBust    = Var(0L)

  // ── state helpers ────────────────────────────────────────────────────────────

  def refresh(): Unit = refreshThen(() => ())

  /** [[refresh]], running `after` once the hierarchy has answered and `errorVar` has been set
    * from it (SIGMA F_0155): what a caller reports after a refresh is not then cleared by it. */
  def refreshThen(after: () => Unit): Unit =
    ProjectService.getHierarchy().foreach { r =>
      hierarchyAnswered(r)
      after()
    }
    refreshRest()

  private def hierarchyAnswered(r: Either[MutationError, HierarchyResponse]): Unit =
    r match
      case Right(h) =>
        hierVar.set(Some(h)); errorVar.set(None)
        if selectionVar.now().isEmpty then
          h.cells.headOption.foreach { c =>
            c.units.headOption match
              case Some(u) =>
                selectionVar.set(Selection.Unit(c.name, u.id))
                u.phases.headOption.foreach { ph => selPhaseVar.set(Some(ph.name)) }
              // A cell with no units is still a selection, not a half-set one.
              case None => selectionVar.set(Selection.Cell(c.name))
          }
      case Left(e)  => errorVar.set(Some(e.error))

  private def refreshRest(): Unit =
    ProjectService.origin().foreach {
      case Right(o) => originVar.set(Some(o))
      case Left(_)  => ()
    }
    ProjectService.getLibrary().foreach {
      case Right(entries) => libraryVar.set(entries)
      case Left(_)        => ()
    }
    // SIGMA F_0125 — the installed platforms do not change while the server runs.
    if platformsVar.now().isEmpty then
      ProjectService.platforms().foreach {
        case Right(ps) => platformsVar.set(ps)
        case Left(_)   => ()
      }

  /** Take the view state of the open project's folder: at start-up, when another project is
    * opened and after a move (F_0021). Not on every [[refresh]], which dropped what was placed or
    * folded and not saved yet. */
  def readLayout(): Unit =
    ProjectService.getLayout().foreach {
      case Right(Some(l)) =>
        layoutVar.set(l)
        foldVar.set(l.folds)
      // A project not saved yet has no folder, so its view state is the session's alone (SIGMA §5.24).
      case Right(None) => ()
      case Left(e)     => errorVar.set(Some(e.error))
    }

  /** The view state as it is on screen: what Save writes. */
  def currentLayout: LayoutSidecar = layoutVar.now().copy(folds = foldVar.now())

  /** Another project is open: created, opened or imported. Nothing of the one before stays: its
    * overlays and folds were saved into the new one's folder (F_0021). */
  def projectReplaced(): Unit =
    setSelection(Selection.Empty)
    forcedVar.set(Map.empty)
    layoutVar.set(LayoutSidecar())
    foldVar.set(Map.empty)
    refresh()
    readLayout()

  /** Take up a run the server already has, at start-up: after a reload of the page the values stayed
    * "—" while the run went on, until Monitor was pressed (F_0027). */
  def syncSimState(): Unit =
    SimulationService.status().foreach {
      case Right(st) =>
        simulationRunning(st.running)
        if st.running then MonitoringService.connect()
      case Left(_)   => ()
    }

  def commit(f: => Future[Either[MutationError, HierarchyResponse]]): Unit =
    f.foreach {
      case Right(h) => hierVar.set(Some(h)); errorVar.set(None)
      case Left(e)  => errorVar.set(Some(e.error))
    }

  /** What the last move could not carry unchanged (M41.6), newest only.
    *
    * Kept out of `errorVar`: a move that dropped a command *succeeded*, and
    * showing it as an error would train the operator to dismiss the one message
    * that says what the model just lost. Cleared by the next move. */
  val moveNotesVar: Var[Vector[String]] = Var(Vector.empty)

  /** [[commit]] for a move: same hierarchy update, plus the notes it reported.
    *
    * The server carries the moved element's overlays along in the folder's layout (F_0021). So the
    * layout on screen is saved first, what was placed and not saved included, and read back
    * after; a move whose layout cannot be saved is not asked for. */
  def commitMove(f: => Future[Either[MutationError, (HierarchyResponse, Vector[String])]]): Unit =
    val saved =
      if originVar.now().exists(_.folder.nonEmpty) then ProjectService.saveLayout(currentLayout)
      else Future.successful(Right(()))
    saved.flatMap {
      case Right(_) => f
      case Left(e)  => Future.successful(Left(e))
    }.foreach {
      case Right((h, notes)) =>
        hierVar.set(Some(h)); errorVar.set(None); moveNotesVar.set(notes)
        readLayout()
      case Left(e) =>
        errorVar.set(Some(e.error)); moveNotesVar.set(Vector.empty)
    }
