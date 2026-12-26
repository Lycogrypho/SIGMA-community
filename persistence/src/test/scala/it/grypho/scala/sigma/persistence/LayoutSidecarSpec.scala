package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

class LayoutSidecarSpec extends AnyFunSpec with Matchers:

  describe("LayoutSidecar codec"):

    it("encodes and decodes an empty sidecar"):
      val layout = LayoutSidecar.empty
      LayoutSidecar.decode(LayoutSidecar.encode(layout)) shouldBe Right(layout)

    it("encodes and decodes a sidecar with one overlay"):
      val overlay = OverlayObject("id-1", "Plant", "U-01", "EM-01", 0.25, 0.75)
      val layout  = LayoutSidecar(Vector(overlay))
      LayoutSidecar.decode(LayoutSidecar.encode(layout)) shouldBe Right(layout)

    it("round-trips fractional coordinates exactly"):
      val overlay = OverlayObject("id-2", "Reactor", "U-02", "EM-03", 0.123456789, 0.987654321)
      val layout  = LayoutSidecar(Vector(overlay))
      LayoutSidecar.decode(LayoutSidecar.encode(layout)) shouldBe Right(layout)

    it("round-trips multiple overlays preserving order"):
      val overlays = Vector(
        OverlayObject("a", "C", "U-01", "EM-01", 0.1, 0.2),
        OverlayObject("b", "C", "U-01", "EM-02", 0.5, 0.5),
        OverlayObject("c", "C", "U-01", "EM-03", 0.9, 0.8)
      )
      val layout = LayoutSidecar(overlays)
      LayoutSidecar.decode(LayoutSidecar.encode(layout)) shouldBe Right(layout)

    it("returns Left on malformed JSON"):
      LayoutSidecar.decode("{ not json !!!") shouldBe a[Left[?, ?]]

    it("LayoutSidecar.empty has an empty overlay vector"):
      LayoutSidecar.empty.overlays shouldBe Vector.empty

    it("encoded JSON contains the overlay id field"):
      val layout = LayoutSidecar(Vector(OverlayObject("my-uuid", "C", "U-01", "EM-01", 0.0, 0.0)))
      LayoutSidecar.encode(layout) should include("my-uuid")

    it("encoded JSON contains the emId field"):
      val layout = LayoutSidecar(Vector(OverlayObject("id", "C", "U-01", "VALVE-07", 0.0, 0.0)))
      LayoutSidecar.encode(layout) should include("VALVE-07")
