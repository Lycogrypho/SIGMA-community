package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.ScadaAddresses
import it.grypho.scala.sigma.generators.*
import org.scalatest.Assertions.fail

/** SIGMA F_0056 — the interfaces' project and the consumer's address of its lost-link flag. Shared by
  * `AlarmExportSpec` and the other backends' specs (SIGMA F_0161 step 7b). */
object AlarmExportFixture:

  val project = InterfaceFixture.project()
  val siemens = ScadaAddresses.SiemensNamespaceUri
  val address = s"""nsu=$siemens;s="PL2_SCADA"."PL1_PL2_Tank_CommLost""""
  def file(files: Vector[GeneratedFile], path: String): String =
    files.find(_.path == path).fold(fail(s"no $path"))(_.content)
