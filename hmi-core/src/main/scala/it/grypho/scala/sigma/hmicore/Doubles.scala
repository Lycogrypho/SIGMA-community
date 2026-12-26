package it.grypho.scala.sigma.hmicore

/** The one way a `Double` becomes text in the HMI's shared code and the browser (SIGMA F_0089).
  *
  * `Double.toString` differs by platform (METHODOLOGY §12.4): the JVM writes `1.0` and
  * `1.0E-5`, Scala.js writes `1` and `0.00001`. A view that interpolates a `Double` therefore
  * shows one spelling in the browser and another in a JVM test, and a form default re-posted from
  * it travels in either. This renderer gives the same text on both:
  *
  *  - a whole number below `1e15` in magnitude has no decimal point (`1`, `-40`, `0` for `-0.0`);
  *  - any other finite value is its shortest round-trip digits, read back through
  *    `java.math.BigDecimal` with trailing zeros stripped, so the two platforms' spellings of the
  *    same digits collapse to one (`0.25`, `0.0000123`, `1.5E+20`);
  *  - `NaN`, `Infinity` and `-Infinity` as both platforms already write them.
  *
  * Live values that are rounded for display keep their own formatter (`fmtLive` in the frontend),
  * which `f"%.2f"` makes deterministic already.
  */
object Doubles:

  /** Below this magnitude every whole `Double` is exact as a `Long` and short enough to read. */
  private val WholeLimit = 1e15

  def render(d: Double): String =
    if d.isNaN || d.isInfinite then d.toString
    else if d == math.rint(d) && math.abs(d) < WholeLimit then d.toLong.toString
    else java.math.BigDecimal(d.toString).stripTrailingZeros.toString
