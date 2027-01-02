package it.grypho.scala.sigma.hmifrontend

import it.grypho.scala.sigma.hmicore.*
import org.scalajs.dom
import upickle.default.*

import scala.concurrent.{ExecutionContext, Future}
import scala.scalajs.js
import scala.scalajs.js.Thenable.Implicits.*

/** Typed HTTP client over the `/api/project` REST endpoints.
  *
  * Every mutating method fetches the updated [[it.grypho.scala.sigma.hmicore.HierarchyResponse HierarchyResponse]] on success so
  * the caller receives a ready-to-render snapshot.  On error it returns
  * [[Left]]([[it.grypho.scala.sigma.hmicore.MutationError MutationError]]) and leaves the server state untouched.
  */
object ProjectService:

  /** Through [[Http.fetch]]: a server that cannot be reached answers as a refusal (SIGMA F_0155). */
  private def req(method: String, path: String, body: Option[String] = None)(using ExecutionContext): Future[dom.Response] =
    val init = js.Dynamic.literal("method" -> method.asInstanceOf[js.Any])
    body.foreach { b =>
      init.updateDynamic("headers")(
        js.Dictionary("Content-Type" -> "application/json").asInstanceOf[js.Any]
      )
      init.updateDynamic("body")(b.asInstanceOf[js.Any])
    }
    Http.fetch(path, init.asInstanceOf[dom.RequestInit])

  private def bodyOrError[T](resp: dom.Response, parse: String => T)(using ExecutionContext): Future[Either[MutationError, T]] =
    resp.text().toFuture.map { text =>
      if resp.ok then
        try Right(parse(text))
        catch case e: Exception => Left(MutationError(s"Parse error: ${e.getMessage}"))
      else
        try Left(read[MutationError](text))
        catch case _ => Left(MutationError(s"HTTP ${resp.status}"))
    }

  /** How many times the hierarchy was asked for, and the answer to the latest question answered. */
  private var asked  = 0
  private var newest = Option.empty[(Int, HierarchyResponse)]

  /** The project's tree. An answer that arrives after the answer to a later question is replaced by
    * that one (F_0035): shown in order of arrival, a slow one hid the edit made meanwhile. */
  def getHierarchy()(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    asked += 1
    val n = asked
    req("GET", "/api/project/hierarchy").flatMap(bodyOrError(_, read[HierarchyResponse](_))).map(_.map { h =>
      newest match
        case Some((m, later)) if m > n => later
        case _                         => newest = Some(n -> h); h
    })

  private def mutate(method: String, path: String, body: Option[String])(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    req(method, path, body).flatMap { resp =>
      if resp.ok then getHierarchy()
      else resp.text().toFuture.map { text =>
        try Left(read[MutationError](text))
        catch case _ => Left(MutationError(s"HTTP ${resp.status}"))
      }
    }

  def setStatus(r: StatusMutationRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/status", Some(write(r)))

  def rename(r: RenameRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/rename", Some(write(r)))

  def addCm(r: AddCmRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/cm", Some(write(r)))

  def removeCm(r: RemoveCmRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/cm", Some(write(r)))

  def setCmConfigParam(r: SetCmConfigParamRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/cm/config", Some(write(r)))

  def removeCmConfigParam(r: RemoveCmConfigParamRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/cm/config", Some(write(r)))

  def setCmConfigText(r: SetCmConfigTextRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/cm/config/text", Some(write(r)))

  def removeCmConfigText(r: RemoveCmConfigTextRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/cm/config/text", Some(write(r)))

  // ── advanced controllers (SIGMA F_0095) ──

  def addAdvancedController(r: AddAdvancedControllerRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/cm/ac", Some(write(r)))

  def setAdvancedController(r: SetAdvancedControllerRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/cm/ac", Some(write(r)))

  def addAca(r: AcaRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/aca", Some(write(r)))

  def setAcaDescription(r: AcaRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/aca", Some(write(r)))

  def renameAca(r: RenameAcaRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/aca/rename", Some(write(r)))

  def removeAca(name: String)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/aca", Some(write(RemoveAcaRequest(name))))

  // ── reverse-import reconciliation (M39.6) ─────────────────────────────────

  /** Classify what importing this edited file would change. Mutates nothing. */
  def previewReverse(cell: String, content: String, fileName: String)(using ExecutionContext)
      : Future[Either[MutationError, ReversePreviewDto]] =
    req("POST", "/api/project/reverse/preview",
        Some(write(ReverseImportRequest(cell, content, fileName))))
      .flatMap(bodyOrError(_, read[ReversePreviewDto](_)))

  def applyReverse(cell: String, content: String, fileName: String)(using ExecutionContext)
      : Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/reverse/apply",
           Some(write(ReverseImportRequest(cell, content, fileName))))

  // ── scenarios (M38.6 / M38.9) ─────────────────────────────────────────────

  // No list call: scenarios arrive on the hierarchy with the rest of the
  // project, so the panel renders from `hierVar` and does no I/O on mount.
  // ── controllers (SIGMA F_0048) ──

  def addController(r: ControllerRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/controller", Some(write(r)))

  def setControllerPlc(r: ControllerRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/controller", Some(write(r)))

  def renameController(r: RenameControllerRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/controller/rename", Some(write(r)))

  def removeController(name: String)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/controller", Some(write(RemoveControllerRequest(name))))

  def assignController(r: AssignControllerRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/controller/assign", Some(write(r)))

  // ── interfaces (SIGMA F_0056) ──

  def setControllerId(r: ControllerIdRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/controller/id", Some(write(r)))

  def setControllerConnection(r: ControllerConnectionRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/controller/connection", Some(write(r)))

  def saveInterface(r: SaveInterfaceRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/interface", Some(write(r)))

  def removeInterface(name: String)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/interface", Some(write(RemoveInterfaceRequest(name))))

  // ── interfaces to devices outside the project (SIGMA F_0063) ──

  def saveDeviceInterface(r: SaveDeviceInterfaceRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/device-interface", Some(write(r)))

  def removeDeviceInterface(name: String)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/device-interface", Some(write(RemoveDeviceInterfaceRequest(name))))

  // ── interfaces declared on unit classes (SIGMA F_0062) ──

  def saveClassInterface(r: ClassInterfaceRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/class/interface", Some(write(r)))

  def removeClassInterface(unitClass: String, name: String)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/class/interface", Some(write(RemoveClassInterfaceRequest(unitClass, name))))

  def setInterfaceBinding(r: InterfaceBindingRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/unit/interface", Some(write(r)))

  def removeInterfaceBinding(cell: String, unit: String, name: String)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/unit/interface", Some(write(RemoveInterfaceBindingRequest(cell, unit, name))))

  def addScenario(s: ScenarioDto)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/scenario", Some(write(s)))

  def removeScenario(name: String)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/scenario", Some(write(RemoveScenarioRequest(name))))

  /** Replaying is a read: it neither mutates the project nor disturbs a run. */
  def runScenario(name: String)(using ExecutionContext): Future[Either[MutationError, ScenarioResultDto]] =
    req("POST", "/api/project/scenario/run", Some(write(RemoveScenarioRequest(name))))
      .flatMap(bodyOrError(_, read[ScenarioResultDto](_)))

  // ── phase parameters and their wiring (M37.7) ─────────────────────────────

  def addPhaseParam(r: AddPhaseParamRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/phase/param", Some(write(r)))

  /** SIGMA F_0004 step 6 — a phase parameter's unit, range and starting value. */
  def updatePhaseParam(r: UpdatePhaseParamRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/phase/param", Some(write(r)))

  def removePhaseParam(r: RemovePhaseParamRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/phase/param", Some(write(r)))

  def setStatusWiring(r: SetStatusWiringRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/phase/wiring", Some(write(r)))

  // ── I/O addressing (M36b) ──────────────────────────────────────────────────
  // These do not go through `mutate`: the addressing screen renders from
  // `IoMapResponse`, not from the hierarchy, so refetching the tree after every
  // keystroke-committed address would be work nothing displays.

  def getIoMap()(using ExecutionContext): Future[Either[MutationError, IoMapResponse]] =
    req("GET", "/api/project/iomap").flatMap(bodyOrError(_, read[IoMapResponse](_)))

  private def ioMutate(method: String, path: String, body: String)(using ExecutionContext)
      : Future[Either[MutationError, IoMapResponse]] =
    req(method, path, Some(body)).flatMap { resp =>
      if resp.ok then getIoMap()
      else resp.text().toFuture.map { text =>
        try Left(read[MutationError](text))
        catch case _ => Left(MutationError(s"HTTP ${resp.status}"))
      }
    }

  // SIGMA F_0143 — each names the controller whose map it edits: the row's.
  def setIoAddress(tag: String, address: String, controller: String = "")(using ExecutionContext)
      : Future[Either[MutationError, IoMapResponse]] =
    ioMutate("PUT", "/api/project/iomap", write(SetIoAddressRequest(tag, address, controller)))

  def clearIoAddress(tag: String, controller: String = "")(using ExecutionContext): Future[Either[MutationError, IoMapResponse]] =
    ioMutate("DELETE", "/api/project/iomap", write(ClearIoAddressRequest(tag, controller)))

  def setIoUnchecked(tag: String, unchecked: Boolean, controller: String = "")(using ExecutionContext)
      : Future[Either[MutationError, IoMapResponse]] =
    ioMutate("PUT", "/api/project/iomap/unchecked", write(SetIoUncheckedRequest(tag, unchecked, controller)))

  /** Writes `exports/<name>-iomap.csv` inside the project folder and answers
    * where it went, like the XML export — the file is a project artefact, not a
    * browser download. */
  def exportIoCsv()(using ExecutionContext): Future[Either[MutationError, String]] =
    req("POST", "/api/project/iomap/export").flatMap(bodyOrError(_, ujson.read(_)("path").str))

  def previewIoImport(csv: String)(using ExecutionContext): Future[Either[MutationError, IoImportPreview]] =
    req("POST", "/api/project/iomap/import/preview", Some(csv))
      .flatMap(bodyOrError(_, read[IoImportPreview](_)))

  def applyIoImport(csv: String)(using ExecutionContext): Future[Either[MutationError, IoMapResponse]] =
    ioMutate("POST", "/api/project/iomap/import/apply", csv)

  def setDescription(r: DescriptionRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/description", Some(write(r)))

  def newProject()(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/new", None)

  /** Import a project file's *contents*. The name is passed for display only —
    * the browser gives no path, so nothing can be saved back to it (M34.7). */
  def load(body: String, fileName: String = "imported project")(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", s"/api/project/load?name=${js.URIUtils.encodeURIComponent(fileName)}", Some(body))

  /** Where the open project came from — decides what `Save` means (M34.4). */
  def origin()(using ExecutionContext): Future[Either[MutationError, ProjectOriginNode]] =
    req("GET", "/api/project/origin").flatMap(bodyOrError(_, read[ProjectOriginNode](_)))

  def save()(using ExecutionContext): Future[Either[MutationError, String]] =
    req("POST", "/api/project/save").flatMap { resp =>
      resp.text().toFuture.map { text =>
        if resp.ok then Right(text)
        else try Left(read[MutationError](text)) catch case _ => Left(MutationError(s"HTTP ${resp.status}"))
      }
    }

  def saveAs(path: String)(using ExecutionContext): Future[Either[MutationError, String]] =
    // SIGMA F_0155 — through ujson, which escapes what a path may hold; by hand only `\` and `"` were.
    req("POST", "/api/project/save", Some(ujson.write(ujson.Obj("path" -> path)))).flatMap { resp =>
      resp.text().toFuture.map { text =>
        if resp.ok then Right(text)
        else try Left(read[MutationError](text)) catch case _ => Left(MutationError(s"HTTP ${resp.status}"))
      }
    }

  /** The platforms the server can generate, in its order (SIGMA F_0125). */
  def platforms()(using ExecutionContext): Future[Either[MutationError, Vector[PlatformNode]]] =
    req("GET", "/api/project/platforms").flatMap(bodyOrError(_, read[Vector[PlatformNode]](_)))

  def generate(platform: String)(using ExecutionContext): Future[Either[MutationError, GenerateResponse]] =
    req("POST", s"/api/project/generate?platform=$platform").flatMap(bodyOrError(_, read[GenerateResponse](_)))

  // ── folder projects (M34.6) ───────────────────────────────────────────────

  /** Create `<at>/<name>/` and open it. Unlike [[newProject]] the result is a
    * real project folder, so `Save` works straight away. */
  def newProjectIn(name: String, at: String)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/new", Some(write(NewProjectRequest(name, at))))

  /** Open a project folder. A folder with no model answers `ok = false` and the
    * candidates — a question for the user, not an error (M34.1b). */
  def openFolder(dir: String)(using ExecutionContext): Future[Either[MutationError, OpenFolderResponse]] =
    req("POST", "/api/project/open", Some(write(OpenFolderRequest(dir))))
      .flatMap(bodyOrError(_, read[OpenFolderResponse](_)))

  def adoptModel(dir: String, file: String)(using ExecutionContext): Future[Either[MutationError, OpenFolderResponse]] =
    req("POST", "/api/project/open/adopt", Some(write(AdoptModelRequest(dir, file))))
      .flatMap(bodyOrError(_, read[OpenFolderResponse](_)))

  def createEmptyIn(dir: String)(using ExecutionContext): Future[Either[MutationError, OpenFolderResponse]] =
    req("POST", "/api/project/open/empty", Some(write(OpenFolderRequest(dir))))
      .flatMap(bodyOrError(_, read[OpenFolderResponse](_)))

  /** Export XML into the project's `exports/`; returns the path written (M34.7). */
  def exportXml()(using ExecutionContext): Future[Either[MutationError, String]] =
    req("POST", "/api/project/export/xml").flatMap(bodyOrError(_, ujson.read(_)("path").str))

  // ── structural mutations (M13.3) ──────────────────────────────────────────

  def addCell(r: AddCellRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/cell", Some(write(r)))

  def removeCell(r: RemoveCellRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/cell", Some(write(r)))

  def addUnit(r: AddUnitRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/unit", Some(write(r)))

  def removeUnit(r: RemoveUnitRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/unit", Some(write(r)))

  def addEm(r: AddEmRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/em", Some(write(r)))

  def removeEm(r: RemoveEmRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/em", Some(write(r)))

  def addInnerEm(r: AddInnerEmRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/inner-em", Some(write(r)))

  def removeInnerEm(r: RemoveInnerEmRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/inner-em", Some(write(r)))

  def setInnerEmRole(r: SetInnerEmRoleRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/inner-em", Some(write(r)))

  def addPhase(r: AddPhaseRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/phase", Some(write(r)))

  def removePhase(r: RemovePhaseRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/phase", Some(write(r)))

  def renamePhase(r: RenamePhaseRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/phase", Some(write(r)))

  def addParameter(r: ParameterMutationRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/parameter", Some(write(r)))

  def updateParameter(r: ParameterMutationRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/parameter", Some(write(r)))

  /** SIGMA F_0004 step 6 — a module parameter's starting value; the instance's on a bound one. */
  def setParamStart(r: SetParamStartRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/parameter/start", Some(write(r)))

  def removeParameter(r: RemoveParameterRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/parameter", Some(write(r)))

  // ── condition mutations (M15) ─────────────────────────────────────────────

  def addCondition(r: ConditionMutationRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/condition", Some(write(r)))

  def updateCondition(r: ConditionMutationRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/condition", Some(write(r)))

  def removeCondition(r: RemoveConditionRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/condition", Some(write(r)))

  def reorderCondition(r: ReorderConditionRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/condition/reorder", Some(write(r)))

  // ── EM-state + command + device-status mutations (M16.3) ──────────────────

  def addState(r: AddStateRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/state", Some(write(r)))

  def renameState(r: RenameStateRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/state", Some(write(r)))

  def removeState(r: RemoveStateRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/state", Some(write(r)))

  def setCommand(r: SetCommandRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/command", Some(write(r)))

  def clearCommand(r: ClearCommandRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/command", Some(write(r)))

  // SIGMA F_0074 — a state's child assignments.
  def setChildState(r: SetChildStateRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/child-state", Some(write(r)))

  def clearChildState(r: ClearChildStateRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/child-state", Some(write(r)))

  def addDeviceStatus(r: StatusMutationRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/status", Some(write(r)))

  def removeDeviceStatus(r: RemoveDeviceStatusRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/status", Some(write(r)))

  // ── phase inner-machine mutations (M17.6) ─────────────────────────────────

  def convertToMachine(r: ConvertToMachineRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/slot/convert-machine", Some(write(r)))

  def convertToFlat(r: ConvertToFlatRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/slot/convert-flat", Some(write(r)))

  def addSubStatus(r: AddSubStatusRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/slot/substatus", Some(write(r)))

  def removeSubStatus(r: RemoveSubStatusRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/slot/substatus", Some(write(r)))

  def renameSubStatus(r: RenameSubStatusRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/slot/substatus", Some(write(r)))

  def setSubStatusDeviceStatus(r: SetSubStatusDeviceStatusRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/slot/substatus/status", Some(write(r)))

  def removeSubStatusDeviceStatus(r: RemoveSubStatusDeviceStatusRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/slot/substatus/status", Some(write(r)))

  def addTransition(r: AddTransitionRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/slot/transition", Some(write(r)))

  def removeTransition(r: RemoveTransitionRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/slot/transition", Some(write(r)))

  // ── phase timer mutations (M24.6) ─────────────────────────────────────────

  def addPhaseTimer(r: AddPhaseTimerRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/timer", Some(write(r)))

  def removePhaseTimer(r: RemovePhaseTimerRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/timer", Some(write(r)))

  def renamePhaseTimer(r: RenamePhaseTimerRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/timer", Some(write(r)))

  // ── class / instance mutations (M18.5) ────────────────────────────────────

  def addUnitClass(r: AddUnitClassRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/class/unit", Some(write(r)))

  // No addEmClass since M40.7: an EM class comes from promoting a module that
  // already works, never from an empty shell.

  def removeClass(r: RemoveClassRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/class", Some(write(r)))

  def renameClass(r: RenameClassRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/class", Some(write(r)))

  def addEmSlot(r: AddEmSlotRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/class/slot", Some(write(r)))

  def removeEmSlot(r: RemoveEmSlotRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/class/slot", Some(write(r)))

  def updateEmBinding(r: UpdateBindingRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/binding", Some(write(r)))

  def forkClass(r: ForkClassRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/fork", Some(write(r)))

  def promoteToClass(r: PromoteToClassRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/promote", Some(write(r)))

  /** Promote one equipment module to an EM class and bind it in place (M40.4). */
  def promoteEmToClass(r: PromoteEmToClassRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/promote/em", Some(write(r)))

  /** Resolve a class-bound equipment module back to inline form (M40.5). */
  def unbindEm(r: UnbindEmRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/unbind/em", Some(write(r)))

  // ── element moves (M41) ───────────────────────────────────────────────────

  /** A move answers with what it could not carry, so unlike [[mutate]] the
    * response body matters: the notes are read from it, then the hierarchy is
    * re-fetched as usual. A move with an empty note list carried everything. */
  private def moveReq(path: String, body: String)(using ExecutionContext)
      : Future[Either[MutationError, (HierarchyResponse, Vector[String])]] =
    req("POST", path, Some(body)).flatMap { resp =>
      if !resp.ok then resp.text().toFuture.map { text =>
        try Left(read[MutationError](text))
        catch case _ => Left(MutationError(s"HTTP ${resp.status}"))
      }
      else resp.text().toFuture.flatMap { text =>
        val notes =
          try read[MoveResultResponse](text).notes
          catch case _ => Vector.empty[String]
        getHierarchy().map(_.map(h => (h, notes)))
      }
    }

  def moveCm(r: MoveCmRequest)(using ExecutionContext)
      : Future[Either[MutationError, (HierarchyResponse, Vector[String])]] =
    moveReq("/api/project/move/cm", write(r))

  def moveEm(r: MoveEmRequest)(using ExecutionContext)
      : Future[Either[MutationError, (HierarchyResponse, Vector[String])]] =
    moveReq("/api/project/move/em", write(r))

  def moveUnit(r: MoveUnitRequest)(using ExecutionContext)
      : Future[Either[MutationError, (HierarchyResponse, Vector[String])]] =
    moveReq("/api/project/move/unit", write(r))

  // ── instantiate from class (M27.5) ────────────────────────────────────────

  def addCellClass(r: AddCellClassRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/class/cell", Some(write(r)))

  def addUnitSlot(r: AddUnitSlotRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/class/cell-slot", Some(write(r)))

  def removeUnitSlot(r: RemoveUnitSlotRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/class/cell-slot", Some(write(r)))

  def instantiateUnitClass(r: InstantiateUnitClassRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/unit/from-class", Some(write(r)))

  def assignUnitToClass(r: AssignUnitClassRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/unit/assign-class", Some(write(r)))

  def instantiateCellClass(r: InstantiateCellClassRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/cell/from-class", Some(write(r)))

  def instantiateEmClass(r: InstantiateEmClassRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/em/from-class", Some(write(r)))

  // ── class-level phase / condition / status (M22.9) ───────────────────────

  def addClassPhase(r: AddClassPhaseRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/class/phase", Some(write(r)))

  def removeClassPhase(r: RemoveClassPhaseRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/class/phase", Some(write(r)))

  def addClassCondition(r: ClassConditionMutationRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/class/condition", Some(write(r)))

  def removeClassCondition(r: RemoveClassConditionRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/class/condition", Some(write(r)))

  // ── the class-side editing surface (1.24f) ─────────────────────────────────

  def updateClassCondition(r: ClassConditionMutationRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/class/condition", Some(write(r)))

  def reorderClassCondition(r: ReorderClassConditionRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/class/condition/reorder", Some(write(r)))

  def setEmClassRole(r: SetEmClassRoleRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("PUT", "/api/project/class/em/role", Some(write(r)))

  def addInnerEmSlot(r: InnerEmSlotRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/class/em/inner-slot", Some(write(r)))

  def removeInnerEmSlot(r: InnerEmSlotRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/class/em/inner-slot", Some(write(r)))

  def setClassDeviceStatus(r: SetClassDeviceStatusRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("POST", "/api/project/class/status", Some(write(r)))

  def removeClassDeviceStatus(r: RemoveClassDeviceStatusRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    mutate("DELETE", "/api/project/class/status", Some(write(r)))

  // ── library (M19) ─────────────────────────────────────────────────────────

  def getLibrary()(using ExecutionContext): Future[Either[MutationError, Vector[LibraryEntryMetaNode]]] =
    req("GET", "/api/library").flatMap(bodyOrError(_, read[Vector[LibraryEntryMetaNode]](_)))

  def saveToLibrary(r: SaveToLibraryRequest)(using ExecutionContext): Future[Either[MutationError, Unit]] =
    req("POST", "/api/library/save", Some(write(r))).flatMap { resp =>
      resp.text().toFuture.map { text =>
        if resp.ok then Right(())
        else try Left(read[MutationError](text)) catch case _ => Left(MutationError(s"HTTP ${resp.status}"))
      }
    }

  def deleteFromLibrary(kind: String, name: String)(using ExecutionContext): Future[Either[MutationError, Unit]] =
    req("DELETE", s"/api/library/$kind/$name").flatMap { resp =>
      resp.text().toFuture.map { _ =>
        if resp.ok then Right(())
        else Left(MutationError(s"HTTP ${resp.status}"))
      }
    }

  def instantiateFromLibrary(r: InstantiateFromLibraryRequest)(using ExecutionContext): Future[Either[MutationError, HierarchyResponse]] =
    req("POST", "/api/library/instantiate", Some(write(r))).flatMap(bodyOrError(_, read[HierarchyResponse](_)))

  // ── layout / PID (M21) ──────────────────────────────────────────────────────

  /** The folder's view state; `None` for a project that has no folder yet, which answers 409. */
  def getLayout()(using ExecutionContext): Future[Either[MutationError, Option[LayoutSidecar]]] =
    req("GET", "/api/layout").flatMap { resp =>
      if resp.status == 409 then Future.successful(Right(None))
      else bodyOrError(resp, t => Some(read[LayoutSidecar](t)))
    }

  def saveLayout(layout: LayoutSidecar)(using ExecutionContext): Future[Either[MutationError, Unit]] =
    req("PUT", "/api/layout", Some(write(layout))).flatMap { resp =>
      resp.text().toFuture.map { text =>
        if resp.ok then Right(())
        else try Left(read[MutationError](text)) catch case _ => Left(MutationError(s"HTTP ${resp.status}"))
      }
    }

  def uploadPid(bytes: js.typedarray.ArrayBuffer, ext: String)(using ExecutionContext): Future[Either[MutationError, Unit]] =
    val init = js.Dynamic.literal("method" -> "POST".asInstanceOf[js.Any])
    init.updateDynamic("body")(bytes.asInstanceOf[js.Any])
    Http.fetch(s"/api/pid?ext=$ext", init.asInstanceOf[dom.RequestInit]).flatMap { resp =>
      resp.text().toFuture.map { text =>
        if resp.ok then Right(())
        else try Left(read[MutationError](text)) catch case _ => Left(MutationError(s"HTTP ${resp.status}"))
      }
    }

  val pidUrl: String = "/api/pid"
