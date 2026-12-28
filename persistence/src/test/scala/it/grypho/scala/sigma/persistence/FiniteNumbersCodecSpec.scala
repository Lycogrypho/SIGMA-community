package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*

/** F_0014 — neither decoder reads a number that is not finite: a project opened from a folder, or
  * given to `sigma simulate`, passes no validation gate before it runs. */
class FiniteNumbersCodecSpec extends AnyFunSpec with Matchers:

  private def project(limit: Double) =
    val high = Condition.OverThreshold(Tag("LT-01"), Threshold.Literal(limit))
    SigmaProject(cells = Vector(ProcessCell("C", "c", Vector(ProcessUnit("U-01", "u",
      ConditionCatalog(Map("high" -> high), Vector("high")), Vector.empty, Phases(PhaseModelKind.StateMachine, Vector.empty))))))

  private def refused(read: Either[DecodeError, SigmaProject]) = read match
    case Left(e) =>
      e.message should include("'high'")
      e.message should include("finite")
    case Right(_) => fail("it was read")

  private val values = Seq(Double.NaN, Double.PositiveInfinity, Double.NegativeInfinity)

  describe("a threshold that is not finite"):

    it("is refused in JSON"):
      values.foreach(v => withClue(s"$v: ")(refused(SigmaProject.decode(SigmaProject.encode(project(v))))))

    it("is refused in XML"):
      values.foreach(v => withClue(s"$v: ")(refused(SigmaProject.decodeXml(SigmaProject.encodeXml(project(v))))))

    it("is refused when it is a number too large for a Double"):
      val json = SigmaProject.encode(project(98765.0))
      json should include("98765")
      refused(SigmaProject.decode(json.replace("98765", "1e999")))

  it("reads the largest finite number in both formats"):
    val p = project(Double.MaxValue)
    SigmaProject.decode(SigmaProject.encode(p)) shouldBe Right(p)
    SigmaProject.decodeXml(SigmaProject.encodeXml(p)) shouldBe Right(p)
