package it.grypho.scala.sigma.hmifrontend

import com.raquo.laminar.api.L.*
import org.scalajs.dom
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Proves the jsdom toolchain works at all (SIGMA §2.13b.1).
  *
  * Deliberately trivial and deliberately kept: every other test in this module
  * assumes a DOM exists and that a Laminar element can be mounted into it. When
  * the frontend suite fails wholesale, this spec answers "is it the toolchain or
  * the code?" in one line, without reading any view.
  */
class JsdomSpikeSpec extends AnyFunSpec with Matchers:

  describe("jsdom environment"):

    it("provides a document"):
      dom.document should not be null
      dom.document.body should not be null

    it("mounts a Laminar element and renders its text"):
      val container = dom.document.createElement("div")
      dom.document.body.appendChild(container)
      val root = render(container, div(cls := "spike", "hi"))
      try container.textContent shouldBe "hi"
      finally
        root.unmount()
        dom.document.body.removeChild(container)
