package it.grypho.scala.sigma.core.behavior

import scala.util.matching.Regex

/** The PLC families SIGMA knows an address notation for (M36.2).
  *
  * Deliberately *not* the same thing as a generator platform id (`st`, `tia`,
  * `rockwell`, …). Those name **this generation run**; this names **the plant**.
  * An address list is written in one vendor's notation because of the hardware,
  * not because of which backend was invoked — see SIGMA ToDo §5.25, which is also why
  * this is derived from `PlcConfig.brand` rather than from `--platform`.
  */
enum PlcBrand:
  case Iec61131, Siemens, Rockwell

object PlcBrand:

  /** Resolve a free-form `PlcConfig.brand` string to a known family.
    *
    * **`None` is a real answer, not a failure.** `brand` has always been
    * free-form and is used loosely in the wild (`"Siemens TIA"`, `"Rockwell
    * Studio 5000"`, `"Rockwell"`, and at least one bare `"X"` in the fixtures).
    * Turning it into a hard constraint retroactively would invalidate projects
    * that were legal when they were written, so an unrecognised brand simply
    * means "no opinion about addresses" and validation stays silent.
    *
    * Matched on substrings rather than exact names because the strings people
    * actually type carry product names and version numbers.
    */
  def parse(brand: String): Option[PlcBrand] =
    val b = brand.toLowerCase
    if b.contains("siemens") || b.contains("tia") || b.contains("s7") then Some(Siemens)
    else if b.contains("rockwell") || b.contains("allen") || b.contains("studio 5000")
         || b.contains("logix") then Some(Rockwell)
    else if b.contains("codesys") || b.contains("iec") || b.contains("61131") then Some(Iec61131)
    else None

/** Whether an [[IOAddress]] is well-formed for a given [[PlcBrand]] (M36.3).
  *
  * Generators interpolate an address straight into their output, so a malformed
  * one produces malformed ST with no error anywhere — the SIGMA §1.14 shape: a valid
  * model, silence at every stage, and a defect that first appears on a
  * commissioned plant. This is the check that makes it loud.
  *
  * **Each grammar accepts a documented superset rather than guessing.** Vendor
  * notations have corners — Siemens DB addressing alone has several — and an
  * over-strict grammar would reject legitimate addresses, which is worse than
  * useless because the only escape would be editing SIGMA. Where a form is
  * plausible and unambiguous it is accepted; `IoMap.unchecked` covers whatever
  * is left.
  */
sealed trait AddressGrammar:
  def brand: PlcBrand
  /** Human-readable shape, quoted verbatim in the validation error so a
    * rejection says what was expected rather than only that it was wrong. */
  def describe: String

  /** The grammar as a regular expression, for a consumer that cannot call
    * [[isValid]] (M36b.1).
    *
    * The addressing screen grades an address on every keystroke, and it runs in
    * the browser: `core` is JVM-only, so the frontend applies this string with
    * `js.RegExp` instead. Deliberately the *same* regex [[isValid]] matches with
    * — a retyped copy would let the screen and `Validate` disagree, and that
    * disagreement would surface in generated PLC code rather than on screen
    * (SIGMA DesignNotes.md §5.26).
    *
    * Uses only syntax JavaScript accepts: no lookbehind, no possessive
    * quantifiers, no named groups. Unanchored here; both `Regex.matches` and a
    * full-string test on the JS side anchor it.
    */
  def pattern: String

  def isValid(address: IOAddress): Boolean

object AddressGrammar:

  def forBrand(brand: PlcBrand): AddressGrammar = brand match
    case PlcBrand.Iec61131 => Iec
    case PlcBrand.Siemens  => Siemens
    case PlcBrand.Rockwell => Rockwell

  /** Grammar for `brand`, or `None` when the brand is unknown or absent — the
    * single place "no brand means no validation" is decided. */
  def forBrandString(brand: Option[String]): Option[AddressGrammar] =
    brand.flatMap(PlcBrand.parse).map(forBrand)

  private def matches(r: Regex, a: IOAddress): Boolean = r.matches(a.value.trim)

  /** IEC 61131-3 / CODESYS: `%` + area + optional size + dotted numeric path. */
  object Iec extends AddressGrammar:
    val brand    = PlcBrand.Iec61131
    val describe = "%IX0.0, %IW100, %QX1.2, %MD4 — %<area I|Q|M><size X|B|W|D|L?><digits[.digits…]>"
    val pattern  = """%[IQM][XBWDL]?\d+(\.\d+)*"""
    private val re = pattern.r
    def isValid(a: IOAddress): Boolean = matches(re, a)

  /** Siemens: the IEC forms, optionally without the `%`, plus DB addressing. */
  object Siemens extends AddressGrammar:
    val brand    = PlcBrand.Siemens
    val describe = "%I0.0, %IW100, %DB1.DBX0.0, %DB1.DBW2 — the IEC forms (%% optional) or DB notation"
    // The `%` is optional because TIA displays and accepts both, and a list
    // exported from the hardware configurator routinely omits it.
    val pattern  = """%?(?:[IQM][XBWDL]?\d+(?:\.\d+)*|DB\d+\.DB[XBWD]\d+(?:\.\d+)?)"""
    private val re = pattern.r
    def isValid(a: IOAddress): Boolean = matches(re, a)

  /** Rockwell: module-scoped I/O, e.g. `Local:1:I.Data[0]`. */
  object Rockwell extends AddressGrammar:
    val brand    = PlcBrand.Rockwell
    val describe = "Local:1:I.Data[0], Rack1:2:O.Ch0Data — <module>:<slot>:<I|O|C>[.<member>[index]]…"
    val pattern  = """[A-Za-z_][A-Za-z0-9_]*:\d+:[IOC](?:\.[A-Za-z_][A-Za-z0-9_]*(?:\[\d+\])?)*"""
    private val re = pattern.r
    def isValid(a: IOAddress): Boolean = matches(re, a)
