package it.grypho.scala.sigma.cli

/** What one command's line may hold: the flags that take a value, those that do not, and how many
  * other arguments (F_0032). */
private[cli] final case class CommandLine(values: Set[String], switches: Set[String], arguments: Int)

/** The options of every command, and the values they parse the same way (SIGMA F_0151).
  *
  * One rule for a whole number and one for a port, so a value that is not one is a usage error in
  * every command. `ui` used to read `--port 9O00` as no port and serve on 8080 without a word,
  * while `smoke-check` refused it (SIGMA F_0135).
  */
private[cli] object CliArgs:

  /** What each command accepts, beside `--help`. The one list of flags: [[problem]] refuses the rest,
    * and [[ProjectArg.ValueFlags]] is read from it. */
  val Commands: Map[String, CommandLine] =
    // What every command that opens a project takes (M34.9).
    val from   = "--from"
    val create = "--create"
    Map(
      "new"         -> CommandLine(Set("--at"), Set.empty, 1),
      "generate"    -> CommandLine(Set("--platform", "--out", "--cm-layout", from), Set("--force", create), 1),
      "validate"    -> CommandLine(Set(from), Set(create), 1),
      "simulate"    -> CommandLine(Set("--scenario", from), Set(create), 1),
      "reverse"     -> CommandLine(Set("--cell", "--out", from), Set("--dry-run", create), Int.MaxValue),
      "import-pid"  -> CommandLine(Set("--cell", "--out"), Set("--force"), 1),
      "smoke-check" -> CommandLine(Set("--host", "--port", "--protocol", "--register"), Set.empty, 0),
      "ui"          -> CommandLine(Set("--port", "--host", "--opc-host", "--root", "--token", from),
                                   Set("--insecure", create), 1))

  /** The flags that also take their value joined with `=` (SIGMA F_0133). */
  private val Joined: Set[String] = Set("--token")

  /** Why `args` cannot be given to `command`, if they cannot (F_0032): a flag it does not have, a
    * flag without its value, or an argument too many. Each used to be skipped, so
    * `smoke-check --protcol modbus` checked OPC UA and `generate p --platform` generated `st`.
    * `None` for a command that is not one, and beside `--help`, which only prints. */
  def problem(command: String, args: Array[String]): Option[String] =
    def check(line: CommandLine, i: Int, arguments: Int): Option[String] =
      if i >= args.length then None
      else
        val arg  = args(i)
        // Without the value, which may be a token.
        val flag = arg.takeWhile(_ != '=')
        if !arg.startsWith("-") then
          if arguments < line.arguments then check(line, i + 1, arguments + 1)
          else Some(s"unexpected argument '$arg'")
        else if line.values(arg) then
          if i + 1 >= args.length || args(i + 1).startsWith("--") then Some(s"$arg needs a value")
          else check(line, i + 2, arguments)
        else if line.switches(arg) || (flag != arg && line.values(flag) && Joined(flag)) then
          check(line, i + 1, arguments)
        else if line.values(flag) then Some(s"$flag takes its value after a space: $flag <value>")
        else Some(s"unknown option $flag")
    if args.contains("--help") || args.contains("-h") then None
    else Commands.get(command).flatMap(check(_, 0, 0))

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
