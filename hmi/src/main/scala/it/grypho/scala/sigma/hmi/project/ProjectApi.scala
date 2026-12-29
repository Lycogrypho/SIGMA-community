package it.grypho.scala.sigma.hmi.project

import com.sun.net.httpserver.{HttpExchange, HttpHandler}
import it.grypho.scala.sigma.generators.*
import it.grypho.scala.sigma.hmi.HttpSupport.{errorJson as errJson, query, read, readBody, respondJson, respondThrowable}
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.persistence.{LibraryEntry, LibraryEntryMeta, LibraryKind, LibraryStore, OpenError, ProjectFolder, RealPath, SigmaProject}
// Aliased: `hmicore.*` above brings its own wire-mirror LayoutSidecar, and the
// two are structurally identical by design (SIGMA §5.24) but not the same type.
import it.grypho.scala.sigma.persistence.{LayoutSidecar as DiskLayout, LayoutStore as DiskLayoutStore}
import it.grypho.scala.sigma.persistence.LibraryEntry.given
import it.grypho.scala.sigma.runtime.ScenarioRunner
import upickle.default.*

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.util.Try
import java.util.concurrent.atomic.AtomicReference

/** Project REST API: holds the in-memory [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]] and exposes a single
  * `HttpHandler` for the `/api/project` context of
  * [[it.grypho.scala.sigma.hmi.HmiApi]].
  *
  * Routes:
  *   - `GET    /api/project`             → full project JSON
  *   - `GET    /api/project/hierarchy`   → `HierarchyResponse` DTO tree
  *   - `PUT    /api/project/status`      → `StatusMutationRequest`
  *   - `PUT    /api/project/rename`      → `RenameRequest`
  *   - `POST   /api/project/cm`          → `AddCmRequest`
  *   - `DELETE /api/project/cm`          → `RemoveCmRequest`
  *   - `PUT    /api/project/cm/config`   → `SetCmConfigParamRequest`
  *   - `DELETE /api/project/cm/config`   → `RemoveCmConfigParamRequest`
  *   - `PUT    /api/project/cm/config/text` → `SetCmConfigTextRequest`
  *   - `DELETE /api/project/cm/config/text` → `RemoveCmConfigTextRequest`
  *   - `POST   /api/project/cm/ac`       → `AddAdvancedControllerRequest` (SIGMA F_0095)
  *   - `PUT    /api/project/cm/ac`       → `SetAdvancedControllerRequest`
  *   - `POST|PUT /api/project/aca`       → `AcaRequest` (add; set the description)
  *   - `POST   /api/project/aca/rename`  → `RenameAcaRequest`
  *   - `DELETE /api/project/aca`         → `RemoveAcaRequest`
  *   - `PUT    /api/project/description` → `DescriptionRequest`
  *   - `POST   /api/project/cell`        → `AddCellRequest`
  *   - `DELETE /api/project/cell`        → `RemoveCellRequest`
  *   - `POST   /api/project/unit`        → `AddUnitRequest`
  *   - `DELETE /api/project/unit`        → `RemoveUnitRequest`
  *   - `POST   /api/project/em`          → `AddEmRequest`
  *   - `DELETE /api/project/em`          → `RemoveEmRequest`
  *   - `POST   /api/project/inner-em`   → `AddInnerEmRequest`
  *   - `DELETE /api/project/inner-em`   → `RemoveInnerEmRequest`
  *   - `PUT    /api/project/inner-em`   → `SetInnerEmRoleRequest`
  *   - `POST   /api/project/phase`       → `AddPhaseRequest`
  *   - `PUT    /api/project/phase`       → `RenamePhaseRequest` (SIGMA F_0002)
  *   - `DELETE /api/project/phase`       → `RemovePhaseRequest`
  *   - `POST   /api/project/parameter`   → `ParameterMutationRequest` (add; fails if name exists)
  *   - `PUT    /api/project/parameter`   → `ParameterMutationRequest` (update unit/min/max; name is the key)
  *   - `DELETE /api/project/parameter`   → `RemoveParameterRequest`
  *   - `POST   /api/project/condition`    → `ConditionMutationRequest` (add; fails if name exists)
  *   - `PUT    /api/project/condition`    → `ConditionMutationRequest` (update value; name is the key)
  *   - `DELETE /api/project/condition`    → `RemoveConditionRequest`
  *   - `POST   /api/project/condition/reorder` → `ReorderConditionRequest`
  *   - `POST   /api/project/state`        → `AddStateRequest`
  *   - `PUT    /api/project/state`        → `RenameStateRequest`
  *   - `DELETE /api/project/state`        → `RemoveStateRequest`
  *   - `POST   /api/project/command`      → `SetCommandRequest`
  *   - `DELETE /api/project/command`      → `ClearCommandRequest`
  *   - `POST   /api/project/child-state`  → `SetChildStateRequest` (SIGMA F_0074)
  *   - `DELETE /api/project/child-state`  → `ClearChildStateRequest`
  *   - `POST   /api/project/status`       → `StatusMutationRequest` (add; fails if EM already assigned)
  *   - `DELETE /api/project/status`       → `RemoveDeviceStatusRequest`
  *   - `POST   /api/project/class/unit`   → `AddUnitClassRequest`
  *   - (no `POST /api/project/class/em`: M40.7 removed empty EM-class creation,
  *     which minted a shell nothing could fill. An EM class comes from promoting
  *     a module. This line documented the removed route until 1.24f.)
  *   - `DELETE /api/project/class`       → `RemoveClassRequest`  (kind = unit | em | cell)
  *   - `PUT    /api/project/class`       → `RenameClassRequest`  (kind = unit | em | cell)
  *   - `POST   /api/project/class/slot`  → `AddEmSlotRequest`
  *   - `DELETE /api/project/class/slot`  → `RemoveEmSlotRequest`
  *   - `PUT    /api/project/class/condition`         → `ClassConditionMutationRequest` (1.24b4b)
  *   - `POST   /api/project/class/condition/reorder` → `ReorderClassConditionRequest` (1.24b4b)
  *   - `PUT    /api/project/class/em/role`           → `SetEmClassRoleRequest` (1.24c)
  *   - `POST   /api/project/class/em/inner-slot`     → `InnerEmSlotRequest` (1.24b5)
  *   - `DELETE /api/project/class/em/inner-slot`     → `InnerEmSlotRequest` (1.24b5)
  *   - `PUT    /api/project/binding`     → `UpdateBindingRequest`
  *   - `POST   /api/project/fork`        → `ForkClassRequest`
  *   - `POST   /api/project/promote`     → `PromoteToClassRequest`
  *   - `POST   /api/project/class/cell`       → `AddCellClassRequest` (M27.5)
  *   - `POST   /api/project/class/cell-slot`  → `AddUnitSlotRequest` (M27.5)
  *   - `DELETE /api/project/class/cell-slot`  → `RemoveUnitSlotRequest` (M27.5)
  *   - `POST   /api/project/unit/from-class`  → `InstantiateUnitClassRequest` (M27.5)
  *   - `POST   /api/project/unit/assign-class`→ `AssignUnitClassRequest` (M27.5)
  *   - `POST   /api/project/cell/from-class`  → `InstantiateCellClassRequest` (M27.5)
  *   - `POST   /api/project/em/from-class`    → `InstantiateEmClassRequest` (M27.5)
  *
  * [[libraryHandler]] handles `/api/library`:
  *   - `GET    /api/library`                    → `Vector[LibraryEntryMetaNode]`
  *   - `POST   /api/library/save`               → `SaveToLibraryRequest` (kind `unit`, `em` or `cell`; SIGMA F_0100)
  *   - `DELETE /api/library/:kind/:name`        → 204 No Content
  *   - `POST   /api/library/instantiate`        → `InstantiateFromLibraryRequest` → HierarchyResponse
  *
  *   - `GET    /api/project/origin`      → `ProjectOriginNode` — new / imported / folder (M34.4)
  *   - `POST   /api/project/new`         → optional body `NewProjectRequest{name, at}`; with it, creates
  *                                         and opens the folder, without it a scratch skeleton (M34.6)
  *   - `POST   /api/project/load`        → body: project JSON or XML; opens it as an *import* (M34.7)
  *   - `POST   /api/project/open`        → `OpenFolderRequest{dir}` → `OpenFolderResponse`; a missing
  *                                         model answers 200 with `missing`, not an error (M34.6)
  *   - `POST   /api/project/open/adopt`  → `AdoptModelRequest{dir, file}`; copies/converts, then opens
  *   - `POST   /api/project/open/empty`  → `OpenFolderRequest{dir}`; creates the model in place
  *   - `POST   /api/project/save`        → optional body `{path}` — a *folder*; Save As when given (M34.5)
  *   - `POST   /api/project/export/xml`  → optional body `{path}`; defaults to `exports/<name>.xml`
  *   - `GET    /api/project/platforms`   → `[PlatformNode{name, label}]`, the installed platforms (SIGMA F_0125)
  *   - `POST   /api/project/generate`    → `?platform=st|tia|…[&out=dir][&cmLayout=batched]`; defaults to
  *                                         `exports/<platform>/`
  *   - `GET    /api/project/iomap`       → the addressing screen's rows + the brand's grammar
  *   - `PUT|DELETE /api/project/iomap`   → bind / unbind one tag's address
  *   - `PUT    /api/project/iomap/unchecked` → exempt one address from shape checking
  *   - `POST   /api/project/iomap/export`    → optional body `{path}`; defaults to `exports/<name>-iomap.csv`
  *   - `POST   /api/project/iomap/import/preview|apply` → CSV body; preview mutates nothing
  *
  * Every mutation goes through [[it.grypho.scala.sigma.hmi.project.ProjectMutations ProjectMutations]] and therefore through
  * `Validate`: on success the handler answers 200 with the updated project; on
  * failure 400 with `{"error": …}` and the in-memory project is left untouched.
  *
  * @param root the folder every path a request names must be under, links followed (F_0054); a
  *             relative one is then taken from it. `None` accepts any path.
  */
final class ProjectApi(initial: SigmaProject, initialPath: Option[Path] = None, initialFolderPath: Option[Path] = None,
                       platforms: Platforms = Platforms.installed, root: Option[Path] = None):

  private val ref                                   = new AtomicReference[SigmaProject](initial)
  // One field, not two nullable paths: see [[ProjectOrigin]] for why "new" and
  // "imported" must not collapse into the same state (M34.4).
  @volatile private var _origin: ProjectOrigin =
    initialFolderPath.map(ProjectOrigin.Folder(_))
      .orElse(initialPath.map(ProjectOrigin.Imported(_)))
      .getOrElse(ProjectOrigin.New)
  /** Held by whatever changes the project, its origin or the folder's view state together. */
  private[hmi] val mutationLock                     = new AnyRef

  /** Current in-memory project (always validated). */
  def current: SigmaProject = ref.get()

  /** Path the project was loaded from / last saved to, if any. */
  def sourcePath: Option[Path] = _origin.sourceFile

  /** Where the open project came from, and therefore what `Save` means. */
  def origin: ProjectOrigin = _origin

  /** Project-folder path when in folder mode (M21); `None` for single-file projects. */
  def folderPath: Option[Path] = _origin.folder

  /** The single dispatch handler for the `/api/project` context. */
  val handler: HttpHandler = (exchange: HttpExchange) =>
    try route(exchange)
    catch case e: Exception => respondThrowable(exchange, 500, e)

  // ── routing ────────────────────────────────────────────────────────────────

  private def route(exchange: HttpExchange): Unit =
    val method = exchange.getRequestMethod
    val path   = exchange.getRequestURI.getPath
    (method, path) match
      case ("GET", "/api/project") =>
        respondJson(exchange, 200, SigmaProject.encode(current, 2))

      // M34.4 — the browser cannot infer this: "new" and "imported" look alike
      // from the outside, and only a folder project can be plainly saved.
      case ("GET", "/api/project/origin") =>
        val node = _origin match
          case ProjectOrigin.New         => ProjectOriginNode("new", _origin.describe, None)
          case ProjectOrigin.Imported(_) => ProjectOriginNode("imported", _origin.describe, None)
          case ProjectOrigin.Folder(d)   => ProjectOriginNode("folder", _origin.describe, Some(d.toString))
        respondJson(exchange, 200, write(node, indent = 2))

      case ("GET", "/api/project/hierarchy") =>
        respondJson(exchange, 200, write(ProjectDto.toHierarchy(current), indent = 2))

      // ── reverse-import reconciliation (M39.3 / M39.6) ────────────────────
      // Preview is a read: it classifies and mutates nothing, which is the whole
      // reason it is a separate route rather than a flag on apply.
      case ("POST", "/api/project/reverse/preview") =>
        val req = read[ReverseImportRequest](readBody(exchange))
        // M39.5 — the file's extension picks the parser; an unknown one is
        // refused rather than guessed at. SIGMA F_0125 — among the installed platforms' dialects.
        platforms.dialectFor(req.fileName)
          .flatMap(d => StReverseGenerator.preview(current, req.cell, req.content, d)) match
          case Left(err) => respondJson(exchange, 400, errJson(err))
          case Right(pv) =>
            val dto = ReversePreviewDto(
              cellName  = pv.cellName,
              phaseName = pv.phaseName,
              changes   = pv.changes.map(c =>
                ReverseChangeDto(c.outerState, c.emId, c.current, c.proposed, c.verdict, c.detail, c.phase)),
              applicable = pv.applicable
            )
            respondJson(exchange, 200, write(dto, indent = 2))

      case ("POST", "/api/project/reverse/apply") =>
        mutate(exchange) { (p, body) =>
          val req = read[ReverseImportRequest](body)
          platforms.dialectFor(req.fileName)
            .flatMap(d => StReverseGenerator(p, req.cell, req.content, d).map(_._1))
        }

      // ── scenarios (M38.6 / M38.9) ────────────────────────────────────────
      // No list route: scenarios ride on `/hierarchy` with the rest of the
      // project data, so no view has to fetch them on mount.
      // SIGMA F_0048 — controllers, and what runs on them.
      case ("POST", "/api/project/controller") =>
        mutate(exchange) { (p, body) =>
          val r = read[ControllerRequest](body)
          ProjectMutations.addController(p, r.name, r.brand, r.address)
        }
      case ("PUT", "/api/project/controller") =>
        mutate(exchange) { (p, body) =>
          val r = read[ControllerRequest](body)
          ProjectMutations.setControllerPlc(p, r.name, r.brand, r.address)
        }
      case ("POST", "/api/project/controller/rename") =>
        mutate(exchange) { (p, body) =>
          val r = read[RenameControllerRequest](body)
          ProjectMutations.renameController(p, r.name, r.newName)
        }
      case ("DELETE", "/api/project/controller") =>
        mutate(exchange) { (p, body) => ProjectMutations.removeController(p, read[RemoveControllerRequest](body).name) }
      // SIGMA F_0095 — advanced controllers and the ACAs that run them.
      case ("POST", "/api/project/cm/ac") =>
        mutate(exchange) { (p, body) =>
          val r = read[AddAdvancedControllerRequest](body)
          AcCodec.model(r.config).flatMap(ProjectMutations.addAdvancedController(p, r.cell, r.unit, r.em, r.tag, r.description, _))
        }
      case ("PUT", "/api/project/cm/ac") =>
        mutate(exchange) { (p, body) =>
          val r = read[SetAdvancedControllerRequest](body)
          AcCodec.model(r.config).flatMap(ProjectMutations.setAdvancedController(p, r.cell, r.unit, r.em, r.tag, _))
        }
      case ("POST", "/api/project/aca") =>
        mutate(exchange) { (p, body) =>
          val r = read[AcaRequest](body)
          ProjectMutations.addAca(p, r.name, r.description)
        }
      case ("PUT", "/api/project/aca") =>
        mutate(exchange) { (p, body) =>
          val r = read[AcaRequest](body)
          ProjectMutations.setAcaDescription(p, r.name, r.description)
        }
      case ("POST", "/api/project/aca/rename") =>
        mutate(exchange) { (p, body) =>
          val r = read[RenameAcaRequest](body)
          ProjectMutations.renameAca(p, r.name, r.newName)
        }
      case ("DELETE", "/api/project/aca") =>
        mutate(exchange) { (p, body) => ProjectMutations.removeAca(p, read[RemoveAcaRequest](body).name) }
      case ("PUT", "/api/project/controller/assign") =>
        mutate(exchange) { (p, body) =>
          val r = read[AssignControllerRequest](body)
          ProjectMutations.assignController(p, r.cell, r.unit, r.controller)
        }
      // SIGMA F_0056 — a controller's ID and connection, and the interfaces between controllers.
      case ("PUT", "/api/project/controller/id") =>
        mutate(exchange) { (p, body) =>
          val r = read[ControllerIdRequest](body)
          ProjectMutations.setControllerId(p, r.name, r.id)
        }
      case ("PUT", "/api/project/controller/connection") =>
        mutate(exchange) { (p, body) =>
          val r = read[ControllerConnectionRequest](body)
          InterfaceCodec.connection(r.conn).flatMap(ProjectMutations.setControllerConnection(p, r.name, _))
        }
      case ("PUT", "/api/project/interface") =>
        mutate(exchange) { (p, body) =>
          val r = read[SaveInterfaceRequest](body)
          InterfaceCodec.toModel(r.iface).flatMap(ProjectMutations.saveInterface(p, r.previous, _))
        }
      case ("DELETE", "/api/project/interface") =>
        mutate(exchange) { (p, body) => ProjectMutations.removeInterface(p, read[RemoveInterfaceRequest](body).name) }
      // SIGMA F_0063 — interfaces to devices outside the project.
      case ("PUT", "/api/project/device-interface") =>
        mutate(exchange) { (p, body) =>
          val r = read[SaveDeviceInterfaceRequest](body)
          InterfaceCodec.toModel(r.iface).flatMap(ProjectMutations.saveDeviceInterface(p, r.previous, _))
        }
      case ("DELETE", "/api/project/device-interface") =>
        mutate(exchange) { (p, body) =>
          ProjectMutations.removeDeviceInterface(p, read[RemoveDeviceInterfaceRequest](body).name)
        }
      // SIGMA F_0062 — a unit class's interfaces, and each instance's wiring of them.
      case ("PUT", "/api/project/class/interface") =>
        mutate(exchange) { (p, body) =>
          val r = read[ClassInterfaceRequest](body)
          InterfaceCodec.toModel(r.iface).flatMap(ProjectMutations.saveClassInterface(p, r.unitClass, r.previous, _))
        }
      case ("DELETE", "/api/project/class/interface") =>
        mutate(exchange) { (p, body) =>
          val r = read[RemoveClassInterfaceRequest](body)
          ProjectMutations.removeClassInterface(p, r.unitClass, r.name)
        }
      case ("PUT", "/api/project/unit/interface") =>
        mutate(exchange) { (p, body) =>
          val r = read[InterfaceBindingRequest](body)
          InterfaceCodec.toModel(r.binding).flatMap(ProjectMutations.setInterfaceBinding(p, r.cell, r.unit, _))
        }
      case ("DELETE", "/api/project/unit/interface") =>
        mutate(exchange) { (p, body) =>
          val r = read[RemoveInterfaceBindingRequest](body)
          ProjectMutations.removeInterfaceBinding(p, r.cell, r.unit, r.name)
        }
      case ("POST", "/api/project/scenario") =>
        mutate(exchange) { (p, body) =>
          ProjectMutations.addScenario(p, ScenarioCodec.toModel(read[ScenarioDto](body)))
        }

      case ("DELETE", "/api/project/scenario") =>
        mutate(exchange) { (p, body) =>
          ProjectMutations.removeScenario(p, read[RemoveScenarioRequest](body).name)
        }

      // Replaying is a *read*: it runs headless against a fresh value source and
      // touches neither the project nor any running simulation.
      case ("POST", "/api/project/scenario/run") =>
        val name = read[RemoveScenarioRequest](readBody(exchange)).name
        current.scenarios.find(_.name == name) match
          case None => respondJson(exchange, 400, errJson(s"unknown scenario '$name'"))
          case Some(sc) =>
            val resolved = current.flattenAll.getOrElse(current)
            val result   = ScenarioRunner.run(resolved.cells, sc, resolved.modes, resolved.wiring)
            respondJson(exchange, 200, write(ScenarioCodec.resultOf(result), indent = 2))

      // ── phase parameters and their wiring (M37.7) ────────────────────────
      case ("POST", "/api/project/phase/param") =>
        mutate(exchange) { (p, body) =>
          val r = read[AddPhaseParamRequest](body)
          ProjectMutations.addPhaseParam(p, r.cell, r.unit, r.phase, r.name, r.unitLabel, r.min, r.max, r.initial,
            r.paramKind, r.initialText)
        }

      // SIGMA F_0004 step 6 — a phase parameter's unit, range and starting value.
      case ("PUT", "/api/project/phase/param") =>
        mutate(exchange) { (p, body) =>
          val r = read[UpdatePhaseParamRequest](body)
          ProjectMutations.updatePhaseParam(p, r.cell, r.unit, r.phase, r.name, r.unitLabel, r.min, r.max, r.initial,
            r.initialText)
        }

      case ("DELETE", "/api/project/phase/param") =>
        mutate(exchange) { (p, body) =>
          val r = read[RemovePhaseParamRequest](body)
          ProjectMutations.removePhaseParam(p, r.cell, r.unit, r.phase, r.name)
        }

      case ("PUT", "/api/project/phase/wiring") =>
        mutate(exchange) { (p, body) =>
          val r = read[SetStatusWiringRequest](body)
          ProjectMutations.setStatusParamWiring(
            p, r.cell, r.unit, r.phase, r.state, r.em, r.phaseParam, r.emParam)
        }

      // ── I/O addressing (M36b) ────────────────────────────────────────────
      case ("GET", "/api/project/iomap") =>
        respondJson(exchange, 200, write(ProjectDto.toIoMap(current), indent = 2))

      case ("PUT", "/api/project/iomap") =>
        mutate(exchange) { (p, body) =>
          val req = read[SetIoAddressRequest](body)
          ProjectMutations.setIoAddress(p, req.tag, req.address, req.controller)
        }

      case ("DELETE", "/api/project/iomap") =>
        mutate(exchange) { (p, body) =>
          val req = read[ClearIoAddressRequest](body)
          ProjectMutations.clearIoAddress(p, req.tag, req.controller)
        }

      case ("PUT", "/api/project/iomap/unchecked") =>
        mutate(exchange) { (p, body) =>
          val req = read[SetIoUncheckedRequest](body)
          ProjectMutations.setIoUnchecked(p, req.tag, req.unchecked, req.controller)
        }

      // Writes into the project's `exports/`, exactly as the XML export and
      // generated code do (M34): an address list is a project artefact, so it
      // belongs beside the model rather than in the browser's downloads.
      case ("POST", "/api/project/iomap/export") =>
        val body = readBody(exchange)
        val explicit =
          if body.isBlank then None
          else Try(ujson.read(body)("path").str).toOption.filter(_.nonEmpty)
        val target: Either[String, Path] = explicit match
          case Some(s) => userPath(s)
          case None =>
            _origin.folder
              .map(d => confined(ProjectFolder.exportsDir(d).resolve(s"${ProjectFolder.projectName(d)}-iomap.csv")))
              .getOrElse(Left("no project folder — save the project first, or give an explicit path"))
        target.flatMap(ProjectMutations.exportIoCsv(current, _)) match
          case Right(p)  => respondJson(exchange, 200, ujson.Obj("path" -> p.toString).render())
          case Left(err) => respondJson(exchange, 400, errJson(err))

      // Preview never mutates — that is the whole reason it is a separate route
      // rather than a flag on the apply one (M36b.6).
      case ("POST", "/api/project/iomap/import/preview") =>
        IoCsv.parse(readBody(exchange)) match
          case Left(errs) =>
            respondJson(exchange, 200, write(IoImportPreview(Vector.empty, 0, errs.toVector), indent = 2))
          case Right(rows) =>
            respondJson(exchange, 200, write(IoImport.preview(current, rows), indent = 2))

      case ("POST", "/api/project/iomap/import/apply") =>
        mutate(exchange) { (p, body) =>
          IoCsv.parse(body).left.map(_.mkString("; ")).flatMap(IoImport.apply(p, _))
        }

      case ("PUT", "/api/project/status") =>
        mutate(exchange) { (p, body) =>
          val req = read[StatusMutationRequest](body)
          ProjectMutations.setDeviceStatus(p, req.cell, req.unit, req.phase, req.state, req.em, req.status)
        }

      case ("PUT", "/api/project/rename") =>
        mutate(exchange) { (p, body) =>
          val req = read[RenameRequest](body)
          req.kind match
            case "cell" => ProjectMutations.renameCell(p, req.cell, req.newName)
            case "unit" =>
              req.unit.toRight("missing 'unit' field").flatMap(u =>
                ProjectMutations.renameUnit(p, req.cell, u, req.newName))
            case "em" =>
              for
                u <- req.unit.toRight("missing 'unit' field")
                e <- req.em.toRight("missing 'em' field")
                r <- ProjectMutations.renameEm(p, req.cell, u, e, req.newName)
              yield r
            case other => Left(s"unknown rename kind '$other' (expected cell, unit, or em)")
        }

      case ("POST", "/api/project/cm") =>
        mutate(exchange) { (p, body) =>
          val req = read[AddCmRequest](body)
          ProjectMutations.addCm(p, req.cell, req.unit, req.em, req.cmType, req.tag, req.description, req.configText)
        }

      case ("DELETE", "/api/project/cm") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveCmRequest](body)
          ProjectMutations.removeCm(p, req.cell, req.unit, req.em, req.tag)
        }

      case ("POST", "/api/project/cell") =>
        mutate(exchange) { (p, body) =>
          val req = read[AddCellRequest](body)
          ProjectMutations.addCell(p, req.name, req.role)
        }

      case ("DELETE", "/api/project/cell") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveCellRequest](body)
          ProjectMutations.removeCell(p, req.name)
        }

      case ("POST", "/api/project/unit") =>
        mutate(exchange) { (p, body) =>
          val req = read[AddUnitRequest](body)
          ProjectMutations.addUnit(p, req.cell, req.id, req.role)
        }

      case ("DELETE", "/api/project/unit") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveUnitRequest](body)
          ProjectMutations.removeUnit(p, req.cell, req.unit)
        }

      case ("POST", "/api/project/em") =>
        mutate(exchange) { (p, body) =>
          val req = read[AddEmRequest](body)
          ProjectMutations.addEm(p, req.cell, req.unit, req.id, req.role, req.emClass)
        }

      case ("DELETE", "/api/project/em") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveEmRequest](body)
          ProjectMutations.removeEm(p, req.cell, req.unit, req.em)
        }

      // ── nested EM mutations (M26.6) ──────────────────────────────────────
      case ("POST", "/api/project/inner-em") =>
        mutate(exchange) { (p, body) =>
          val req = read[AddInnerEmRequest](body)
          ProjectMutations.addInnerEm(p, req.cell, req.unit, req.outerEm, req.id, req.role, req.emClass)
        }

      case ("DELETE", "/api/project/inner-em") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveInnerEmRequest](body)
          ProjectMutations.removeInnerEm(p, req.cell, req.unit, req.outerEm, req.innerEm)
        }

      case ("PUT", "/api/project/inner-em") =>
        mutate(exchange) { (p, body) =>
          val req = read[SetInnerEmRoleRequest](body)
          ProjectMutations.setInnerEmRole(p, req.cell, req.unit, req.outerEm, req.innerEm, req.role)
        }

      case ("POST", "/api/project/phase") =>
        mutate(exchange) { (p, body) =>
          val req = read[AddPhaseRequest](body)
          ProjectMutations.addPhase(p, req.cell, req.unit, req.name)
        }

      case ("PUT", "/api/project/phase") =>
        mutate(exchange) { (p, body) =>
          val req = read[RenamePhaseRequest](body)
          ProjectMutations.renamePhase(p, req.cell, req.unit, req.oldName, req.newName)
        }

      case ("DELETE", "/api/project/phase") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemovePhaseRequest](body)
          ProjectMutations.removePhase(p, req.cell, req.unit, req.name)
        }

      case ("PUT", "/api/project/description") =>
        mutate(exchange) { (p, body) =>
          val req = read[DescriptionRequest](body)
          req.kind match
            case "cell" => ProjectMutations.setCellDescription(p, req.cell, req.text)
            case "unit" =>
              req.unit.toRight("missing 'unit' field").flatMap(u =>
                ProjectMutations.setUnitDescription(p, req.cell, u, req.text))
            case "em" =>
              for
                u <- req.unit.toRight("missing 'unit' field")
                e <- req.em.toRight("missing 'em' field")
                r <- ProjectMutations.setEmDescription(p, req.cell, u, e, req.text)
              yield r
            case "cm" =>
              for
                u <- req.unit.toRight("missing 'unit' field")
                e <- req.em.toRight("missing 'em' field")
                t <- req.tag.toRight("missing 'tag' field")
                r <- ProjectMutations.setCmDescription(p, req.cell, u, e, t, req.text)
              yield r
            case other => Left(s"unknown description kind '$other' (expected cell, unit, em, or cm)")
        }

      case ("POST", "/api/project/parameter") =>
        mutate(exchange) { (p, body) =>
          val req = read[ParameterMutationRequest](body)
          ProjectMutations.addParameter(p, req.cell, req.unit, req.em, req.name, req.paramUnit, req.min, req.max, req.initial,
            req.paramKind, req.initialText)
        }

      // SIGMA F_0004 step 6 — a module parameter's starting value, the instance's on a bound one.
      case ("PUT", "/api/project/parameter/start") =>
        mutate(exchange) { (p, body) =>
          val req = read[SetParamStartRequest](body)
          ProjectMutations.setParamStart(p, req.cell, req.unit, req.em, req.name, req.value, req.text)
        }

      case ("PUT", "/api/project/parameter") =>
        mutate(exchange) { (p, body) =>
          val req = read[ParameterMutationRequest](body)
          ProjectMutations.updateParameter(p, req.cell, req.unit, req.em, req.name, req.paramUnit, req.min, req.max)
        }

      case ("DELETE", "/api/project/parameter") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveParameterRequest](body)
          ProjectMutations.removeParameter(p, req.cell, req.unit, req.em, req.name)
        }

      case ("POST", "/api/project/condition") =>
        mutate(exchange) { (p, body) =>
          val req = read[ConditionMutationRequest](body)
          ProjectMutations.addCondition(p, req)
        }

      case ("PUT", "/api/project/condition") =>
        mutate(exchange) { (p, body) =>
          val req = read[ConditionMutationRequest](body)
          ProjectMutations.updateCondition(p, req)
        }

      case ("DELETE", "/api/project/condition") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveConditionRequest](body)
          ProjectMutations.removeCondition(p, req.cell, req.unit, req.name)
        }

      case ("POST", "/api/project/condition/reorder") =>
        mutate(exchange) { (p, body) =>
          val req = read[ReorderConditionRequest](body)
          ProjectMutations.reorderCondition(p, req.cell, req.unit, req.fromIndex, req.toIndex)
        }

      case ("POST", "/api/project/state") =>
        mutate(exchange) { (p, body) =>
          val req = read[AddStateRequest](body)
          ProjectMutations.addState(p, req.cell, req.unit, req.em, req.name)
        }

      case ("PUT", "/api/project/state") =>
        mutate(exchange) { (p, body) =>
          val req = read[RenameStateRequest](body)
          ProjectMutations.renameState(p, req.cell, req.unit, req.em, req.oldName, req.newName)
        }

      case ("DELETE", "/api/project/state") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveStateRequest](body)
          ProjectMutations.removeState(p, req.cell, req.unit, req.em, req.name)
        }

      case ("POST", "/api/project/command") =>
        mutate(exchange) { (p, body) =>
          val req = read[SetCommandRequest](body)
          ProjectMutations.setCommand(p, req.cell, req.unit, req.em, req.state, req.cmTag,
            req.action, req.valueKind, req.valueParam, req.valueLiteral, req.guards, req.controller, req.controllerOutput)
        }

      case ("DELETE", "/api/project/command") =>
        mutate(exchange) { (p, body) =>
          val req = read[ClearCommandRequest](body)
          ProjectMutations.clearCommand(p, req.cell, req.unit, req.em, req.state, req.cmTag)
        }

      // SIGMA F_0074 — the states an EM state puts its direct children in.
      case ("POST", "/api/project/child-state") =>
        mutate(exchange) { (p, body) =>
          val req = read[SetChildStateRequest](body)
          ProjectMutations.setChildState(p, req.cell, req.unit, req.em, req.state, req.child, req.childState, req.params)
        }

      case ("DELETE", "/api/project/child-state") =>
        mutate(exchange) { (p, body) =>
          val req = read[ClearChildStateRequest](body)
          ProjectMutations.clearChildState(p, req.cell, req.unit, req.em, req.state, req.child)
        }

      case ("POST", "/api/project/status") =>
        mutate(exchange) { (p, body) =>
          val req = read[StatusMutationRequest](body)
          ProjectMutations.addDeviceStatus(p, req.cell, req.unit, req.phase, req.state, req.em, req.status)
        }

      case ("DELETE", "/api/project/status") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveDeviceStatusRequest](body)
          ProjectMutations.removeDeviceStatus(p, req.cell, req.unit, req.phase, req.state, req.em)
        }

      // ── phase inner-machine mutations (M17.6) ──────────────────────────────

      case ("POST", "/api/project/slot/convert-machine") =>
        mutate(exchange) { (p, body) =>
          val req = read[ConvertToMachineRequest](body)
          ProjectMutations.convertToMachine(p, req.cell, req.unit, req.phase, req.state)
        }

      case ("POST", "/api/project/slot/convert-flat") =>
        mutate(exchange) { (p, body) =>
          val req = read[ConvertToFlatRequest](body)
          ProjectMutations.convertToFlat(p, req.cell, req.unit, req.phase, req.state)
        }

      case ("POST", "/api/project/slot/substatus") =>
        mutate(exchange) { (p, body) =>
          val req = read[AddSubStatusRequest](body)
          ProjectMutations.addSubStatus(p, req.cell, req.unit, req.phase, req.state, req.subStatus)
        }

      case ("DELETE", "/api/project/slot/substatus") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveSubStatusRequest](body)
          ProjectMutations.removeSubStatus(p, req.cell, req.unit, req.phase, req.state, req.subStatus)
        }

      case ("PUT", "/api/project/slot/substatus") =>
        mutate(exchange) { (p, body) =>
          val req = read[RenameSubStatusRequest](body)
          ProjectMutations.renameSubStatus(p, req.cell, req.unit, req.phase, req.state, req.oldName, req.newName)
        }

      case ("PUT", "/api/project/slot/substatus/status") =>
        mutate(exchange) { (p, body) =>
          val req = read[SetSubStatusDeviceStatusRequest](body)
          ProjectMutations.setSubStatusDeviceStatus(p, req.cell, req.unit, req.phase, req.state, req.subStatus, req.em, req.emState)
        }

      case ("DELETE", "/api/project/slot/substatus/status") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveSubStatusDeviceStatusRequest](body)
          ProjectMutations.removeSubStatusDeviceStatus(p, req.cell, req.unit, req.phase, req.state, req.subStatus, req.em)
        }

      case ("POST", "/api/project/slot/transition") =>
        mutate(exchange) { (p, body) =>
          val req = read[AddTransitionRequest](body)
          ProjectMutations.addTransition(p, req.cell, req.unit, req.phase, req.state, req.condition, req.targetKind, req.targetName)
        }

      case ("DELETE", "/api/project/slot/transition") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveTransitionRequest](body)
          ProjectMutations.removeTransition(p, req.cell, req.unit, req.phase, req.state, req.condition)
        }

      // ── CM config mutations (M25.6) ──────────────────────────────────────

      case ("PUT", "/api/project/cm/config") =>
        mutate(exchange) { (p, body) =>
          val req = read[SetCmConfigParamRequest](body)
          ProjectMutations.setCmConfigParam(p, req.cell, req.unit, req.em, req.tag, req.param, req.value)
        }

      case ("DELETE", "/api/project/cm/config") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveCmConfigParamRequest](body)
          ProjectMutations.removeCmConfigParam(p, req.cell, req.unit, req.em, req.tag, req.param)
        }

      // SIGMA F_0010 — the text configuration fields.
      case ("PUT", "/api/project/cm/config/text") =>
        mutate(exchange) { (p, body) =>
          val req = read[SetCmConfigTextRequest](body)
          ProjectMutations.setCmConfigText(p, req.cell, req.unit, req.em, req.tag, req.field, req.value)
        }

      case ("DELETE", "/api/project/cm/config/text") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveCmConfigTextRequest](body)
          ProjectMutations.removeCmConfigText(p, req.cell, req.unit, req.em, req.tag, req.field)
        }

      // ── phase timer mutations (M24.5) ─────────────────────────────────────

      case ("POST", "/api/project/timer") =>
        mutate(exchange) { (p, body) =>
          val req = read[AddPhaseTimerRequest](body)
          ProjectMutations.addPhaseTimer(p, req.cell, req.unit, req.phase, req.name, req.kind, req.stateKey)
        }

      case ("DELETE", "/api/project/timer") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemovePhaseTimerRequest](body)
          ProjectMutations.removePhaseTimer(p, req.cell, req.unit, req.phase, req.name)
        }

      case ("PUT", "/api/project/timer") =>
        mutate(exchange) { (p, body) =>
          val req = read[RenamePhaseTimerRequest](body)
          ProjectMutations.renamePhaseTimer(p, req.cell, req.unit, req.phase, req.oldName, req.newName)
        }

      // ── class / instance mutations (M18.5) ────────────────────────────────

      case ("POST", "/api/project/class/unit") =>
        mutate(exchange) { (p, body) =>
          val req = read[AddUnitClassRequest](body)
          ProjectMutations.addUnitClass(p, req.name)
        }

      // No POST /api/project/class/em: minting an empty EM class was the route to a
      // shell nothing could fill (M30.2), and M40.7 removed it. An EM class now comes
      // from promoting a module that already works — see POST /api/project/promote/em.

      case ("DELETE", "/api/project/class") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveClassRequest](body)
          req.kind match
            case "unit" => ProjectMutations.removeUnitClass(p, req.name)
            case "em"   => ProjectMutations.removeEmClass(p, req.name)
            case "cell" => ProjectMutations.removeCellClass(p, req.name)
            case other  => Left(s"unknown class kind '$other' (expected unit, em, or cell)")
        }

      case ("PUT", "/api/project/class") =>
        mutate(exchange) { (p, body) =>
          val req = read[RenameClassRequest](body)
          req.kind match
            case "unit" => ProjectMutations.renameUnitClass(p, req.oldName, req.newName)
            case "em"   => ProjectMutations.renameEmClass(p, req.oldName, req.newName)
            case "cell" => ProjectMutations.renameCellClass(p, req.oldName, req.newName)
            case other  => Left(s"unknown class kind '$other' (expected unit, em, or cell)")
        }

      case ("POST", "/api/project/class/slot") =>
        mutate(exchange) { (p, body) =>
          val req = read[AddEmSlotRequest](body)
          ProjectMutations.addEmSlot(p, req.unitClassName, req.slotName, req.emClassName)
        }

      case ("DELETE", "/api/project/class/slot") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveEmSlotRequest](body)
          ProjectMutations.removeEmSlot(p, req.unitClassName, req.slotName)
        }

      case ("PUT", "/api/project/binding") =>
        mutate(exchange) { (p, body) =>
          val req = read[UpdateBindingRequest](body)
          ProjectMutations.updateEmBinding(p, req.cell, req.unit, req.slotName, req.tagBindings, req.paramOverrides)
        }

      case ("POST", "/api/project/fork") =>
        mutate(exchange) { (p, body) =>
          val req = read[ForkClassRequest](body)
          ProjectMutations.forkClass(p, req.cell, req.unit, req.newUnitClassName)
        }

      case ("POST", "/api/project/promote") =>
        mutate(exchange) { (p, body) =>
          val req = read[PromoteToClassRequest](body)
          ProjectMutations.promoteToClass(p, req.cell, req.unit, req.className)
        }

      case ("POST", "/api/project/promote/em") =>
        mutate(exchange) { (p, body) =>
          val req = read[PromoteEmToClassRequest](body)
          ProjectMutations.promoteEmToClass(p, req.cell, req.unit, req.em, req.className)
        }

      case ("POST", "/api/project/unbind/em") =>
        mutate(exchange) { (p, body) =>
          val req = read[UnbindEmRequest](body)
          ProjectMutations.unbindEm(p, req.cell, req.unit, req.em)
        }

      // ── element moves (M41) ─────────────────────────────────────────────────

      case ("POST", "/api/project/move/cm") =>
        move(exchange) { (p, body) =>
          val r = read[MoveCmRequest](body)
          // A control-module move never disturbs an overlay: overlays are bound to
          // equipment modules, and both of this move's endpoints are modules.
          ProjectMutations.moveCm(p, r.fromCell, r.fromUnit, r.fromEm, r.toCell, r.toUnit, r.toEm, r.tag)
            .map(res => (res, identity))
        }

      case ("POST", "/api/project/move/em") =>
        move(exchange) { (p, body) =>
          val r  = read[MoveEmRequest](body)
          val id = r.fromEm.split('/').lastOption.getOrElse("")   // "/" splits into nothing
          ProjectMutations.moveEm(p, r.fromCell, r.fromUnit, r.fromEm, r.toCell, r.toUnit, r.toParent)
            .map(res => (res, DiskLayout.followEm(_, r.fromCell, r.fromUnit, id, r.toCell, r.toUnit)))
        }

      case ("POST", "/api/project/move/unit") =>
        move(exchange) { (p, body) =>
          val r = read[MoveUnitRequest](body)
          ProjectMutations.moveUnit(p, r.fromCell, r.toCell, r.unit)
            .map(res => (res, DiskLayout.followUnit(_, r.fromCell, r.toCell, r.unit)))
        }

      // ── instantiate from class (M27.5) ──────────────────────────────────────

      case ("POST", "/api/project/class/cell") =>
        mutate(exchange) { (p, body) =>
          val req = read[AddCellClassRequest](body)
          ProjectMutations.addCellClass(p, req.name)
        }

      case ("POST", "/api/project/class/cell-slot") =>
        mutate(exchange) { (p, body) =>
          val req = read[AddUnitSlotRequest](body)
          ProjectMutations.addUnitSlot(p, req.cellClassName, req.slotName, req.unitClassName)
        }

      case ("DELETE", "/api/project/class/cell-slot") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveUnitSlotRequest](body)
          ProjectMutations.removeUnitSlot(p, req.cellClassName, req.slotName)
        }

      case ("POST", "/api/project/unit/from-class") =>
        mutate(exchange) { (p, body) =>
          val req = read[InstantiateUnitClassRequest](body)
          ProjectMutations.instantiateUnitClass(p, req.cell, req.newUnitId, req.unitClassName)
        }

      case ("POST", "/api/project/unit/assign-class") =>
        mutate(exchange) { (p, body) =>
          val req = read[AssignUnitClassRequest](body)
          ProjectMutations.assignUnitToClass(p, req.cell, req.unit, req.unitClassName)
        }

      case ("POST", "/api/project/cell/from-class") =>
        mutate(exchange) { (p, body) =>
          val req = read[InstantiateCellClassRequest](body)
          ProjectMutations.instantiateCellClass(p, req.cellClassName, req.newCellName)
        }

      case ("POST", "/api/project/em/from-class") =>
        mutate(exchange) { (p, body) =>
          val req = read[InstantiateEmClassRequest](body)
          ProjectMutations.instantiateEmClass(p, req.cell, req.unit, req.newEmId, req.emClassName)
        }

      // ── class-level phase / condition / status mutations (M22.9) ────────────

      case ("POST", "/api/project/class/phase") =>
        mutate(exchange) { (p, body) =>
          val req = read[AddClassPhaseRequest](body)
          ProjectMutations.addClassPhase(p, req.className, req.phaseName)
        }

      case ("DELETE", "/api/project/class/phase") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveClassPhaseRequest](body)
          ProjectMutations.removeClassPhase(p, req.className, req.phaseName)
        }

      case ("POST", "/api/project/class/condition") =>
        mutate(exchange) { (p, body) =>
          val req = read[ClassConditionMutationRequest](body)
          ProjectMutations.addClassCondition(p, req)
        }

      case ("PUT", "/api/project/class/condition") =>
        mutate(exchange) { (p, body) =>
          val req = read[ClassConditionMutationRequest](body)
          ProjectMutations.updateClassCondition(p, req)
        }

      case ("DELETE", "/api/project/class/condition") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveClassConditionRequest](body)
          ProjectMutations.removeClassCondition(p, req.className, req.name)
        }

      case ("POST", "/api/project/class/condition/reorder") =>
        mutate(exchange) { (p, body) =>
          val req = read[ReorderClassConditionRequest](body)
          ProjectMutations.reorderClassCondition(p, req.className, req.fromIndex, req.toIndex)
        }

      // ── the class-side editing surface completed by 1.24f ──────────────────
      case ("PUT", "/api/project/class/em/role") =>
        mutate(exchange) { (p, body) =>
          val req = read[SetEmClassRoleRequest](body)
          ProjectMutations.setEmClassDefaultRole(p, req.emClass, req.role)
        }

      case ("POST", "/api/project/class/em/inner-slot") =>
        mutate(exchange) { (p, body) =>
          val req = read[InnerEmSlotRequest](body)
          ProjectMutations.addInnerEmSlot(p, req.emClass, req.slotName, req.innerClass)
        }

      case ("DELETE", "/api/project/class/em/inner-slot") =>
        mutate(exchange) { (p, body) =>
          val req = read[InnerEmSlotRequest](body)
          ProjectMutations.removeInnerEmSlot(p, req.emClass, req.slotName)
        }

      case ("POST", "/api/project/class/status") =>
        mutate(exchange) { (p, body) =>
          val req = read[SetClassDeviceStatusRequest](body)
          ProjectMutations.setClassDeviceStatus(p, req.className, req.phaseName, req.outerState, req.slotName, req.stateName)
        }

      case ("DELETE", "/api/project/class/status") =>
        mutate(exchange) { (p, body) =>
          val req = read[RemoveClassDeviceStatusRequest](body)
          ProjectMutations.removeClassDeviceStatus(p, req.className, req.phaseName, req.outerState, req.slotName)
        }

      // M34.6 — with a body, New *is* the New Project dialog: it creates the
      // folder and writes the model, so the project is a project from the first
      // moment rather than after a save the user might not make. With no body it
      // keeps the pre-M34 behaviour of an unsaved skeleton, which the tests and
      // the "just show me something" path both rely on.
      case ("POST", "/api/project/new") =>
        val body = readBody(exchange)
        if body.isBlank then
          val p = ProjectMutations.newProject()
          mutationLock.synchronized { ref.set(p); _origin = ProjectOrigin.New }
          respondJson(exchange, 200, SigmaProject.encode(p, 2))
        else
          val req  = read[NewProjectRequest](body)
          val name = req.name.trim
          // SIGMA F_0122 — the name is checked before it is resolved: `..` named the destination's parent.
          folderNameProblem(name).toLeft(()).flatMap(_ => userPath(req.at)).map(_.resolve(name)).flatMap(confined).flatMap { d =>
            for
              _ <- Either.cond(ProjectFolder.candidates(d).isEmpty, (),
                     s"$d already contains a project")
              r <- ProjectFolder.createEmptyIn(d).left.map(_.message)
            yield (d, r._1)
          } match
            case Right((d, p)) =>
              mutationLock.synchronized { ref.set(p); _origin = ProjectOrigin.Folder(d) }
              respondJson(exchange, 200, SigmaProject.encode(p, 2))
            case Left(err) => respondJson(exchange, 400, errJson(err))

      // M34.7 — a file dropped on the browser is an *import*: the bytes arrive
      // without a path, so nothing here can be saved back to. Recording that as
      // `Imported` is what later makes Save ask for a folder instead of silently
      // overwriting whatever folder happened to be open before.
      case ("POST", "/api/project/load") =>
        val body = readBody(exchange)
        val name = query(exchange).getOrElse("name", "imported project")
        // Migrated, not only decoded (SIGMA D_0040): an older file dropped here skipped every step
        // that rewrites content.
        SigmaProject.readAnyVersion(body, xml = body.trim.startsWith("<"))
          .flatMap(ProjectMutations.validate) match
          case Right(p) =>
            mutationLock.synchronized {
              ref.set(p)
              _origin = ProjectOrigin.Imported(Path.of(name))
            }
            respondJson(exchange, 200, SigmaProject.encode(p, 2))
          case Left(err) =>
            respondJson(exchange, 400, errJson(err))

      // M34.6 — open a folder. A missing model is *not* an error here: it is a
      // question with three answers (create / choose a file / cancel), so it
      // comes back as data the dialog can render, with the candidates the folder
      // actually holds. Only a genuinely broken folder answers 400.
      case ("POST", "/api/project/open") =>
        withDir(exchange) { dir =>
          ProjectFolder.open(dir) match
            case Right((p, _)) => adoptOpened(exchange, dir, p)
            case Left(OpenError.NoProjectFile(d, expected, cands)) =>
              respondJson(exchange, 200, write(OpenFolderResponse(
                ok      = false,
                missing = Some(MissingModelNode(
                  dir        = d.toString,
                  expected   = expected.getFileName.toString,
                  candidates = cands.map(_.toString)))
              ), indent = 2))
            case Left(e) => respondJson(exchange, 400, errJson(e.message))
        }

      case ("POST", "/api/project/open/adopt") =>
        val body = readBody(exchange)
        val req  = read[AdoptModelRequest](body)
        (for
          dir  <- userPath(req.dir)
          file <- userPath(req.file)
          r    <- ProjectFolder.adoptInto(dir, file).left.map(_.message)
        yield (dir, r)) match
          case Right((dir, (p, _))) => adoptOpened(exchange, dir, p)
          case Left(err)            => respondJson(exchange, 400, errJson(err))

      case ("POST", "/api/project/open/empty") =>
        withDir(exchange) { dir =>
          ProjectFolder.createEmptyIn(dir) match
            case Right((p, _)) => adoptOpened(exchange, dir, p)
            case Left(e)       => respondJson(exchange, 400, errJson(e.message))
        }

      // M34.7 — XML is an export, not a save target. Default destination is the
      // project's own `exports/`, so "Export XML" needs no path in the common case.
      case ("POST", "/api/project/export/xml") =>
        val body = readBody(exchange)
        val (project, origin) = snapshot
        val explicit =
          if body.isBlank then None
          else Try(ujson.read(body)("path").str).toOption.filter(_.nonEmpty)
        val target: Either[String, Path] = explicit match
          case Some(s) => userPath(s)
          case None =>
            origin.folder
              .map(d => confined(ProjectFolder.exportsDir(d).resolve(s"${ProjectFolder.projectName(d)}.xml")))
              .getOrElse(Left("no project folder — save the project first, or give an explicit path"))
        target.flatMap { p =>
          Option(p.getParent).foreach(Files.createDirectories(_))
          ProjectMutations.exportXml(project, p).map(_ => p)
        } match
          case Right(p)  => respondJson(exchange, 200, ujson.Obj("path" -> p.toString).render())
          case Left(err) => respondJson(exchange, 400, errJson(err))

      // M34.5 — a project is a folder, so Save writes a folder and nothing else.
      //
      // With no body: save into the current folder, or refuse if there is none.
      // "No folder" is not an error the user can do nothing about — it is the
      // signal for the front end to run Save As, so the message says so.
      //
      // With `{"path": …}`: Save As. `path` is the folder to create or reuse; the
      // model inside it is named after it. A bare `.json` is never written again.
      case ("POST", "/api/project/save") =>
        val body = readBody(exchange)
        val requested: Option[Either[String, Path]] =
          Option.when(!body.isBlank)(
            try userPath(ujson.read(body)("path").str)
            catch case e: Exception => Left(s"bad request: ${e.getMessage}"))

        // SIGMA F_0122 — under the lock an Open takes: the folder, the project written into it and the
        // origin adopted afterwards are one state, never project B into the folder of A.
        mutationLock.synchronized {
          requested.getOrElse(_origin.folder.toRight(
            s"${_origin.describe}: choose a destination folder (Save As)")).flatMap { dir =>
            val layout = _origin.folder.map(DiskLayoutStore.read).getOrElse(DiskLayout.empty)
            for
              _ <- Either.cond(!Files.isRegularFile(dir), (),
                     s"$dir is a file; a project is a folder (M34)")
              _ <- (if Files.isDirectory(dir) then Right(()) else
                     Try(Files.createDirectories(dir)).toEither.left.map(_.getMessage).map(_ => ()))
              // Carry the view state across a Save As, so overlays and fold state
              // follow the project rather than being lost on first save.
              _ <- ProjectFolder.save(dir, ref.get(), layout)
            yield
              _origin = ProjectOrigin.Folder(dir)
              dir
          }
        } match
          case Right(dir) =>
            respondJson(exchange, 200,
              ujson.Obj("path" -> ProjectFolder.projectFile(dir).toString,
                        "folder" -> dir.toString).render())
          case Left(err) =>
            respondJson(exchange, 400, errJson(err))

      // SIGMA F_0125 — what the selector offers: the installed platforms, in their order.
      case ("GET", "/api/project/platforms") =>
        respondJson(exchange, 200, write(platforms.all.map(p => PlatformNode(p.name, p.label)), indent = 2))

      case ("POST", "/api/project/generate") =>
        val q = query(exchange)
        q.get("platform") match
          case None => respondJson(exchange, 400, errJson("missing 'platform' query parameter"))
          case Some(pl) =>
            platforms.named(pl) match
              case Left(err) => respondJson(exchange, 400, errJson(err))
              case Right(platform) =>
                // SIGMA F_0122 — one snapshot: the project generated and the folder it lands in.
                val (project, origin) = snapshot
                // M34.8 — with no `out`, generated code lands inside the project
                // folder at `exports/<platform>/`, so artifacts stay with the
                // project that produced them. `out` still overrides, and an
                // imported or unsaved project has no folder, so it keeps the old
                // working-directory default rather than failing.
                val out = q.get("out").map(outPath(_, origin.folder)).getOrElse(
                  confined(origin.folder.map(ProjectFolder.exportsDir(_, pl)).orElse(root).getOrElse(Path.of("."))))
                out match
                  case Left(err) => respondJson(exchange, 400, errJson(err))
                  case Right(outDir) =>
                    // SIGMA F_0125 — the CLI's run body: layout, `Generator.source` (SIGMA §1.25c, SIGMA F_0095),
                    // the batched indices (SIGMA F_0011) and the guard (M39.2). `?force=true` is the
                    // HMI's `--force`, `?cmLayout=` its `--cm-layout`.
                    val forced = q.get("force").contains("true")
                    GenerateRun.run(platform, project, outDir, origin.folder, forced, q.get("cmLayout")) match
                      // An unknown or unsupported layout is a bad request.
                      case Left(GenerateRefused.Layout(err)) => respondJson(exchange, 400, errJson(err))
                      // 422: the request and the destination are both fine — the
                      // *project* cannot be resolved, so there is nothing to emit.
                      case Left(GenerateRefused.Unresolved(errs)) =>
                        respondJson(exchange, 422, errJson(errs.mkString("; ")))
                      // SIGMA F_0111, SIGMA F_0119 — 422: a name in the project would place a file outside
                      // the destination, or two files on one path; the project needs changing.
                      case Left(GenerateRefused.Output(refusal @ (_: OutsideOutput | _: DuplicatePaths))) =>
                        respondJson(exchange, 422, errJson(refusal.message))
                      // 409, not 400: the request is well-formed and the project is fine — the
                      // *destination* is in a state that needs a decision, which is Conflict.
                      case Left(GenerateRefused.Output(refusal)) =>
                        respondJson(exchange, 409, errJson(refusal.message))
                      case Right(result) =>
                        respondJson(exchange, 200,
                          write(GenerateResponse(pl, outDir.toString, result.files.map(_.path), result.notes), indent = 2))

      case _ =>
        respondJson(exchange, 404, errJson(s"no route for $method $path"))

  // ── folder-open helpers (M34.6) ────────────────────────────────────────────

  /** Characters Windows forbids in a file name. Checked here rather than left to
    * the filesystem so the message names the problem instead of surfacing an
    * `InvalidPathException` from three layers down. */
  private val IllegalNameChars = Vector("/", "\\", ":", "*", "?", "\"", "<", ">", "|")

  /** Why a trimmed `name` cannot name a new project's folder, if it cannot. Beside the characters
    * Windows forbids: `.` and `..` name a folder that already exists, and Windows drops a trailing
    * dot, so `Tank.` would be created as `Tank` (SIGMA F_0122). With these refused the name is one path
    * element, so the folder is always a child of the destination. */
  private def folderNameProblem(name: String): Option[String] =
    if name.isEmpty then Some("project name is required")
    else if IllegalNameChars.exists(name.contains) then
      Some(s"'$name' cannot be a folder name (avoid ${IllegalNameChars.mkString(" ")})")
    else if name == "." || name == ".." then
      Some(s"'$name' cannot be a folder name: it names a folder that already exists")
    else if name.endsWith(".") then
      Some(s"'$name' cannot be a folder name: Windows drops a trailing dot")
    else None

  /** The project and where it came from, read together under the lock every Open takes, so a
    * request that uses both never pairs one project with another's folder (SIGMA F_0122). */
  private def snapshot: (SigmaProject, ProjectOrigin) = mutationLock.synchronized((ref.get(), _origin))

  /** Read `{"dir": …}` and run `f` on the validated path. */
  private def withDir(exchange: HttpExchange)(f: Path => Unit): Unit =
    val body = readBody(exchange)
    Try(read[OpenFolderRequest](body)).toEither.left.map(_.getMessage)
      .flatMap(r => userPath(r.dir)) match
      case Right(dir) => f(dir)
      case Left(err)  => respondJson(exchange, 400, errJson(err))

  /** Bind the session to a folder that has just been opened, and answer with the
    * hierarchy — the caller has no reason to re-fetch what this already knows. */
  private def adoptOpened(exchange: HttpExchange, dir: Path, p: SigmaProject): Unit =
    mutationLock.synchronized { ref.set(p); _origin = ProjectOrigin.Folder(dir) }
    respondJson(exchange, 200, write(OpenFolderResponse(ok = true), indent = 2))

  // ── library handler (M19) ─────────────────────────────────────────────────

  /** Handler for the `/api/library` context.  Reads/writes the global library;
    * the save and instantiate routes access the current in-memory project. */
  val libraryHandler: HttpHandler = (exchange: HttpExchange) =>
    try routeLibrary(exchange)
    catch case e: Exception => respondThrowable(exchange, 500, e)

  private def routeLibrary(exchange: HttpExchange): Unit =
    val method   = exchange.getRequestMethod
    val fullPath = exchange.getRequestURI.getPath          // e.g. /api/library/unit/Valve
    val sub      = fullPath.stripPrefix("/api/library").stripPrefix("/")
    val parts    = if sub.isEmpty then List.empty else sub.split("/", 3).toList

    (method, parts) match

      case ("GET", List() | List("")) =>
        val metas = LibraryStore.list().map(m =>
          LibraryEntryMetaNode(m.kind.slug, m.name, m.description, m.version, m.updatedAt)
        )
        respondJson(exchange, 200, write(metas, indent = 2))

      case ("POST", List("save")) =>
        val body = readBody(exchange)
        val req  = read[SaveToLibraryRequest](body)
        val now  = System.currentTimeMillis()
        LibraryKind.fromSlug(req.kind) match
          case Left(err) => respondJson(exchange, 400, errJson(err))
          case Right(kind) =>
            val result: Either[String, Unit] = kind match
              case LibraryKind.Unit =>
                val meta = LibraryEntryMeta(LibraryKind.Unit, req.className, req.description, req.version, now)
                LibraryEntry.unitBundle(current.classes, req.className, meta).flatMap(LibraryStore.saveUnit)
              case LibraryKind.Cell =>
                val meta = LibraryEntryMeta(LibraryKind.Cell, req.className, req.description, req.version, now)
                LibraryEntry.cellBundle(current.classes, req.className, meta).flatMap(LibraryStore.saveCell)
              case LibraryKind.Em =>
                current.classes.emClasses.get(req.className).toRight(s"EM class '${req.className}' not found").flatMap { ec =>
                  val meta = LibraryEntryMeta(LibraryKind.Em, req.className, req.description, req.version, now)
                  LibraryStore.saveEm(it.grypho.scala.sigma.persistence.EmLibraryEntry(meta, ec))
                }
              case LibraryKind.Cm =>
                Left("saving a standalone CM shape is not supported — save its parent EmClass instead")
            result match
              case Right(_)  => respondJson(exchange, 200, """{"ok":true}""")
              case Left(err) => respondJson(exchange, 400, errJson(err))

      case ("DELETE", List(kind, name)) =>
        LibraryKind.fromSlug(kind) match
          case Left(err) => respondJson(exchange, 400, errJson(err))
          case Right(k)  =>
            // SIGMA F_0152 — an entry that is not there is 404, not a 204 that says it was removed.
            if LibraryStore.delete(k, name) then exchange.sendResponseHeaders(204, -1)
            else respondJson(exchange, 404, errJson(s"no ${k.slug} library entry named '$name'"))

      case ("POST", List("instantiate")) =>
        val body = readBody(exchange)
        val req  = read[InstantiateFromLibraryRequest](body)
        LibraryKind.fromSlug(req.kind) match
          case Left(err) => respondJson(exchange, 400, errJson(err))
          case Right(kind) =>
            val mutResult: Either[String, SigmaProject] = kind match
              case LibraryKind.Unit =>
                LibraryStore.getUnit(req.name).toRight(s"library entry '${req.name}' not found").flatMap { entry =>
                  mutationLock.synchronized {
                    ProjectMutations.instantiateUnitClass(ref.get(), entry) match
                      case Right(p) => ref.set(p); Right(p)
                      case Left(e)  => Left(e)
                  }
                }
              case LibraryKind.Em =>
                LibraryStore.getEm(req.name).toRight(s"library entry '${req.name}' not found").flatMap { entry =>
                  mutationLock.synchronized {
                    ProjectMutations.instantiateEmClass(ref.get(), entry) match
                      case Right(p) => ref.set(p); Right(p)
                      case Left(e)  => Left(e)
                  }
                }
              case LibraryKind.Cm =>
                LibraryStore.getCm(req.name).toRight(s"library entry '${req.name}' not found").flatMap { entry =>
                  mutationLock.synchronized {
                    ProjectMutations.instantiateCmClass(ref.get(), entry) match
                      case Right(p) => ref.set(p); Right(p)
                      case Left(e)  => Left(e)
                  }
                }
              case LibraryKind.Cell =>
                LibraryStore.getCell(req.name).toRight(s"library entry '${req.name}' not found").flatMap { entry =>
                  mutationLock.synchronized {
                    ProjectMutations.instantiateCellClass(ref.get(), entry) match
                      case Right(p) => ref.set(p); Right(p)
                      case Left(e)  => Left(e)
                  }
                }
            mutResult match
              case Right(p)  => respondJson(exchange, 200, write(ProjectDto.toHierarchy(p), indent = 2))
              case Left(err) => respondJson(exchange, 400, errJson(err))

      case _ =>
        respondJson(exchange, 404, errJson(s"no route for $method /api/library/$sub"))

  // ── mutation plumbing ──────────────────────────────────────────────────────

  /** Parse the request body with `f` under the mutation lock, commit the new
    * project on `Right`, and answer 200 (project) or 400 (error).
    *
    * What `f` throws is left to the handler (F_0022): a body that does not decode is a 400, anything
    * else a failure of the server's, logged and answered 500. Either way nothing is committed. */
  private def mutate(exchange: HttpExchange)(
      f: (SigmaProject, String) => Either[String, SigmaProject]
  ): Unit =
    val body = readBody(exchange)
    val result = mutationLock.synchronized {
      f(ref.get(), body) match
        case Right(p) => ref.set(p); Right(p)
        case Left(e)  => Left(e)
    }
    result match
      case Right(p)  => respondJson(exchange, 200, SigmaProject.encode(p, 2))
      case Left(err) => respondJson(exchange, 400, errJson(err))

  /** Apply a move, carry the P&ID overlays with it, and answer with the notes (M41).
    *
    * Two writes behind one lock: the project, through the same path every mutation
    * takes, and the view-state sidecar beside it. `ProjectMutations` never learns
    * about `layout.json` — it is a function of `SigmaProject` alone (SIGMA §5.24) — so
    * this is the seam, where both are already in scope.
    *
    * Answers with [[MoveResultResponse]] rather than the project: the caller
    * re-reads the hierarchy anyway, and "two commands were dropped" appears
    * nowhere in it. */
  private def move(exchange: HttpExchange)(
      f: (SigmaProject, String) => Either[String, (MoveResult, DiskLayout => DiskLayout)]
  ): Unit =
    val body = readBody(exchange)
    val result = mutationLock.synchronized {
      f(ref.get(), body) match
        case Right((res, relocate)) =>
          // The one that can fail goes first (F_0022): a move whose overlays cannot be written is not
          // made, so asking again does not move twice.
          _origin.folder.foreach(dir => DiskLayoutStore.write(dir, relocate(DiskLayoutStore.read(dir))))
          ref.set(res.project)
          Right(res)
        case Left(e) => Left(e)
    }
    result match
      case Right(res) => respondJson(exchange, 200, write(MoveResultResponse(res.messages)))
      case Left(err)  => respondJson(exchange, 400, errJson(err))

  // ── HTTP plumbing ──────────────────────────────────────────────────────────
  // Body reading, JSON responses, the error envelope, and query parsing are
  // shared via `HttpSupport` (imported above); only the domain-specific
  // path-safety check lives here.

  /** `raw` normalised, refusing a relative path that climbs out of where it is resolved. */
  private def parsePath(raw: String): Either[String, Path] =
    Try(Path.of(raw).normalize()).toEither.left.map(e => s"not a path: '$raw' (${e.getMessage})").flatMap { p =>
      if p.startsWith("..") then Left(s"path traversal rejected: '$raw'")
      else Right(p)
    }

  /** `p`, when [[root]] is not set or `p` is under it (F_0054). */
  private def confined(p: Path): Either[String, Path] =
    root.filterNot(RealPath.isUnder(p, _)).map(r =>
      s"'$p' is outside $r, the folder this HMI is confined to").toLeft(p)

  /** A path the user chose — a folder to open or save, a file to export to. Without a [[root]] an
    * absolute path passes: the HMI serves the user's own machine, and choosing any folder there is
    * theirs to do (SIGMA F_0111; it was called `safePath`, which promised more than it checks). */
  private def userPath(raw: String): Either[String, Path] =
    parsePath(raw).map(p => root.fold(p)(_.resolve(p))).flatMap(confined)

  /** Where `generate` writes: a relative path is under the project folder when there is one, rather
    * than the server's working directory (SIGMA F_0111). */
  private def outPath(raw: String, folder: Option[Path]): Either[String, Path] =
    parsePath(raw).map(p => folder.orElse(root).fold(p)(_.resolve(p).normalize)).flatMap(confined)
