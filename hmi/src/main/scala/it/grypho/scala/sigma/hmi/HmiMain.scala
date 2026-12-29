package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.hmi.project.ProjectMutations
import it.grypho.scala.sigma.persistence.SigmaProject

import java.nio.file.Path

/** Dev entry point: `sbt "hmi/run [project-file] [port]"`.
  *
  * Loads the given project file (JSON or XML) and serves the Project REST API
  * plus the HMI page on the given port (default 8080).  With no project file,
  * starts with an empty project (useful for `POST /api/project/load`).
  * Blocks until interrupted.  The end-user launch path is `sigma ui` (SIGMA §3.10.7).
  */
object HmiMain:
  def main(args: Array[String]): Unit =
    val port        = args.find(_.forall(_.isDigit)).flatMap(_.toIntOption).getOrElse(8080)
    val projectFile = args.find(a => !a.forall(_.isDigit)).map(Path.of(_))

    val project = projectFile match
      case None => SigmaProject(cells = Vector.empty)
      case Some(p) =>
        ProjectMutations.load(p) match
          case Right(proj) =>
            println(s"Loaded project: $p (${proj.cells.size} cell(s))")
            proj
          case Left(err) =>
            println(s"ERROR: $err")
            sys.exit(1)

    HmiApi.limitRequests()   // before the JVM's first HttpServer, which reads the limits once
    val server = new HmiServer(project, projectFile, port = port)
    server.start()
    println(s"SIGMA HMI listening on ${server.url}")
    println("Project REST API mounted at /api/project — press Ctrl-C to stop.")
    Thread.currentThread().join()
