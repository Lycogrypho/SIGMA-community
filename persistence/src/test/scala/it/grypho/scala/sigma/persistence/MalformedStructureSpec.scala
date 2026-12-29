package it.grypho.scala.sigma.persistence

import it.grypho.scala.sigma.core.behavior.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** F_0029: a document whose structure is wrong is refused with what is wrong. Each of these was read,
  * as something the document does not say. */
class MalformedStructureSpec extends AnyFunSpec with Matchers:

  private val (lt, xv) = (Tag("LT-01"), Tag("XV-01"))

  private val project = SigmaProject(
    cells = Vector(ProcessCell("cell1", "Cell", Vector(ProcessUnit("U-01", "Tank",
      ConditionCatalog(
        Map(
          "both"  -> Condition.And(Condition.Status(lt), Condition.Status(xv)),
          "not"   -> Condition.Negate(Condition.Status(lt)),
          "ready" -> Condition.Status(xv)),
        Vector("both", "not", "ready")),
      Vector(EquipmentModule("EM-01", "Inlet",
        parameters     = Vector(Parameter("Max level", "%", 0.0, 100.0)),
        controlModules = Vector(PrimitiveCM(CmType.AI, lt, "Level", configParams = Map("Config_Hyst" -> 1.0))),
        states         = Vector(State("open", Vector.empty)))),
      Phases(PhaseModelKind.StateMachine, Vector(Phase("fill", PhaseSlot.Flat(), PhaseSlot.Flat()))))))),
    classes = ClassCatalog(emClasses = Map("Feeder" -> EmClass("Feeder"))))

  private val xml = SigmaProject.encodeXml(project, indent = 0)

  /** `text` with its one `from` replaced; a `from` that is not there would prove nothing. */
  private def broken(text: String, from: String, to: String): String =
    withClue(s"'$from' in $text: ")(text.split(java.util.regex.Pattern.quote(from), -1).length shouldBe 2)
    text.replace(from, to)

  private def refusal(result: Either[DecodeError, SigmaProject]): String =
    result match
      case Left(e)  => e.toString
      case Right(_) => fail("the document was read")

  private def xmlRefusal(from: String, to: String): String = refusal(SigmaProject.decodeXml(broken(xml, from, to)))

  describe("XML"):

    it("reads the document as SIGMA writes it"):
      SigmaProject.decodeXml(xml) shouldBe Right(project)

    it("refuses two conditions of one name"):
      xmlRefusal("name=\"ready\"", "name=\"not\"") should (include("condition") and include("'not'"))

    it("refuses two values for one key, in every list read as a map"):
      val param = "<param name=\"Config_Hyst\" value=\"1.0\"/>"
      xmlRefusal(param, param + param.replace("1.0", "2.0")) should include("'Config_Hyst'")
      val feeder = xml.substring(xml.indexOf("<emClass "), xml.indexOf("</emClasses>"))
      xmlRefusal(feeder, feeder + feeder) should include("'Feeder'")

    it("refuses an And of three, and a Negate of none"):
      val status = "<cond type=\"Status\" tag=\"LT-01\"/>"
      val and    = xml.substring(xml.indexOf("<condition name=\"both\""), xml.indexOf("<condition name=\"not\""))
      val not    = xml.substring(xml.indexOf("<condition name=\"not\""), xml.indexOf("<condition name=\"ready\""))
      xmlRefusal(and, and.replace("</condition>", status + "</condition>")) should (include("And") and include("3"))
      xmlRefusal(not, "<condition name=\"not\" type=\"Negate\"/>") should (include("Negate") and include("0"))

    it("refuses an element without its name or id, and says which"):
      for (from, element, attribute) <- Seq(
             (" name=\"cell1\"",     "cell",      "name"),
             (" id=\"U-01\"",        "unit",      "id"),
             (" id=\"EM-01\"",       "em",        "id"),
             (" name=\"ready\"",     "condition", "name"),
             (" name=\"Max level\"", "parameter", "name"),
             (" name=\"open\"",      "state",     "name"),
             (" name=\"fill\"",      "phase",     "name"),
             (" name=\"Feeder\"",    "emClass",   "name"))
      do withClue(s"$from: ")(xmlRefusal(from, "") should (include(s"<$element>") and include(s"'$attribute'")))

    it("refuses a control module without its tag"):
      val cm = xml.substring(xml.indexOf("<cm "), xml.indexOf(">", xml.indexOf("<cm ")))
      xmlRefusal(cm, cm.replace(" tag=\"LT-01\"", "")) should (include("<cm>") and include("'tag'"))

  describe("JSON"):

    /** The project's JSON with its conditions' `order` as given, or without one. */
    def ordered(order: String*): Either[DecodeError, SigmaProject] =
      val doc = ujson.read(SigmaProject.encode(project))
      val cat = doc("cells")(0)("units")(0)("conditions").obj
      withClue("the document's own order: ")(cat("order").arr.map(_.str).toSeq shouldBe Seq("both", "not", "ready"))
      if order.isEmpty then cat.remove("order") else cat("order") = ujson.Arr.from(order)
      SigmaProject.decode(doc.render())

    it("reads the document as SIGMA writes it, and one with no order"):
      ordered("both", "not", "ready") shouldBe Right(project)
      ordered().map(_.cells.head.units.head.conditions.order) shouldBe Right(Vector.empty)

    it("refuses an order that lists a condition twice"):
      refusal(ordered("both", "not", "not")) should include("'not'")

    it("refuses an order that lists a condition there is not"):
      refusal(ordered("both", "gone")) should include("'gone'")
