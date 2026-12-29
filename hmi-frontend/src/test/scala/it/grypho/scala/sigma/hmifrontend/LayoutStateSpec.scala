package it.grypho.scala.sigma.hmifrontend

import it.grypho.scala.sigma.hmicore.*
import org.scalajs.dom
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AsyncFunSpec
import org.scalatest.matchers.should.Matchers
import upickle.default.write

import scala.concurrent.{ExecutionContext, Future, Promise}

/** F_0021 — the browser's copy of the view state is the open project's, as it is now. Save writes
  * that copy, so one left from before a move, or from the project before, went over the file. */
class LayoutStateSpec extends AsyncFunSpec with Matchers with BeforeAndAfterEach:

  override implicit def executionContext: ExecutionContext = ExecutionContext.Implicits.global

  private val folder  = ProjectOriginNode("folder", "Plant", folder = Some("/projects/Plant"))
  private val placed  = LayoutSidecar(Vector(OverlayObject("o1", "cell1", "U-01", "arbiter", 0.5, 0.5)))
  private val folds   = Map("nav:classes" -> true)
  private val carried = placed.copy(overlays = placed.overlays.map(_.copy(unitName = "U-02")), folds = folds)
  private val notes   = Vector("one command was dropped")

  override def beforeEach(): Unit =
    TestFixture.resetState()
    FetchStub.install()
    AppState.moveNotesVar.set(Vector.empty)
    AppState.originVar.set(Some(folder))
    AppState.layoutVar.set(placed)
    AppState.foldVar.set(folds)

  override def afterEach(): Unit =
    TestFixture.resetState()
    AppState.moveNotesVar.set(Vector.empty)
    FetchStub.uninstall()

  /** Resolves after every task queued so far, the stubbed answers' included. */
  private def settled(): Future[Unit] =
    val p = Promise[Unit]()
    val _ = dom.window.setTimeout(() => p.success(()), 0)
    p.future

  private def move() = ProjectService.moveEm(MoveEmRequest("cell1", "U-01", "arbiter", "cell1", "U-02"))

  private def requests = FetchStub.calls.map(c => s"${c.method} ${c.url}")

  describe("a move"):

    it("saves the layout, moves, and reads back the overlays the server carried along"):
      FetchStub.answer("/api/layout", write(carried))
      FetchStub.answer("/api/project/move/em", write(MoveResultResponse(notes)))
      AppState.commitMove(move())
      for _ <- settled(); _ <- settled(); _ <- settled() yield
        requests shouldBe Vector("PUT /api/layout", "POST /api/project/move/em", "GET /api/project/hierarchy", "GET /api/layout")
        FetchStub.calls.head.body shouldBe Some(write(placed.copy(folds = folds)))
        AppState.layoutVar.now() shouldBe carried
        AppState.foldVar.now() shouldBe folds
        AppState.moveNotesVar.now() shouldBe notes

    it("does not happen when the layout cannot be saved, and says why"):
      FetchStub.refuse("/api/layout", 500, """{"error":"the disk is full"}""")
      AppState.commitMove(move())
      for _ <- settled(); _ <- settled() yield
        FetchStub.callsTo("/move/") shouldBe empty
        AppState.errorVar.now() shouldBe Some("the disk is full")
        AppState.layoutVar.now() shouldBe placed

    it("needs no layout in a project without a folder, which has no file for one"):
      AppState.originVar.set(Some(ProjectOriginNode("new", "new project", None)))
      FetchStub.answer("/api/project/move/em", write(MoveResultResponse(Vector.empty)))
      FetchStub.refuse("/api/layout", 409, """{"error":"no folder yet"}""")
      AppState.commitMove(move())
      for _ <- settled(); _ <- settled(); _ <- settled() yield
        FetchStub.callsTo("/move/") should have size 1
        FetchStub.callsTo("/api/layout").map(_.method) should not contain "PUT"
        AppState.errorVar.now() shouldBe None
        AppState.foldVar.now() shouldBe folds

  describe("another project"):

    it("starts with no overlay and no fold of the one before, when it has no folder"):
      FetchStub.refuse("/api/layout", 409, """{"error":"no folder yet"}""")
      AppState.projectReplaced()
      for _ <- settled(); _ <- settled() yield
        AppState.layoutVar.now() shouldBe LayoutSidecar()
        AppState.foldVar.now() shouldBe empty
        AppState.errorVar.now() shouldBe None

    it("has its own folder's"):
      FetchStub.answer("/api/layout", write(carried))
      AppState.projectReplaced()
      for _ <- settled(); _ <- settled() yield AppState.layoutVar.now() shouldBe carried

  describe("a refresh of the same project"):

    // Saving to the library refreshes: it dropped an overlay placed and not saved yet.
    it("keeps the overlays and folds not saved yet"):
      FetchStub.answer("/api/layout", write(LayoutSidecar()))
      AppState.refresh()
      for _ <- settled(); _ <- settled() yield
        AppState.layoutVar.now() shouldBe placed
        AppState.foldVar.now() shouldBe folds
