package it.grypho.scala.sigma.testkit

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}

/** The project REST API specs' requests, shared by `ProjectApiSpec` and the specs needing every platform
  * (SIGMA F_0161 step 7c). */
object ProjectApiFixture:

  /** `method path` with `body` to the server listening on `port`: the status and the body. */
  def send(http: HttpClient, port: Int)(method: String, path: String, body: String = ""): (Int, String) =
    val publisher =
      if body.isEmpty then HttpRequest.BodyPublishers.noBody()
      else HttpRequest.BodyPublishers.ofString(body)
    val req = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port$path"))
      .method(method, publisher)
      .build()
    val res = http.send(req, HttpResponse.BodyHandlers.ofString())
    (res.statusCode(), res.body())

  /** A JSON object body. Windows paths are full of backslashes, and hand-escaping
    * them in every request string is how the earlier M34 tests grew unreadable. */
  def json(fields: (String, String)*): String =
    ujson.Obj.from(fields.map((k, v) => k -> ujson.Str(v))).render()