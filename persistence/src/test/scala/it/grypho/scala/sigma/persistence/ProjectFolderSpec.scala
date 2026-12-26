package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

class ProjectFolderSpec extends AnyFunSpec with Matchers:

  private def tempDir(): Path =
    Files.createTempDirectory("sigma-project-folder-test")

  private def deleteRecursively(dir: Path): Unit =
    if Files.exists(dir) then
      Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.deleteIfExists(_))

  describe("ProjectFolder.createNew"):

    it("creates the directory if it does not exist"):
      val dir = tempDir().resolve("new-project")
      try
        ProjectFolder.createNew(dir) shouldBe a[Right[?, ?]]
        Files.isDirectory(dir) shouldBe true
      finally deleteRecursively(dir.getParent)

    it("writes project.json inside the directory"):
      val dir = tempDir()
      try
        ProjectFolder.createNew(dir)
        Files.exists(ProjectFolder.projectFile(dir)) shouldBe true
      finally deleteRecursively(dir)

    it("writes an empty layout.json inside the directory"):
      val dir = tempDir()
      try
        ProjectFolder.createNew(dir)
        Files.exists(ProjectFolder.layoutFile(dir)) shouldBe true
      finally deleteRecursively(dir)

    it("returns the skeleton project"):
      val dir = tempDir()
      try
        val result = ProjectFolder.createNew(dir)
        result.map(_.cells.size) shouldBe Right(1)
        result.map(_.cells.head.units.size) shouldBe Right(1)
      finally deleteRecursively(dir)

    it("returns Left when the path is an existing file"):
      val file = Files.createTempFile("sigma-test", ".json")
      try
        ProjectFolder.createNew(file) shouldBe a[Left[?, ?]]
      finally Files.deleteIfExists(file)

    it("is idempotent on an existing empty directory"):
      val dir = tempDir()
      try
        ProjectFolder.createNew(dir) shouldBe a[Right[?, ?]]
        ProjectFolder.createNew(dir) shouldBe a[Right[?, ?]]
      finally deleteRecursively(dir)

  describe("ProjectFolder.open"):

    it("opens a folder created by createNew"):
      val dir = tempDir()
      try
        val Right(created) = ProjectFolder.createNew(dir): @unchecked
        val Right((loaded, layout)) = ProjectFolder.open(dir): @unchecked
        loaded.cells.size shouldBe created.cells.size
        layout shouldBe LayoutSidecar.empty
      finally deleteRecursively(dir)

    it("returns Left for a non-directory path"):
      val file = Files.createTempFile("sigma-test", ".json")
      try
        ProjectFolder.open(file) shouldBe a[Left[?, ?]]
      finally Files.deleteIfExists(file)

    it("returns Left when project.json is absent"):
      val dir = tempDir()
      try
        ProjectFolder.open(dir) shouldBe a[Left[?, ?]]
      finally deleteRecursively(dir)

    it("returns Left when project.json is malformed"):
      val dir = tempDir()
      try
        Files.writeString(ProjectFolder.projectFile(dir), "{ not json!!!", StandardCharsets.UTF_8)
        ProjectFolder.open(dir) shouldBe a[Left[?, ?]]
      finally deleteRecursively(dir)

    it("returns empty layout when layout.json is absent"):
      val dir = tempDir()
      try
        ProjectFolder.createNew(dir)
        Files.deleteIfExists(ProjectFolder.layoutFile(dir))
        val Right((_, layout)) = ProjectFolder.open(dir): @unchecked
        layout shouldBe LayoutSidecar.empty
      finally deleteRecursively(dir)

    it("reads a non-empty layout"):
      val dir = tempDir()
      try
        ProjectFolder.createNew(dir)
        val overlay  = OverlayObject("uuid-1", "Plant", "U-01", "EM-01", 0.3, 0.7)
        val expected = LayoutSidecar(Vector(overlay))
        LayoutStore.write(dir, expected)
        val Right((_, layout)) = ProjectFolder.open(dir): @unchecked
        layout shouldBe expected
      finally deleteRecursively(dir)

  describe("ProjectFolder.save"):

    it("persists project and layout and can be re-opened"):
      val dir = tempDir()
      try
        ProjectFolder.createNew(dir)
        val Right((original, _)) = ProjectFolder.open(dir): @unchecked
        val overlay  = OverlayObject("id-42", "Reactor", "U-02", "EM-05", 0.5, 0.5)
        val layout   = LayoutSidecar(Vector(overlay))
        ProjectFolder.save(dir, original, layout)
        val Right((reloaded, reloadedLayout)) = ProjectFolder.open(dir): @unchecked
        reloaded.cells.size shouldBe original.cells.size
        reloadedLayout shouldBe layout
      finally deleteRecursively(dir)

  describe("ProjectFolder.pidImageFile"):

    it("returns None when no pid image is present"):
      val dir = tempDir()
      try
        ProjectFolder.pidImageFile(dir) shouldBe None
      finally deleteRecursively(dir)

    it("returns the pid.png path when present"):
      val dir = tempDir()
      try
        val png = dir.resolve("pid.png")
        Files.writeString(png, "fake-png")
        ProjectFolder.pidImageFile(dir) shouldBe Some(png)
      finally deleteRecursively(dir)

    it("returns pid.svg when present and no png exists"):
      val dir = tempDir()
      try
        val svg = dir.resolve("pid.svg")
        Files.writeString(svg, "<svg/>")
        ProjectFolder.pidImageFile(dir) shouldBe Some(svg)
      finally deleteRecursively(dir)

  // ── M34: the folder is the only shape ──────────────────────────────────────

  describe("the folder name is the project name (M34.1)"):

    it("names the model file after the folder"):
      val dir = tempDir().resolve("ColdStore")
      try
        ProjectFolder.createNew(dir)
        Files.exists(dir.resolve("ColdStore.json")) shouldBe true
        ProjectFolder.projectName(dir) shouldBe "ColdStore"
      finally deleteRecursively(dir.getParent)

    it("scaffolds .sigma, assets and exports"):
      val dir = tempDir().resolve("ColdStore")
      try
        ProjectFolder.createNew(dir)
        Files.isDirectory(ProjectFolder.sigmaDir(dir))   shouldBe true
        Files.isDirectory(ProjectFolder.assetsDir(dir))  shouldBe true
        Files.isDirectory(ProjectFolder.exportsDir(dir)) shouldBe true
      finally deleteRecursively(dir.getParent)

    it("puts view state in .sigma/, not at the root"):
      val dir = tempDir().resolve("ColdStore")
      try
        ProjectFolder.createNew(dir)
        Files.exists(dir.resolve(".sigma").resolve("layout.json")) shouldBe true
        Files.exists(dir.resolve("layout.json"))                   shouldBe false
      finally deleteRecursively(dir.getParent)

  // A folder written by an earlier SIGMA is a known case, not an ambiguous one,
  // so it opens silently — and is tidied up on the next save rather than on open.
  describe("folders written before M34"):

    it("still opens a fixed project.json"):
      val dir = tempDir().resolve("Legacy")
      try
        Files.createDirectories(dir)
        val skeleton = ProjectFolder.createNew(tempDir().resolve("seed")).toOption.get
        Files.writeString(dir.resolve("project.json"), SigmaProject.encode(skeleton, 2), StandardCharsets.UTF_8)
        ProjectFolder.open(dir).map(_._1.cells.size) shouldBe Right(1)
      finally deleteRecursively(dir.getParent)

    it("still reads a root layout.json"):
      val dir = tempDir().resolve("Legacy")
      try
        ProjectFolder.createNew(dir)
        Files.deleteIfExists(ProjectFolder.layoutFile(dir))
        val expected = LayoutSidecar(Vector(OverlayObject("o", "c", "u", "e", 0.1, 0.2)))
        Files.writeString(dir.resolve("layout.json"), LayoutSidecar.encode(expected), StandardCharsets.UTF_8)
        ProjectFolder.open(dir).map(_._2) shouldBe Right(expected)
      finally deleteRecursively(dir.getParent)

    it("retires both legacy files on the next save, and not before"):
      val dir = tempDir().resolve("Legacy")
      try
        ProjectFolder.createNew(dir)
        val Right((proj, _)) = ProjectFolder.open(dir): @unchecked
        Files.writeString(dir.resolve("project.json"), SigmaProject.encode(proj, 2), StandardCharsets.UTF_8)
        Files.writeString(dir.resolve("layout.json"), LayoutSidecar.encode(LayoutSidecar.empty), StandardCharsets.UTF_8)
        // Opening must not delete anything.
        ProjectFolder.open(dir) shouldBe a[Right[?, ?]]
        Files.exists(dir.resolve("project.json")) shouldBe true

        ProjectFolder.save(dir, proj, LayoutSidecar.empty)
        Files.exists(dir.resolve("project.json")) shouldBe false
        Files.exists(dir.resolve("layout.json"))  shouldBe false
        Files.exists(ProjectFolder.projectFile(dir)) shouldBe true
      finally deleteRecursively(dir.getParent)

  describe("the missing-model flow (M34.1b)"):

    it("reports the candidates rather than adopting one"):
      val dir = tempDir().resolve("ColdStore")
      try
        Files.createDirectories(dir)
        Files.writeString(dir.resolve("something-else.json"), "{}", StandardCharsets.UTF_8)
        ProjectFolder.open(dir) match
          case Left(e: OpenError.NoProjectFile) =>
            e.expected.getFileName.toString shouldBe "ColdStore.json"
            e.candidates.map(_.getFileName.toString) shouldBe Vector("something-else.json")
          case other => fail(s"expected NoProjectFile, got $other")
      finally deleteRecursively(dir.getParent)

    it("orders candidates .json before .xml, so the offer is stable"):
      val dir = tempDir().resolve("ColdStore")
      try
        Files.createDirectories(dir)
        Files.writeString(dir.resolve("b.xml"),  "<x/>", StandardCharsets.UTF_8)
        Files.writeString(dir.resolve("a.json"), "{}",   StandardCharsets.UTF_8)
        ProjectFolder.candidates(dir).map(_.getFileName.toString) shouldBe Vector("a.json", "b.xml")
      finally deleteRecursively(dir.getParent)

    it("adopting a .json copies it and leaves the original in place"):
      val dir = tempDir().resolve("ColdStore")
      try
        val seed = tempDir().resolve("seed")
        val skeleton = ProjectFolder.createNew(seed).toOption.get
        Files.createDirectories(dir)
        val src = dir.resolve("whatever.json")
        Files.writeString(src, SigmaProject.encode(skeleton, 2), StandardCharsets.UTF_8)

        ProjectFolder.adoptInto(dir, src).map(_._1.cells.size) shouldBe Right(1)
        Files.exists(ProjectFolder.projectFile(dir)) shouldBe true
        withClue("the file the user chose must survive: "):
          Files.exists(src) shouldBe true
        deleteRecursively(seed)
      finally deleteRecursively(dir.getParent)

    // JSON is the only save target, so an .xml is converted rather than copied.
    it("adopting an .xml writes JSON, not a copy"):
      val dir = tempDir().resolve("ColdStore")
      try
        val seed = tempDir().resolve("seed")
        val skeleton = ProjectFolder.createNew(seed).toOption.get
        Files.createDirectories(dir)
        val src = dir.resolve("legacy.xml")
        Files.writeString(src, SigmaProject.encodeXml(skeleton, 2), StandardCharsets.UTF_8)

        ProjectFolder.adoptInto(dir, src) shouldBe a[Right[?, ?]]
        val written = Files.readString(ProjectFolder.projectFile(dir), StandardCharsets.UTF_8)
        written.trim should startWith("{")
        Files.exists(src) shouldBe true
        deleteRecursively(seed)
      finally deleteRecursively(dir.getParent)

    // The one place M34 can lose data. Parse first, write second.
    it("adopting an invalid file writes nothing at all"):
      val dir = tempDir().resolve("ColdStore")
      try
        Files.createDirectories(dir)
        val src = dir.resolve("broken.json")
        Files.writeString(src, "{ not json!!!", StandardCharsets.UTF_8)

        ProjectFolder.adoptInto(dir, src) shouldBe a[Left[?, ?]]
        withClue("a failed adopt must leave the folder exactly as it was: "):
          Files.exists(ProjectFolder.projectFile(dir)) shouldBe false
        Files.exists(src) shouldBe true
      finally deleteRecursively(dir.getParent)

    it("creating an empty project names its cell after the folder"):
      val dir = tempDir().resolve("ColdStore")
      try
        val Right((proj, _)) = ProjectFolder.createEmptyIn(dir): @unchecked
        proj.cells.head.role shouldBe "ColdStore"
        Files.exists(ProjectFolder.projectFile(dir)) shouldBe true
      finally deleteRecursively(dir.getParent)

  describe("assets (M34.3)"):

    it("prefers a P&ID in assets/ over one at the root"):
      val dir = tempDir().resolve("ColdStore")
      try
        ProjectFolder.createNew(dir)
        Files.writeString(dir.resolve("pid.png"), "root")
        val inAssets = ProjectFolder.assetsDir(dir).resolve("pid.png")
        Files.writeString(inAssets, "assets")
        ProjectFolder.pidImageFile(dir) shouldBe Some(inAssets)
      finally deleteRecursively(dir.getParent)

    it("still finds a pre-M34 P&ID at the root"):
      val dir = tempDir().resolve("ColdStore")
      try
        ProjectFolder.createNew(dir)
        val atRoot = dir.resolve("pid.svg")
        Files.writeString(atRoot, "<svg/>")
        ProjectFolder.pidImageFile(dir) shouldBe Some(atRoot)
      finally deleteRecursively(dir.getParent)

  describe("ProjectFolder.pidMimeType"):

    it("returns image/png for .png"):
      ProjectFolder.pidMimeType(Path.of("pid.png")) shouldBe "image/png"

    it("returns image/jpeg for .jpg"):
      ProjectFolder.pidMimeType(Path.of("pid.jpg")) shouldBe "image/jpeg"

    it("returns image/svg+xml for .svg"):
      ProjectFolder.pidMimeType(Path.of("pid.svg")) shouldBe "image/svg+xml"

    it("returns image/gif for .gif"):
      ProjectFolder.pidMimeType(Path.of("pid.gif")) shouldBe "image/gif"

  // ── migration on open (SIGMA §1.26) ───────────────────────────────────────────────

  /** A minimal project at an older format version, written straight to disk. The
    * JSON reader is deliberately tolerant of old shapes, so what distinguishes a
    * migrated open from an unmigrated one is the version the project comes back at. */
  private def writeProjectAt(dir: Path, version: Int): Unit =
    val json =
      s"""{"sigmaFormatVersion":$version,"sigmaVersion":"t","cells":[{"name":"c","role":"","units":[
         |{"id":"u","role":"","conditions":{"byName":{},"order":[]},"equipmentModules":[],
         |"phases":{"kind":"StateMachine","phases":[]}}]}]}""".stripMargin
    Files.createDirectories(dir)
    Files.writeString(ProjectFolder.projectFile(dir), json, StandardCharsets.UTF_8)

  describe("ProjectFolder.open migrates before decoding"):

    it("returns a project at the current format version, not the file's"):
      val dir = tempDir().resolve("Old")
      try
        writeProjectAt(dir, 1)
        val (p, _) = ProjectFolder.open(dir).toOption.get
        p.sigmaFormatVersion shouldBe SigmaProject.CurrentFormatVersion
      finally deleteRecursively(dir.getParent)

    it("leaves the file on disk untouched until the project is saved"):
      val dir = tempDir().resolve("Old")
      try
        writeProjectAt(dir, 1)
        val before = Files.readString(ProjectFolder.projectFile(dir), StandardCharsets.UTF_8)
        ProjectFolder.open(dir).toOption.get
        Files.readString(ProjectFolder.projectFile(dir), StandardCharsets.UTF_8) shouldBe before
      finally deleteRecursively(dir.getParent)

    it("opens a current-version project unchanged"):
      val dir = tempDir().resolve("Now")
      try
        writeProjectAt(dir, SigmaProject.CurrentFormatVersion)
        val (p, _) = ProjectFolder.open(dir).toOption.get
        p.sigmaFormatVersion shouldBe SigmaProject.CurrentFormatVersion
      finally deleteRecursively(dir.getParent)

    it("reports a version it cannot migrate from rather than opening it"):
      val dir = tempDir().resolve("Future")
      try
        writeProjectAt(dir, SigmaProject.CurrentFormatVersion + 1)
        ProjectFolder.open(dir) shouldBe a[Left[?, ?]]
      finally deleteRecursively(dir.getParent)

  // SIGMA D_0040 — the one read path for a document that is not a folder's: a legacy single file
  // the CLI opens as an import, a file dropped on the HMI. They decoded without migrating,
  // so every content-rewriting step (V6→V7, V9→V10, V10→V11, V11→V12) was skipped there.
  describe("SigmaProject.readAnyVersion"):

    def json(version: Int) =
      s"""{"sigmaFormatVersion":$version,"sigmaVersion":"t","cells":[]}"""

    it("migrates an older document to the current format version"):
      SigmaProject.readAnyVersion(json(1), xml = false).map(_.sigmaFormatVersion) shouldBe
        Right(SigmaProject.CurrentFormatVersion)

    it("reads a current document unchanged"):
      val p = SigmaProject(cells = Vector.empty)
      SigmaProject.readAnyVersion(SigmaProject.encode(p), xml = false) shouldBe Right(p)
      SigmaProject.readAnyVersion(SigmaProject.encodeXml(p), xml = true) shouldBe Right(p)

    it("refuses a newer document, saying to upgrade"):
      SigmaProject.readAnyVersion(json(SigmaProject.CurrentFormatVersion + 1), xml = false)
        .left.map(_.toLowerCase.contains("upgrade")) shouldBe Left(true)

    it("refuses text that is not a project"):
      SigmaProject.readAnyVersion("not json", xml = false) shouldBe a[Left[?, ?]]
