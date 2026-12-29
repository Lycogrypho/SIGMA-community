package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.comm.OpcClient

import it.grypho.scala.sigma.hmi.project.TestProjectFixture
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funspec.AnyFunSpec

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}

/** Simulation REST API integration test (SIGMA §3.10.6): a real [[HmiServer]] whose
  * in-process OPC server binds to a free port, exercised over HTTP.
  *
  * The lifecycle test starts a real [[it.grypho.scala.sigma.opc.OpcServer]] and
  * connects the [[OpcClient]] — the same end-to-end path as `M4ExitCriterionSpec`
  * — so it is the slow one; the validation tests need no running simulation.
  */
class SimApiSpec extends AnyFunSpec with BeforeAndAfterAll:

  // port = 0 for HTTP, read back after start; the in-process OPC server is given a port the
  // OS has just handed out, because its client connects to the URL (SIGMA CLAUDE.md §2).
  private def freePort(): Int =
    val s = new java.net.ServerSocket(0)
    try s.getLocalPort finally s.close()
  private val opcPort = freePort()
  private val server = new HmiServer(
    TestProjectFixture.project,
    None,
    port = 0,
    opcEndpointUrl = None,
    simOpcEndpoint = s"opc.tcp://127.0.0.1:$opcPort/sigma"
  )
  private val http = HttpClient.newHttpClient()

  override protected def beforeAll(): Unit = server.start()
  override protected def afterAll(): Unit  = server.stop()

  private def send(method: String, path: String, body: String = ""): (Int, String) =
    val publisher =
      if body.isEmpty then HttpRequest.BodyPublishers.noBody()
      else HttpRequest.BodyPublishers.ofString(body)
    val req = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:${server.boundPort}$path"))
      .method(method, publisher)
      .build()
    val res = http.send(req, HttpResponse.BodyHandlers.ofString())
    (res.statusCode(), res.body())

  describe("GET /api/sim"):

    it("reports not-running before any simulation is started"):
      val (status, body) = send("GET", "/api/sim")
      assert(status == 200)
      assert(ujson.read(body)("running").bool == false)

    // SIGMA F_0123 — a malformed escape in ?unit= is a missing unit, as in every other query (SIGMA F_0034).
    // Tested on the function the route calls: the JDK's HTTP client refuses to send `%zz`, a
    // browser does not.
    it("reads ?unit= through parseQuery, a malformed escape as no unit"):
      assert(SimController.unitParam("unit=%zz").isEmpty)
      assert(SimController.unitParam("x=1&unit=U%2D01").contains("U-01"))
      assert(SimController.unitParam("unit=").isEmpty)
      assert(SimController.unitParam(null).isEmpty) // null-ok: an absent query string reads as null

  describe("POST /api/sim/inject without a running simulation"):

    it("returns 400 with an error message"):
      val (status, body) = send("POST", "/api/sim/inject", """{"tag":"LT-01","value":5.0}""")
      assert(status == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

    // F_0022 — a body that cannot be decoded was answered 500 here, as a failure of the server.
    it("returns 400 with the reason for a body that cannot be decoded"):
      val (status, body) = send("POST", "/api/sim/inject", """{"tag":"LT-01"}""")
      assert(status == 400, body)
      assert(ujson.read(body)("error").str.contains("missing keys"), body)

  describe("POST /api/sim/stop without a running simulation"):

    it("returns 400"):
      val (status, _) = send("POST", "/api/sim/stop")
      assert(status == 400)

  describe("POST /api/sim/start with an unknown phase"):

    it("returns 400 and leaves the simulation stopped"):
      val (status, _) = send("POST", "/api/sim/start", """{"cell":"cell1","unit":"U-01","phase":"nope"}""")
      assert(status == 400)
      assert(ujson.read(send("GET", "/api/sim")._2)("running").bool == false)

  describe("simulation lifecycle (start → inject → stop)"):

    it("starts a real in-process runtime and streams over OPC UA"):
      val (s1, b1) = send("POST", "/api/sim/start", """{"cell":"cell1","unit":"U-01","phase":"fill"}""")
      assert(s1 == 200)
      assert(ujson.read(b1)("running").bool)
      assert(b1.contains("fill"))

    it("rejects a second start while one is running"):
      val (status, _) = send("POST", "/api/sim/start", """{"cell":"cell1","unit":"U-01","phase":"fill"}""")
      assert(status == 400)

    it("accepts an instrument injection into the running simulation"):
      val (status, _) = send("POST", "/api/sim/inject", """{"tag":"LT-01","value":42.0}""")
      assert(status == 200)

    it("reports running from the status endpoint"):
      assert(ujson.read(send("GET", "/api/sim")._2)("running").bool)

    it("stops the simulation and reports not-running"):
      val (status, body) = send("POST", "/api/sim/stop")
      assert(status == 200)
      assert(ujson.read(body)("running").bool == false)

    it("can restart on the same OPC port after a clean stop (no port leak)"):
      val (s1, _) = send("POST", "/api/sim/start", """{"cell":"cell1","unit":"U-01","phase":"fill"}""")
      assert(s1 == 200, "restart after stop should succeed — port must have been released")
      val (s2, b2) = send("POST", "/api/sim/stop")
      assert(s2 == 200)
      assert(ujson.read(b2)("running").bool == false)
