package it.grypho.scala.sigma.guards

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

class SourceRulesSpec extends AnyFunSpec with Matchers:

  private def rules(code: String) = SourceRules.violations("F.scala", code).map(_.rule.takeWhile(_ != ' '))

  describe("Option.get"):

    it("is caught in code"):
      rules("val n = u.classRef.get") shouldBe Vector("Option.get")

    // Several of the 13 sites the survey found lived in error messages.
    it("is caught inside an interpolation, including a nested one"):
      rules("""Left(s"bound to '${u.classRef.get}'")""") shouldBe Vector("Option.get")
      rules("""Left(s"a ${f(s"b ${x.get}")} c")""") shouldBe Vector("Option.get")

    it("is caught as an argument, the shape Reverse.scala had"):
      rules("Path.of(params.projectFile.get)") shouldBe Vector("Option.get")

    it("is not getOrElse, get(...) or a getter name"):
      rules("a.getOrElse(1); m.get(k); x.getValue; y.get()") shouldBe empty

    it("is not counted in comments or ordinary string contents"):
      rules("// use .get here\n/* x.get */ val s = \"call .get\"") shouldBe empty

    it("is not counted in a triple-quoted string"):
      rules("val s = \"\"\"line .get\nnull too\"\"\"") shouldBe empty

    it("is allowed on a line that says why"):
      rules("ks.flatMap(m.get) // get-ok: Map.get as a function") shouldBe empty

  describe("null"):

    it("is caught in code"):
      rules("if raw == null then ()") shouldBe Vector("null")

    it("is not ujson.Null, scala.xml.Null or a word in a string"):
      rules("""val a = ujson.Null; val b = Null; val c = "Level not null"""") shouldBe empty

    it("is allowed at a Java boundary that says why"):
      rules("Elem(null, l, a, TopScope, false) // null-ok: scala-xml no prefix") shouldBe empty

    it("reports the right line number"):
      SourceRules.violations("F.scala", "a\nb\nval x = null").map(_.line) shouldBe Vector(3)

  describe("an Option compared with =="):

    it("is caught against Some(...) and None, either operator"):
      rules("if u.classRef == Some(n) then ()") shouldBe Vector("Option==")
      rules("if u.classRef != None then ()") shouldBe Vector("Option==")
      rules("val b = o==None") shouldBe Vector("Option==")

    it("is not .contains, a name that starts with None, or a comparison in prose"):
      rules("o.contains(n); o.isEmpty; x == NoneOfThese; y == Something(1)") shouldBe empty
      rules("// (`classRef == None`)\nval s = \"x == Some(1)\"") shouldBe empty

  describe("the scanned roots"):

    def tree(dirs: String*): java.nio.file.Path =
      val root = java.nio.file.Files.createTempDirectory("rules")
      dirs.foreach(d => java.nio.file.Files.createDirectories(root.resolve(d)))
      root

    it("are a plain module's sources and both halves of a cross-built one, and nothing else"):
      val root = tree("a/src/main/scala", "b/.jvm/src/main/scala", "b/.js/src/main/scala",
                      "c/src/test/scala", "d/docs")
      SourceRules.scannedRoots(root).map(p => root.relativize(p).toString.replace('\\', '/')) shouldBe
        Vector("a/src/main/scala", "b/.js/src/main/scala", "b/.jvm/src/main/scala")

    it("are scanned for .scala files only, and report repository-relative paths"):
      val root = tree("a/src/main/scala/p")
      java.nio.file.Files.writeString(root.resolve("a/src/main/scala/p/X.scala"), "val n = o.get\n")
      java.nio.file.Files.writeString(root.resolve("a/src/main/scala/p/notes.md"), "o.get\n")
      SourceRules.scan(root).map(v => (v.file, v.line)) shouldBe Vector(("a/src/main/scala/p/X.scala", 1))

    // SIGMA F_0156: a check that read nothing has proved nothing.
    it("fail the guard when there is no source root at all"):
      val root = tree("c/src/test/scala", "d/docs")
      SourceRules.check(root).swap.getOrElse("") should include("nothing was checked")

    it("pass the guard on clean sources and fail it on a violation"):
      val root = tree("a/src/main/scala/p")
      java.nio.file.Files.writeString(root.resolve("a/src/main/scala/p/X.scala"), "val n = o.getOrElse(0)\n")
      SourceRules.check(root).isRight shouldBe true
      java.nio.file.Files.writeString(root.resolve("a/src/main/scala/p/Y.scala"), "val n = o.get\n")
      SourceRules.check(root).swap.getOrElse("") should include("a/src/main/scala/p/Y.scala:1")

  describe("the stripping itself"):

    it("handles char literals, including a quote and an escape"):
      rules("val q = '\"'; val n = '\\n'; val s = \".get\"") shouldBe empty

    it("handles nested block comments"):
      rules("/* a /* b */ x.get */ val ok = 1") shouldBe empty

    it("returns to code after an interpolation closes"):
      rules("""val s = s"${a}" ; val n = o.get""") shouldBe Vector("Option.get")
