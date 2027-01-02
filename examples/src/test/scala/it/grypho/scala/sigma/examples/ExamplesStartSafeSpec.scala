package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.core.behavior.ModelNotes
import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.testkit.GoldenOutputs
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}

/** D_0100 — a generated equipment module is in its first declared state after a download, so an example that
  * declares the running state first teaches a heater that is on before Start. No example has a note. */
class ExamplesStartSafeSpec extends AnyFunSpec with Matchers:

  private val stirrer =
    val file = "ExampleProjects/StirrerTank"
    file -> SigmaProject.readAnyVersion(Files.readString(Path.of(file), UTF_8), xml = false)
      .fold(e => fail(s"cannot read $file: $e"), identity)

  (GoldenOutputs.projects :+ stirrer).foreach { (name, project) =>
    it(s"$name has nothing to note"):
      ModelNotes.of(project.flattenAll.fold(e => fail(e.toString), identity).cells) shouldBe empty
  }
