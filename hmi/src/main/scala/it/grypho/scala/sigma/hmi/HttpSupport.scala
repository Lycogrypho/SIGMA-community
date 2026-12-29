package it.grypho.scala.sigma.hmi

import com.sun.net.httpserver.HttpExchange
import it.grypho.scala.sigma.hmicore.MutationError
import upickle.default.*

import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import scala.util.Using
import scala.util.control.NonFatal

/** Shared plumbing for the embedded `com.sun.net.httpserver` handlers
  * ([[HmiApi]], [[it.grypho.scala.sigma.hmi.project.ProjectApi]],
  * [[SimController]]): read a UTF-8 body, send a JSON response, build the
  * `{"error": …}` envelope, wrap a throwable as a best-effort error response,
  * and parse a URL-encoded query string — one implementation instead of three
  * slightly-divergent copies. */
private[hmi] object HttpSupport:

  /** The largest text body read (SIGMA F_0092): a project import or save, a mutation. Measured
    * 2026-12-05: the largest example project, `SimpleTank.json`, is 19,350 bytes for 8 control
    * modules with their equipment modules and phases — about 2.4 KB a module — so 32 MiB holds a
    * project of some 14,000 modules, past any one plant SIGMA models, while a request cannot fill
    * the heap. */
  val MaxTextBody: Int = 32 * 1024 * 1024

  /** The largest binary body read (SIGMA F_0092): the P&ID image upload, the one binary endpoint.
    * Measured: the example P&ID (`ExampleProjects/ColdRoom/assets/pid.png`) is 1,729,050 bytes;
    * 64 MiB is 37 times that, room for a large-format scan. */
  val MaxBinaryBody: Int = 64 * 1024 * 1024

  /** A request body over `cap` bytes. Answered 413 by [[respondThrowable]] and by every
    * handler's guard, so no handler needs its own case. */
  final class BodyTooLarge(val cap: Int)
      extends RuntimeException(s"request body over the limit of $cap bytes (${cap / (1024 * 1024)} MiB)")

  /** A request body that does not decode, `reason` saying why. Answered 400 by [[respondThrowable]]. */
  final class BadBody(reason: String) extends RuntimeException(s"bad request: $reason")

  /** Decode a request body, or throw [[BadBody]] (F_0022). Named as upickle's own, which it hides
    * where it is imported: decoding is the one place an exception means the request is wrong, and a
    * decoder throws whatever type it likes, so no `catch` further out can tell the two apart.
    *
    * upickle reports where in the document it stopped and keeps the reason as the cause; both are told. */
  def read[T: Reader](body: String): T =
    try upickle.default.read[T](body)
    catch
      case NonFatal(e) =>
        throw BadBody(Option(e.getCause).fold(e.getMessage)(c => s"${c.getMessage} (at ${e.getMessage})"))

  /** Read the full request body as a UTF-8 string, at most [[MaxTextBody]] bytes. */
  def readBody(exchange: HttpExchange): String =
    new String(readCapped(exchange, MaxTextBody), StandardCharsets.UTF_8)

  /** Read the full request body as raw bytes (for binary uploads), at most [[MaxBinaryBody]]. */
  def readBodyBytes(exchange: HttpExchange): Array[Byte] =
    readCapped(exchange, MaxBinaryBody)

  /** The body, refused with [[BodyTooLarge]] before any byte is read when its declared
    * `Content-Length` is over `cap`, and otherwise read to at most `cap + 1` bytes — a chunked
    * body declares no length, so the read itself is bounded too. */
  private[hmi] def readCapped(exchange: HttpExchange, cap: Int): Array[Byte] =
    val declared = Option(exchange.getRequestHeaders.getFirst("Content-Length")).flatMap(_.trim.toLongOption)
    if declared.exists(_ > cap) then throw BodyTooLarge(cap)
    val bytes = exchange.getRequestBody.readNBytes(cap + 1)
    if bytes.length > cap then throw BodyTooLarge(cap)
    bytes

  /** Send `body` as `application/json` with the given status code. */
  def respondJson(exchange: HttpExchange, status: Int, body: String): Unit =
    val bytes = body.getBytes(StandardCharsets.UTF_8)
    exchange.getResponseHeaders.set("Content-Type", "application/json; charset=UTF-8")
    exchange.sendResponseHeaders(status, bytes.length.toLong)
    Using.resource(exchange.getResponseBody)(_.write(bytes))

  /** The standard `{"error": message}` JSON envelope. */
  def errorJson(message: String): String = write(MutationError(message))

  /** What a client is told of a failure inside the server (SIGMA F_0188): the detail is in the log. */
  val InternalErrorMessage: String = "internal error; the server's log has the detail"

  /** Best-effort error response for a thrown exception; swallows any secondary
    * failure (e.g. the client has already disconnected) so the handler's own
    * `catch` never throws.
    *
    * SIGMA F_0188 — only the client's own mistakes, [[BodyTooLarge]] and [[BadBody]], are answered
    * with their message. Any other exception's message can carry an absolute path or a project's content, so
    * the client gets [[InternalErrorMessage]] and the log the request, the exception and its trace. */
  def respondThrowable(exchange: HttpExchange, status: Int, t: Throwable): Unit =
    val (code, message) = t match
      case b: BodyTooLarge => (413, b.getMessage)
      case b: BadBody      => (400, b.getMessage)
      case _ =>
        logFailure(exchange, t)
        (status, InternalErrorMessage)
    try respondJson(exchange, code, errorJson(message))
    catch case _: Exception => ()

  /** Log a request that failed inside the server, with its trace. The path only, still encoded
    * (F_0026): the query can carry the token (`/?token=`), and a decoded path could hold a line
    * break that forges a line of the log. */
  def logFailure(exchange: HttpExchange, t: Throwable): Unit =
    System.err.println(s"[sigma-hmi] ${exchange.getRequestMethod} ${exchange.getRequestURI.getRawPath} " +
      s"failed: ${t.getClass.getName}: ${t.getMessage}")
    t.printStackTrace()

  /** The request's query, decoded once (F_0020). `URI.getQuery` is decoded already: given to
    * [[parseQuery]] it was decoded twice, which cut a value at its `&`, made its `+` a space and
    * dropped one holding a `%`. Every route reads its query here. */
  def query(exchange: HttpExchange): Map[String, String] = parseQuery(exchange.getRequestURI.getRawQuery)

  /** Parse a URL-encoded `a=1&b=2` query string, still encoded, or form body into a decoded map.
    *
    * Total: a segment with no `=`, or one whose percent-escape is malformed
    * (`%zz`, a trailing `%`), is dropped rather than thrown. `URLDecoder` throws
    * `IllegalArgumentException` on a bad escape, and a throw here surfaced as a
    * 500 from whichever handler asked — a server error for a client's typo. A
    * dropped pair reads as "missing", which the caller already answers with
    * 400 (SIGMA F_0034). */
  def parseQuery(query: String): Map[String, String] =
    Option(query).getOrElse("").split("&").toVector.flatMap { part =>
      part.split("=", 2) match
        case Array(k, v) =>
          scala.util.Try(URLDecoder.decode(k, StandardCharsets.UTF_8) -> URLDecoder.decode(v, StandardCharsets.UTF_8)).toOption
        case _ => None
    }.toMap
