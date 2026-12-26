package it.grypho.scala.sigma.hmi

import com.sun.net.httpserver.{HttpExchange, HttpHandler}
import it.grypho.scala.sigma.hmi.HttpSupport.{errorJson, parseQuery, respondJson, respondThrowable}
import it.grypho.scala.sigma.persistence.{LayoutSidecar, LayoutStore, ProjectFolder}

import java.nio.file.{Files, Path, StandardCopyOption}
import scala.util.Using

/** HTTP handlers for the graphical layout API (M21).
  *
  * Two contexts are mounted in [[HmiApi]]:
  *   - `/api/layout` — read and write the [[it.grypho.scala.sigma.persistence.LayoutSidecar LayoutSidecar]] (`layout.json`).
  *   - `/api/pid`    — upload (`POST`) and serve (`GET`) the P&ID background image.
  *
  * Both routes return `409 Conflict` when no project-folder context is active
  * (i.e. `folderPath()` returns `None`).  Since M34 that means exactly one
  * thing — the project is new or imported and has not been saved yet — so the
  * message says so rather than describing the absent folder.
  *
  * @param folderPath  thunk that returns the current project-folder path;
  *                    read on every request so a project reload updates it.
  */
final class LayoutApi(folderPath: () => Option[Path]):

  /** Handler for the `/api/layout` context.
    *
    *   - `GET  /api/layout` → 200 + `LayoutSidecar` JSON (or empty sidecar if absent)
    *   - `PUT  /api/layout` → body = `LayoutSidecar` JSON; 204 on success
    */
  val layoutHandler: HttpHandler = handle { exchange =>
    folderPath() match
      case None =>
        respondJson(exchange, 409, errorJson("save the project first — this project has no folder yet (M34)"))
      case Some(dir) =>
        exchange.getRequestMethod match
          case "GET" =>
            val layout = LayoutStore.read(dir)
            respondJson(exchange, 200, LayoutSidecar.encode(layout))

          case "PUT" =>
            val body = HttpSupport.readBody(exchange)
            LayoutSidecar.decode(body) match
              case Left(err) => respondJson(exchange, 400, errorJson(err))
              case Right(layout) =>
                LayoutStore.write(dir, layout)
                exchange.sendResponseHeaders(204, -1)

          case method =>
            respondJson(exchange, 405, errorJson(s"method $method not allowed"))
  }

  /** Handler for the `/api/pid` context.
    *
    *   - `GET  /api/pid`           → 200 + image bytes (Content-Type = image/…); 404 if absent
    *   - `POST /api/pid?ext=<ext>` → stores raw body as `pid.<ext>` (png|jpg|svg|gif); 204
    */
  val pidHandler: HttpHandler = handle { exchange =>
    folderPath() match
      case None =>
        respondJson(exchange, 409, errorJson("save the project first — this project has no folder yet (M34)"))
      case Some(dir) =>
        exchange.getRequestMethod match
          case "GET" =>
            ProjectFolder.pidImageFile(dir) match
              case None =>
                exchange.sendResponseHeaders(404, -1)
              case Some(imgPath) =>
                val bytes = Files.readAllBytes(imgPath)
                val ct    = ProjectFolder.pidMimeType(imgPath)
                exchange.getResponseHeaders.set("Content-Type", ct)
                // SIGMA F_0116: the user's file on this origin; sandboxed, an SVG's script cannot run.
                exchange.getResponseHeaders.set("Content-Security-Policy", HmiApi.UploadedFilePolicy)
                exchange.sendResponseHeaders(200, bytes.length.toLong)
                Using.resource(exchange.getResponseBody)(_.write(bytes))

          case "POST" =>
            val q   = parseQuery(exchange.getRequestURI.getQuery)
            val ext = q.getOrElse("ext", "png").toLowerCase.stripPrefix(".")
            if !Set("png", "jpg", "jpeg", "svg", "gif").contains(ext) then
              respondJson(exchange, 400, errorJson(s"unsupported image extension '$ext' (expected png, jpg, svg, or gif)"))
            else
              // SIGMA F_0182: the body first, so a refused or dropped upload leaves the current
              // image in place; the new image through a temporary file moved over the
              // target, so a failed write never truncates one of the same type; then every
              // other pid.*, a pre-M34 one at the folder root included, which would
              // otherwise still be found and served.
              val bytes  = HttpSupport.readBodyBytes(exchange)
              val target = ProjectFolder.pidTargetFile(dir, ext)
              Files.createDirectories(target.getParent)
              val tmp = Files.createTempFile(target.getParent, "pid-", ".upload")
              try
                Files.write(tmp, bytes)
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
              finally Files.deleteIfExists(tmp)
              ProjectFolder.pidImageFiles(dir).filterNot(_ == target).foreach(Files.deleteIfExists)
              exchange.sendResponseHeaders(204, -1)

          case method =>
            respondJson(exchange, 405, errorJson(s"method $method not allowed"))
  }

  private def handle(f: HttpExchange => Unit): HttpHandler =
    (exchange: HttpExchange) =>
      try f(exchange)
      catch case e: Exception => respondThrowable(exchange, 500, e)
