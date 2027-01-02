package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.testkit.{DeviceInterfaceFixture, InterfaceFixture}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** F_0107 — a link's seconds without an answer stop counting at the limit that raises its alarm. They went on
  * to 32 767, where an INT turns negative, and the alarm went away with the link still lost. */
class LinkWatchdogSpec extends AnyFunSpec with Matchers:

  private def interfaces(project: SigmaProject, controller: String): String =
    StGenerator.generate(project).find(_.path == s"st/$controller/interfaces.st").fold(fail("no interfaces.st"))(_.content)

  /** Each `<counter> := <counter> + 1;` of a counter of lost seconds, with what stands before it on its line. */
  private def counting(out: String): Vector[(String, String)] =
    raw"(?m)^(.*?)\b(StaleSeconds|HbStale) := \2 \+ 1;".r.findAllMatchIn(out).map(m => (m.group(2), m.group(1))).toVector

  private def bounded(out: String, expected: (String, Int)*): Unit =
    val found = counting(out)
    found.map(_._1).distinct should contain theSameElementsAs expected.map(_._1)
    val limits = expected.toMap
    found.foreach((name, guard) => guard should include(s"$name < ${limits(name)} THEN"))
    expected.foreach((name, limit) => out should include(s"$name >= $limit"))

  private val codesys = "CODESYS Control Win"

  it("the request and the heartbeat of a device"):
    bounded(interfaces(DeviceInterfaceFixture.project(codesys, DeviceInterfaceFixture.drive), "PLC-1"), "StaleSeconds" -> 3, "HbStale" -> 3)

  it("the heartbeat of another controller, twice its period"):
    bounded(interfaces(InterfaceFixture.project(protocol = Protocol.ModbusTcp, consumer = codesys, producer = codesys), "PLC-2"),
      "StaleSeconds" -> 4)
