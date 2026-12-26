package it.grypho.scala.sigma.cli

/** The option values every command parses the same way (SIGMA F_0151).
  *
  * One rule for a whole number and one for a port, so a value that is not one is a usage error in
  * every command. `ui` used to read `--port 9O00` as no port and serve on 8080 without a word,
  * while `smoke-check` refused it (SIGMA F_0135).
  */
private[cli] object CliArgs:

  /** The highest TCP port. */
  val MaxPort: Int = 65535

  /** `v` as a whole number from 0 to `max`, or the usage message naming `flag`. */
  def wholeNumber(flag: String, v: String, max: Int): Either[String, Int] =
    v.toIntOption.filter(n => n >= 0 && n <= max).toRight(s"$flag takes a whole number from 0 to $max, not '$v'")

  /** The port given as `flag <n>`: `Right(None)` without the flag, and a refusal for a missing
    * value, another flag in its place, or anything that is not 0-65535. */
  def port(args: Array[String], flag: String = "--port"): Either[String, Option[Int]] =
    args.indexOf(flag) match
      case -1 => Right(None)
      case i if i + 1 >= args.length || args(i + 1).startsWith("--") =>
        Left(s"$flag needs a port number from 0 to $MaxPort")
      case i => wholeNumber(flag, args(i + 1), MaxPort).map(Some(_))
