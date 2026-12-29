package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.comm.{OpcClient, OpcSecurity}

import it.grypho.scala.sigma.hmi.project.ProjectApi
import it.grypho.scala.sigma.opc.OpcServerConfig
import it.grypho.scala.sigma.persistence.{RealPath, SigmaProject}

import java.nio.file.{Files, Path}

/** Server-side orchestrator for the Graphical HMI (M10).
  *
  * Owns the in-memory project (via [[it.grypho.scala.sigma.hmi.project.ProjectApi ProjectApi]]) and wires it, together with
  * the OPC UA bridge ([[it.grypho.scala.sigma.comm.OpcClient OpcClient]]), into a single [[HmiApi]] HTTP server:
  *
  *   - **Edit mode** (no OPC endpoint): only the Project REST API is live; the
  *     [[it.grypho.scala.sigma.comm.OpcClient OpcClient]] stays disconnected and `/api/events` yields no data.
  *   - **Monitoring / simulation** (OPC endpoint given): the client connects at
  *     [[start]] and the existing SSE bridge streams live values.
  *
  * Simulation mode (SIGMA §3.10.6) is driven by [[SimController]], mounted at
  * `/api/sim`: it starts an in-process [[it.grypho.scala.sigma.opc.OpcServer]] at
  * `simOpcEndpoint` (also the client's endpoint when not externally monitoring)
  * and connects the client so the SSE bridge streams runtime values.
  *
  * The server binds to `host` — the default `127.0.0.1` keeps the HMI **loopback
  * only**, which is the intended single-user commissioning posture.  Widening
  * `host` (e.g. to `0.0.0.0`) needs `authToken`, and is refused without one
  * (SIGMA F_0173); `sigma ui` always sets one. It also confines the files a request may name to
  * `root` (F_0054). With the token, requests to the data / mutation contexts must carry a
  * matching `X-Sigma-Token` header, or the cookie a browser gets by opening
  * [[browserUrl]] (see [[HmiApi]]).
  *
  * @param initial        the project to serve (must already pass `Validate`)
  * @param sourcePath     file the project was loaded from (target of `save`)
  * @param folderPath     project folder when opened in folder mode (M21); `None` for single-file projects
  * @param port           HTTP port for [[HmiApi]] (default 8080)
  * @param opcEndpointUrl external OPC UA endpoint to auto-connect at startup
  *                       (monitoring mode); when set, the client uses it instead
  *                       of `simOpcEndpoint`, and no simulation can be started (SIGMA F_0134)
  * @param simOpcEndpoint endpoint where in-process simulation binds and the
  *                       client connects on `sim/start` (default 4840/sigma)
  * @param host           HTTP bind address (default `127.0.0.1`, loopback only)
  * @param authToken      optional shared token guarding the data/mutation contexts; required
  *                       when `host` is not loopback (SIGMA F_0173)
  * @param simOpcHost     bind address of the simulation's OPC UA server (default
  *                       `127.0.0.1`, loopback only). Separate from `host`, and not
  *                       covered by `authToken`: that server is anonymous (SIGMA F_0078)
  * @param platforms      what `generate` and reverse import offer: the installed platforms unless
  *                       a test narrows them (SIGMA F_0125)
  * @param maxEventStreams how many live-value streams may be open at once; another answers 503
  *                       (SIGMA F_0146)
  * @param root           the folder every path a request names must be under (F_0054). When `host` is
  *                       not loopback and none is given, it is the one holding the project; see
  *                       [[HmiServer.confinement]], whose refusals are thrown here
  */
final class HmiServer(
    initial: SigmaProject,
    sourcePath: Option[Path] = None,
    folderPath: Option[Path] = None,
    port: Int = 8080,
    opcEndpointUrl: Option[String] = None,
    simOpcEndpoint: String = HmiServer.DefaultOpcEndpoint,
    host: String = "127.0.0.1",
    authToken: Option[String] = None,
    simOpcHost: String = OpcServerConfig.Loopback,
    platforms: it.grypho.scala.sigma.generators.Platforms = it.grypho.scala.sigma.generators.Platforms.installed,
    maxEventStreams: Int = HmiApi.MaxStreams,
    root: Option[Path] = None
):

  /** The folder every path a request names must be under; `None` when any is accepted, which a
    * widened `host` never gives (F_0054). */
  val confinedTo: Option[Path] =
    HmiServer.confinement(host, root, sourcePath, folderPath).fold(why => throw IllegalArgumentException(why), identity)

  /** Project state + REST handler; also the mutation entry point for tests. */
  val projectApi: ProjectApi = new ProjectApi(initial, sourcePath, folderPath, platforms, confinedTo)

  // Simulating, the client connects where the server will listen: a bind to one address
  // is reached there, not at the endpoint's own host (SIGMA F_0078). Anonymous and unsecured, as
  // SIGMA's own server is (SIGMA §5.64); a secured external endpoint is not offered here yet (SIGMA F_0094).
  private val client = new OpcClient(
    opcEndpointUrl.getOrElse {
      val sim = SimController.configFor(simOpcEndpoint, simOpcHost)
      sim.endpointUrl(sim.port)
    },
    OpcSecurity.anonymous
  )

  /** The OPC UA endpoint the HMI's live view connects to: the external one, or the
    * simulation's. */
  def liveEndpointUrl: String = client.endpointUrl

  /** In-process simulation controller; the entry point for `/api/sim` tests. Each start, stop
    * and reload makes the live stream browse again (SIGMA F_0113); `api` is read when one happens,
    * after construction. */
  val sim: SimController =
    new SimController(client, () => projectApi.current, simOpcHost, () => api.nodesChanged(), monitoring = opcEndpointUrl)

  private val layoutApi = new LayoutApi(() => projectApi.folderPath, projectApi.mutationLock)

  private val api = new HmiApi(
    client, port,
    Some(projectApi.handler), Some(sim.handler), Some(projectApi.libraryHandler),
    Some(layoutApi.layoutHandler), Some(layoutApi.pidHandler),
    host, authToken, maxEventStreams
  )

  /** URL at which the HMI is reachable after [[start]]. */
  def url: String = api.url

  /** The URL to open in a browser (SIGMA F_0117): [[url]], plus `?token=` when a token is set. The
    * shell turns the token into a cookie and redirects to [[url]], so the browser's own calls
    * carry it. */
  def browserUrl: String =
    authToken.fold(url)(t => s"$url?token=${java.net.URLEncoder.encode(t, java.nio.charset.StandardCharsets.UTF_8)}")

  /** The TCP port actually bound; see [[HmiApi.boundPort]]. Pass `port = 0` to
    * let the OS choose, then read the result here. */
  def boundPort: Int = api.boundPort

  /** Current in-memory project. */
  def project: SigmaProject = projectApi.current

  /** Connect the OPC UA client (only when an endpoint was given) and start the
    * HTTP server. */
  def start(): Unit =
    opcEndpointUrl.foreach(_ => client.connect())
    api.start()

  /** Stop the HTTP server, tear down any running simulation, and disconnect the
    * OPC UA client (no-op if never connected). */
  def stop(): Unit =
    if sim.isRunning then sim.stop()
    api.stop()
    client.disconnect()

object HmiServer:
  /** Default endpoint of SIGMA's own embedded OPC UA server. */
  val DefaultOpcEndpoint: String = "opc.tcp://127.0.0.1:4840/sigma"

  /** The folder an HMI bound to `host` confines its requests' paths to, links resolved (F_0054): its
    * token crosses the network in clear, and whoever reads it could otherwise write any file this
    * account can.
    *
    * `root` when given, whatever the host. Without one, `None` on loopback, and on a wider host the
    * folder holding the project folder or file; the project folder itself when only the file
    * system's root holds it. `Left` says why there is none: `root` is not a folder or does not hold
    * the project folder, or there is no project to take one from. */
  def confinement(host: String, root: Option[Path], sourcePath: Option[Path],
                  folderPath: Option[Path]): Either[String, Option[Path]] =
    // `p`'s folder, unless that is the whole file system.
    def holding(p: Path): Option[Path] = Option(p.getParent).filter(_ != p.getRoot)
    root match
      case Some(r) if !Files.isDirectory(r) => Left(s"the root $r is not a folder")
      case Some(r) =>
        folderPath.filterNot(RealPath.isUnder(_, r)).map(d => s"the project $d is outside the root $r")
          .toLeft(Some(RealPath.of(r)))
      case None if HmiApi.isLoopback(host) => Right(None)
      case None =>
        folderPath.map(RealPath.of).map(d => holding(d).getOrElse(d))
          .orElse(sourcePath.map(RealPath.of).flatMap(holding))
          .toRight(s"an HMI bound to $host needs a folder to keep its files in: name a project folder, or a root")
          .map(Some(_))
