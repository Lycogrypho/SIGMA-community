package it.grypho.scala.sigma.guards

import org.scalatest.LoneElement
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.{Files, Path}

/** SIGMA D_0007 — the published-set guard, on Ivy repositories built here; SIGMA F_0163 — each artifact's
  * licence pinned. */
class PublishedSetSpec extends AnyFunSpec with Matchers with LoneElement:

  private def pom(licence: String, comments: String = "") =
    s"<project><url>u</url><licenses><license><name>$licence</name>$comments</license></licenses><scm>s</scm></project>"

  /** The EPL-2.0 permission's words, wrapped as a POM wraps them. */
  private val epl = s"<comments>${PublishedSet.EplWords.replace(" grant ", "\n   grant ")}.</comments>"
  private val full = pom("AGPL-3.0-only", epl)
  private val exception = PublishedSet.Licences("agpl-exception")

  private def repo(modules: (String, String, String)*): Path =
    val root = Files.createTempDirectory("ivy")
    modules.foreach { (m, v, pom) =>
      val dir = Files.createDirectories(root.resolve("it.grypho").resolve(m).resolve(v).resolve("poms"))
      Files.writeString(dir.resolve(s"$m.pom"), pom)
    }
    root

  it("passes exactly the expected modules at the version, each POM complete"):
    PublishedSet.problems(repo(("a_3", "1.0", full), ("b_3", "1.0", full), ("c_3", "0.9", full)),
      "it.grypho", "1.0", Map("a_3" -> "agpl", "b_3" -> "agpl")) shouldBe empty

  it("names a module published that is no library, and one expected that is absent"):
    PublishedSet.problems(repo(("a_3", "1.0", full), ("cli_3", "1.0", full)), "it.grypho", "1.0",
      Map("a_3" -> "agpl", "b_3" -> "agpl")) shouldBe
      Vector("cli_3 is published, and is no library", "b_3 is not published")

  it("names every element a POM lacks"):
    PublishedSet.problems(repo(("a_3", "1.0", "<project><url>u</url></project>")), "it.grypho", "1.0",
      Map("a_3" -> "agpl")) shouldBe
      Vector("a_3's POM has no <licenses>", "a_3's POM has no <scm>", "a_3's POM names no licence, not AGPL-3.0-only",
        "a_3's POM does not quote the EPL-2.0 linking permission")

  it("fails a POM whose licence is not its pin"):
    PublishedSet.problems(repo(("a_3", "1.0", pom("LGPL-3.0-only", epl))), "it.grypho", "1.0", Map("a_3" -> "gpl")) shouldBe
      Vector("a_3's POM names LGPL-3.0-only, not GPL-3.0-only")

  it("holds an exception module to the exception's name and its quoted words, wrapped as a POM wraps them"):
    val quoted = s"<comments>${PublishedSet.ExceptionWords.replace(" you ", "\n   you ")} the output\n\n${PublishedSet.EplWords}.</comments>"
    PublishedSet.licenceProblems("a_3", pom(exception, quoted), "agpl-exception") shouldBe empty
    PublishedSet.licenceProblems("a_3", pom(exception, epl), "agpl-exception") shouldBe
      Vector("a_3's POM does not quote the output exception")
    PublishedSet.licenceProblems("a_3", pom("AGPL-3.0-only", quoted), "agpl-exception") shouldBe
      Vector(s"a_3's POM names AGPL-3.0-only, not $exception")

  it("holds every GPL and AGPL module to quoting the EPL-2.0 linking permission"):
    for code <- Vector("gpl", "agpl") do
      PublishedSet.licenceProblems("a_3", pom(PublishedSet.Licences(code), epl), code) shouldBe empty
      PublishedSet.licenceProblems("a_3", pom(PublishedSet.Licences(code)), code) shouldBe
        Vector("a_3's POM does not quote the EPL-2.0 linking permission")

  it("refuses a pin that names no licence, and an entry that is not module=licence"):
    PublishedSet.licenceProblems("a_3", full, "lgpl").loneElement should include("pinned to 'lgpl'")
    PublishedSet.parsePins("a_3=agpl, b_3=gpl") shouldBe Right(Map("a_3" -> "agpl", "b_3" -> "gpl"))
    PublishedSet.parsePins("a_3=agpl,b_3") shouldBe Left(Vector("'b_3' is not <module>=<licence>"))

  /** `sigma-hmi_3` at 1.0 with a JAR of `entries`; no JAR for `None`. */
  private def hmiRepo(entries: Option[Seq[String]]): Path =
    val root = repo((PublishedSet.HmiModule, "1.0", full))
    entries.foreach { names =>
      val jars = Files.createDirectories(root.resolve("it.grypho").resolve(PublishedSet.HmiModule).resolve("1.0").resolve("jars"))
      val zip  = new java.util.zip.ZipOutputStream(Files.newOutputStream(jars.resolve(s"${PublishedSet.HmiModule}.jar")))
      try names.foreach { n => zip.putNextEntry(new java.util.zip.ZipEntry(n)); zip.closeEntry() }
      finally zip.close()
    }
    root

  it("fails an HMI library without the browser bundle, which git ignores (D_0005)"):
    val pins = Map(PublishedSet.HmiModule -> "agpl")
    PublishedSet.problems(hmiRepo(Some(Seq("a.class", PublishedSet.UiBundle))), "it.grypho", "1.0", pins) shouldBe empty
    PublishedSet.problems(hmiRepo(Some(Seq("a.class"))), "it.grypho", "1.0", pins).loneElement should include("sbt buildUi")
    PublishedSet.problems(hmiRepo(None), "it.grypho", "1.0", pins).loneElement should include("has no JAR")

  it("holds the tests JARs to the modules named, each with its licence (D_0055)"):
    val pins = Map("a_3" -> "agpl", "b_3" -> "agpl")
    val root = repo(("a_3", "1.0", full), ("b_3", "1.0", full))
    def testsJar(m: String, entry: String): Unit =
      val jars = Files.createDirectories(root.resolve("it.grypho").resolve(m).resolve("1.0").resolve("jars"))
      val zip  = new java.util.zip.ZipOutputStream(Files.newOutputStream(jars.resolve(s"$m-tests.jar")))
      try { zip.putNextEntry(new java.util.zip.ZipEntry(entry)); zip.closeEntry() }
      finally zip.close()
    def problems(tests: String*) = PublishedSet.problems(root, "it.grypho", "1.0", pins, tests.toSet)

    problems() shouldBe empty
    problems("a_3") shouldBe Vector("a_3 has no tests JAR")
    testsJar("a_3", "META-INF/LICENSE")
    problems("a_3") shouldBe empty
    problems() shouldBe Vector("a_3 publishes a tests JAR, which build.sbt does not list")
    testsJar("b_3", "B.class")
    problems("a_3", "b_3") shouldBe Vector("b_3's tests JAR has no META-INF/LICENSE")
    Guards.run(List("published-set", root.toString, "it.grypho", "1.0", "a_3=agpl,b_3=agpl", "a_3")).isLeft shouldBe true

  it("answers through the guards' entry point"):
    Guards.run(List("published-set", repo(("a_3", "1.0", full)).toString, "it.grypho", "1.0", "a_3=agpl")).isRight shouldBe true
    Guards.run(List("published-set", repo(("a_3", "1.0", full)).toString, "it.grypho", "1.0", "a_3")).isLeft shouldBe true
