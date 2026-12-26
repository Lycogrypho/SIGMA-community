package it.grypho.scala.sigma.signals

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import scala.collection.mutable

class ValueSourceSpec extends AnyFunSpec with Matchers:

  /** A source that knows `known` and refuses to write `refused`. */
  private final class Stub(refused: Set[Tag]) extends ValueSource:
    val values = mutable.Map[Tag, SignalValue](Tag("A") -> RealSignal(1f), Tag("B") -> BoolSignal(true))
    def read(tag: Tag): Option[SignalValue] = values.get(tag)
    def write(tag: Tag, value: SignalValue): Unit =
      if refused(tag) then throw IllegalStateException(s"${tag.value} is read-only")
      values(tag) = value
    def subscribe(tag: Tag, listener: SignalValue => Unit): Subscription = () => ()

  describe("ValueSource.readAll, by default"):

    it("reads every tag the source has and leaves the others out"):
      Stub(Set.empty).readAll(Vector(Tag("A"), Tag("X"), Tag("B"))) shouldBe
        Map(Tag("A") -> RealSignal(1f), Tag("B") -> BoolSignal(true))

    it("answers an empty map for an empty set"):
      Stub(Set.empty).readAll(Vector.empty) shouldBe empty

  describe("ValueSource.writeAll, by default"):

    it("writes each tag and answers Good per tag"):
      val s = Stub(Set.empty)
      s.writeAll(Vector(Tag("A") -> RealSignal(2f), Tag("C") -> TextSignal("x"))) shouldBe
        Map(Tag("A") -> WriteResult.Good, Tag("C") -> WriteResult.Good)
      s.values(Tag("C")) shouldBe TextSignal("x")

    it("answers Bad with the reason for a write that throws, and still writes the rest"):
      val s = Stub(Set(Tag("B")))
      s.writeAll(Vector(Tag("B") -> BoolSignal(false), Tag("A") -> RealSignal(5f))) shouldBe
        Map(Tag("B") -> WriteResult.Bad("B is read-only"), Tag("A") -> WriteResult.Good)
      s.values(Tag("A")) shouldBe RealSignal(5f)

  describe("the wire facts (SIGMA F_0093)"):

    it("keep Tag's spelling"):
      Tag("LT-01").value shouldBe "LT-01"
      WordOrder.values.toVector shouldBe Vector(WordOrder.HighFirst, WordOrder.LowFirst)
