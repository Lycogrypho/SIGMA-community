package it.grypho.scala.sigma.cli

import it.grypho.scala.sigma.hmi.{HmiApi, HmiServer}
import it.grypho.scala.sigma.hmi.project.ProjectMutations
import it.grypho.scala.sigma.opc.OpcServerConfig
import it.grypho.scala.sigma.persistence.{OpenError, ProjectFolder, SigmaProject}

import java.nio.file.{Files, Path}

/** Implements the `sigma ui` command — the end-user launch path for the
  * Graphical HMI (SIGMA M10 §3.10.7).
  *
  * Accepts a **project folder**, which is what a project is since M34, or a
  * legacy `.json` / `.xml` file, which is loaded as an *import*: editable, but
  * not yet a project folder, and the first save asks where to create one.
  * With no argument, starts from an empty project.
  */
object Ui:

  /** Returns the process exit code: 1 when the project argument cannot be
    * opened (before any server starts), 0 for `--help`. A started server blocks
    * until the process is stopped, so its own path never returns (SIGMA F_0037). */
  def run(args: Array[String]): Int =
    if args.contains("--help") || args.contains("-h") then
      println(uiHelpText)
      return 0

    // SIGMA F_0133 — checked before anything starts: a refused token must not leave a server running.
    // SIGMA F_0173 — always a token: --token, else SIGMA_TOKEN, else one generated for the session.
    val (token, tokenSource) = resolveToken(args, sys.env.get) match   // get-ok: Map.get as the lookup
      case Right(t)  => t
      case Left(why) =>
        println(s"[ui] ERROR: $why")
        return 1

    // SIGMA F_0151 — a port that is not one is refused, not read as the default.
    val port = CliArgs.port(args) match
      case Right(p)  => p.getOrElse(DefaultPort)
      case Left(why) =>
        println(s"[ui] ERROR: $why")
        return 1
    val pathArg = ProjectArg.positional(args).map(Path.of(_))

    // Folder or legacy file, and the missing-model choices, are the same for
    // every project-taking command — see [[ProjectArg]] (M34.9).
    // Typed on a plain variable, then destructured: Scala 3.9 no longer accepts a
    // type ascription after a tuple pattern (SIGMA F_0038).
    val loaded: (SigmaProject, Option[Path], Option[Path]) =
      pathArg match
        case None    => (SigmaProject(cells = Vector.empty), None, None)
        case Some(p) =>
          // `ui` blocks for the session, so a bad argument ends the process here
          // rather than starting a server on a project the user did not ask for.
          val opened = ProjectArg.open(p, args, "ui") match
            case Some(o) => o
            case None    => return 1   // the reason is already printed
          (opened.project, Some(opened.source), opened.folder)
    val (project, sourcePath, folderPath) = loaded

    val host    = optValue(args, "--host").getOrElse(OpcServerConfig.Loopback)
    val opcHost = optValue(args, "--opc-host").getOrElse(OpcServerConfig.Loopback)
    // Always, token or not: the OPC UA server has no authentication to turn on (SIGMA F_0078).
    if !OpcServerConfig.isLoopback(opcHost) then
      println("[ui] WARNING: the simulation's OPC UA server is anonymous and unencrypted; bound")
      println(s"[ui]          to $opcHost, anyone who reaches it can read and write the simulation.")

    // SIGMA F_0188 — before the JVM's first HttpServer, which reads it once.
    requestTimeLimit(sys.props.get(HmiApi.MaxReqTimeProperty))
      .foreach(v => sys.props.update(HmiApi.MaxReqTimeProperty, v))
    val server = new HmiServer(project, sourcePath, folderPath, port, host = host, authToken = Some(token),
                               simOpcHost = opcHost)
    server.start()
    println(s"[ui] SIGMA HMI listening on ${server.url}")
    println(s"[ui] open ${server.browserUrl} in a browser; it keeps the token as a cookie.")
    tokenSource match
      case TokenSource.Generated =>
        println(s"[ui] the token was generated for this session; scripts send it as the X-Sigma-Token")
        println(s"[ui]          header. To choose one, set $TokenEnv or pass --token.")
      case _ => println("[ui] scripts send the token as the X-Sigma-Token header.")
    if !OpcServerConfig.isLoopback(opcHost) then
      println(s"[ui] a simulation serves OPC UA on $opcHost, at ${server.liveEndpointUrl} from this machine.")
    println("[ui] press Ctrl-C to stop.")

    Runtime.getRuntime.addShutdownHook(new Thread(() => server.stop()))
    Thread.currentThread().join()
    0

  /** SIGMA F_0133 — the `--token` value, given as `--token <v>` or `--token=<v>`; `Right(None)` without
    * the flag. A missing, blank or flag-looking value is refused: a blank one used to switch auth
    * on with an empty token, which every request carrying an empty one matched, and the `=` form
    * was ignored, leaving auth off without a word. */
  private[cli] def tokenArg(args: Array[String]): Either[String, Option[String]] =
    val joined = args.collect { case a if a.startsWith("--token=") => a.drop("--token=".length) }.toVector
    val spaced = if args.contains("--token") then Vector(optValue(args, "--token")) else Vector.empty
    (joined.map(Some(_)) ++ spaced) match
      case Vector()        => Right(None)
      case Vector(None)    => Left("--token needs a value")
      case Vector(Some(v)) =>
        if v.trim.isEmpty then
          Left("--token is empty: an empty token would admit any request that carries one. " +
            "Give a value, or leave --token out on a loopback host.")
        else if v.startsWith("--") then Left(s"--token takes a value, not the flag $v")
        else Right(Some(v))
      case _               => Left("--token is given more than once")

  /** The environment variable `sigma ui` reads its token from when `--token` is not given (SIGMA F_0173):
    * unlike the flag, it does not show in the process list. */
  val TokenEnv: String = "SIGMA_TOKEN"

  /** Where the session's token came from, which decides what `sigma ui` prints. */
  enum TokenSource:
    case Flag, Environment, Generated

  /** SIGMA F_0173 — the token `sigma ui` requires on every data and mutation request: `--token`, else
    * [[TokenEnv]], else a new one. Without one, any local account, or anyone on the network once
    * `--host` was widened, could write files wherever a request named. A blank variable is
    * refused, as a blank `--token` is (SIGMA F_0133). */
  private[cli] def resolveToken(
      args: Array[String], env: String => Option[String]
  ): Either[String, (String, TokenSource)] =
    tokenArg(args).flatMap {
      case Some(t) => Right(t -> TokenSource.Flag)
      case None    => env(TokenEnv) match
        case Some(v) if v.trim.isEmpty =>
          Left(s"$TokenEnv is set but empty: give it a value, or unset it for a generated token")
        case Some(v) => Right(v -> TokenSource.Environment)
        case None    => Right(generateToken() -> TokenSource.Generated)
    }

  /** 256 random bits, URL-safe Base64 without padding: 43 characters. */
  private def generateToken(): String =
    val bytes = new Array[Byte](32)
    java.security.SecureRandom().nextBytes(bytes)
    java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(bytes)

  /** How long a request to the HMI may take to arrive, headers and body, before the server drops
    * it (SIGMA F_0188): a slow client otherwise holds one of its threads for as long as it likes. The
    * largest body, a 64 MiB P&ID image, arrives in it at some 4.5 Mbit/s. */
  val RequestTimeSeconds: Int = 120

  /** The value `sigma ui` sets
    * [[it.grypho.scala.sigma.hmi.HmiApi.MaxReqTimeProperty HmiApi.MaxReqTimeProperty]] to, given its value now: none when
    * already set, as `-D` on the command line does. */
  private[cli] def requestTimeLimit(current: Option[String]): Option[String] =
    Option.when(current.isEmpty)(RequestTimeSeconds.toString)

  /** The HMI's port without `--port`. */
  private val DefaultPort: Int = 8080

  /** Value following `flag`, if present and non-empty. */
  private def optValue(args: Array[String], flag: String): Option[String] =
    val i = args.indexOf(flag)
    if i >= 0 && i + 1 < args.length then Some(args(i + 1)) else None

  val uiHelpText: String =
    """|Usage: sigma ui [project-file-or-folder] [--port <n>]
       |
       |Starts the SIGMA Graphical HMI: a browser-based editor for the ISA-88
       |project hierarchy with live monitoring, in-process simulation, and (when
       |a project folder is given) the P&ID graphical layout canvas.
       |
       |Arguments:
       |  [project-folder]  SIGMA project folder — what a project is since M34.
       |                    Holds <foldername>.json plus .sigma/, assets/, exports/.
       |                    Enables the P&ID tab and persisted view state.
       |  [project-file]    A legacy single .json / .xml file, opened as an
       |                    *import*: editable, but the first save asks for a
       |                    folder. Optional — with none, starts empty.
       |
       |Options:
       |  --port <n>        HTTP port for the HMI server (default: 8080)
       |  --create          the folder has no <foldername>.json: create an empty one
       |  --from <file>     …or adopt this file as the project (copied; XML converted)
       |  --host <addr>     Bind address (default: 127.0.0.1, loopback only).
       |  --token <value>   The token the data/mutation endpoints require. Without it,
       |                    SIGMA_TOKEN is read, and without that a token is generated
       |                    for the session; either way one is always required.
       |                    Also --token=<value>; an empty value is refused. Prefer
       |                    SIGMA_TOKEN: a --token value shows in the process list.
       |                    A browser opens the printed URL, which carries the token,
       |                    once and keeps it as a cookie; a script sends the
       |                    X-Sigma-Token header.
       |  --opc-host <addr> Bind address of the simulation's OPC UA server (default:
       |                    127.0.0.1, loopback only). That server is anonymous and
       |                    unencrypted, and --token does not cover it: widen it only
       |                    to reach a SCADA on a network you trust.
       |  -h, --help        Show this help message
       |
       |The server serves the compiled Scala.js UI and the Project/Simulation
       |REST APIs, prints its URL, and blocks until Ctrl-C.
       |
       |Examples:
       |  sigma ui ColdStore/
       |  sigma ui ColdStore/ --port 9000
       |  sigma ui ColdStore/ --from old-model.json   (adopt a file into the folder)
       |  sigma ui legacy-project.xml                 (import — save asks for a folder)
       |  sigma ui ColdStore/ --host 0.0.0.0             (token from SIGMA_TOKEN, or generated)
       |  sigma ui ColdStore/ --opc-host 0.0.0.0          (a SCADA on another machine)
       |""".stripMargin
