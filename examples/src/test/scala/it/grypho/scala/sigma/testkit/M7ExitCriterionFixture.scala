package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.examples.*
import it.grypho.scala.sigma.persistence.SigmaProject

/** M7 exit criterion — the reference tank project the SCADA/OPC vendor backends generate from, and
  * the reader of a generated file's data rows. Shared by the SCADA
  * backends' specs (SIGMA F_0161 step 7c). */
object M7ExitCriterionFixture:

  val project = SigmaProject(cells = Vector(ReferenceProjectExtended.tank))

  def dataRows(content: String): Vector[String] =
    content.split("\n").toVector.tail.filter(_.nonEmpty)
