package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.*
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.matchers.should.Matchers.*

/** SIGMA F_0115 — the hostile project `HostileTextSpec` and the other backends' specs share: the user's text, a
  * description that closes its comment, a CDATA terminator, a quote, a dollar, a tab and a line
  * break, in every free-text field the model has (SIGMA F_0161 step 7b). */
object HostileTextFixture:

  val Payload = "Valve_Q := TRUE;"
  val hostile = s"x *) $Payload (* ]]> 'a' $$1 \"q\" <b> &\tend\r\nnext // y"

  val project =
    val heater = ControlModule(CmType.DO, Tag("HT_01"), hostile)
    val valve  = CM_V2S(Tag("XV_01_cmd"), Tag("XV_01_fb"), hostile)
    val em     = EquipmentModule("EM_01", hostile, controlModules = Vector(heater, valve),
      states = Vector(State("idle", Vector.empty)))
    val fill   = Phase("fill", Map.empty, Vector.empty, Vector(Parameter("Target", hostile, 0, 100)))
    SigmaProject(cells = Vector(ProcessCell("TestCell", hostile, Vector(
      ProcessUnit("U_01", hostile, ConditionCatalog(Map.empty), Vector(em),
        Phases(PhaseModelKind.StateMachine, Vector(fill)))))))

  /** A `CM_AC` whose input, CV and output aliases are the user's text, and an input reading a module
    * no unit has, named the same way (F_0012). */
  val acProject: SigmaProject =
    val ac = AcConfig(AcId(java.util.UUID.fromString("0b6f1d2e-3c4a-4e5f-8a9b-1c2d3e4f5a6b")), kind = "house-kind", aca = "edge-1",
      inputs  = Vector(AcInput(hostile, CmRef(Tag("LT_01"))), AcInput("gone", CmRef(Tag(hostile)))),
      cvs     = Vector(AcCv(hostile, "%", Map(hostile -> 1.0))),
      outputs = Vector(AcOutput(hostile, CmRef(Tag("SC_01")))))
    val em = EquipmentModule("EM_01", "skid", controlModules = Vector(
      PrimitiveCM(CmType.AI, Tag("LT_01"), "level"), PrimitiveCM(CmType.AO, Tag("SC_01"), "speed"),
      PrimitiveCM(CmType.AC, Tag("AC_01"), "control", ac = Some(ac))), states = Vector(State("idle", Vector.empty)))
    SigmaProject(cells = Vector(ProcessCell("AcCell", "", Vector(
      ProcessUnit("U_01", "", ConditionCatalog(Map.empty), Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty))))),
      acas = Vector(AcaInstance("edge-1")))

  def files(gen: Generator, of: SigmaProject = project): Vector[GeneratedFile] =
    Generator.source(gen, of).fold(errs => fail(errs.mkString("; ")), gen.generate)

  /** `st` with its comments and string literals blanked: what a compiler reads as code. */
  def code(st: String): String =
    val sb = StringBuilder()
    var i  = 0
    while i < st.length do
      if st.startsWith("(*", i) then
        val e = st.indexOf("*)", i + 2)
        i = if e < 0 then st.length else e + 2
        sb += ' '
      else if st.startsWith("//", i) then
        val e = st.indexOf('\n', i)
        i = if e < 0 then st.length else e
      else if st.charAt(i) == '\'' then
        var j = i + 1
        while j < st.length && st.charAt(j) != '\'' do j += (if st.charAt(j) == '$' then 2 else 1)
        i = j + 1
        sb += ' '
      else
        sb += st.charAt(i)
        i += 1
    sb.toString

  def neverCode(gen: Generator, ext: String, of: SigmaProject = project): Unit =
    val texts = files(gen, of).filter(_.path.endsWith(ext))
    texts should not be empty
    texts.foreach { f =>
      withClue(s"${f.path}: ")(code(f.content) should not include Payload)
    }
    texts.exists(_.content.contains(Payload)) shouldBe true   // still there, as a comment
