package it.grypho.scala.sigma.guards

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Every relative link and asset of the documentation resolves, **letter case included**
  * (METHODOLOGY §13.3, SIGMA D_0040).
  *
  * mdoc only *warns* about a link it cannot resolve and still exits 0, and it does not look
  * at an `<img>`, an `<object>` or `_config.yml` at all. Windows and macOS then forgive a
  * case mismatch that the Linux runner publishing the site does not, so a page can be
  * correct on every machine that builds it and broken on the one that ships it.
  *
  * Scanned: every `.md` under `docs/src` (markdown links and images, and the `src`, `href`
  * and `data` attributes of inline HTML), the site paths `_config.yml` gives `logo:` and
  * `image:`, the `[[page.html]]` links of `docs/structure.puml` — the diagram is rendered
  * into `docs/src`, and a page `x.html` is published from `x.md` — and the repository's
  * `README.md`. A target in `docs/src` must stay inside it: the site has nothing above it.
  * Another site of [[Sites]] is checked the same way when named (SIGMA F_0165), each link kept
  * inside that site.
  * Not checked: absolute URLs, `#anchor`-only links, and anything in a code span or a
  * fenced block, which is text, not a link.
  */
object DocLinks:

  /** One link that does not resolve: where it is, what it says, and why it fails. */
  final case class Broken(file: String, line: Int, target: String, why: String):
    override def toString: String = s"$file:$line: $target — $why"

  private val MdLink    = """!?\[[^\]]*\]\(\s*<?([^)\s>]+)>?(?:\s+"[^"]*")?\s*\)""".r
  private val HtmlAttr  = """(?:src|href|data)\s*=\s*"([^"]+)"""".r
  private val PumlLink  = """\[\[([^\]\s{]+)""".r
  private val ConfigUrl = """^\s*(?:logo|image):\s*"?(/[^"\s]+)"?\s*$""".r
  private val CodeSpan  = """`[^`]*`""".r
  private val Fence     = """^ {0,3}(```|~~~).*""".r
  private val Scheme    = """^[A-Za-z][A-Za-z0-9+.-]*:.*""".r

  /** The link targets of a markdown document with their 1-based line numbers, outside
    * fenced blocks and code spans. */
  def targets(markdown: String): Vector[(Int, String)] =
    markdown.linesIterator.zipWithIndex.foldLeft((false, Vector.empty[(Int, String)])) {
      case ((inFence, acc), (line, i)) =>
        if Fence.matches(line) then (!inFence, acc)
        else if inFence then (inFence, acc)
        else
          val text  = CodeSpan.replaceAllIn(line, "")
          val found = (MdLink.findAllMatchIn(text) ++ HtmlAttr.findAllMatchIn(text)).map(_.group(1))
          (inFence, acc ++ found.map(i + 1 -> _))
    }._2

  /** The part of `target` that names a file, or `None` when there is nothing local to check:
    * an absolute URL, a protocol-relative one, an anchor in the same page. */
  def localPath(target: String): Option[String] =
    if Scheme.matches(target) || target.startsWith("//") || target.startsWith("#") then None
    else Some(target.takeWhile(c => c != '#' && c != '?')).filter(_.nonEmpty)

  /** Whether `local` can name a file in every checkout. Windows refuses these characters and Linux
    * accepts them, so the platform's own parser would give the guard a different answer on each. */
  def isPath(local: String): Boolean =
    !local.exists(c => c < ' ' || "<>:\"|?*".contains(c))

  /** Whether `rel`, resolved from `base`, exists with exactly that letter case, segment by
    * segment. `Files.exists` alone answers yes on a case-insensitive filesystem. */
  def existsExactly(base: Path, rel: Path): Boolean =
    val names = (0 until rel.getNameCount).map(rel.getName(_).toString).filter(_.nonEmpty)
    Files.exists(base.resolve(rel)) && names.indices.forall { i =>
      val parent = names.take(i).foldLeft(base)(_.resolve(_))
      Using.resource(Files.list(parent))(_.iterator.asScala.exists(_.getFileName.toString == names(i)))
    }

  /** The broken links among `found` (line, target), read from `file`, resolved against
    * `from`, which must keep them inside `within`. A path starting with `/` is site-absolute,
    * resolved from `within`. `html` maps a published `x.html` back to its source `x.md`. */
  def broken(file: Path, found: Vector[(Int, String)], from: Path, within: Path, repo: Path,
             html: Boolean = false): Vector[Broken] =
    val shown = repo.relativize(file).toString.replace('\\', '/')
    found.flatMap { (line, target) =>
      localPath(target).flatMap { local =>
        val path     = if html && local.endsWith(".html") then local.stripSuffix(".html") + ".md" else local
        // A target that is no path — `((https://…` from a doubled bracket — is a broken link to
        // report, not a reason for the guard to stop. `Try` covers what else a platform refuses.
        Option.when(isPath(path))(path).flatMap(p => scala.util.Try(
          if p.startsWith("/") then within.resolve(p.drop(1)).normalize
          else from.resolve(p).normalize
        ).toOption) match
          case None => Some(Broken(shown, line, target, "not a path"))
          case Some(resolved) => verdict(shown, line, target, resolved, within, repo)
      }
    }

  private def verdict(shown: String, line: Int, target: String, resolved: Path, within: Path,
                      repo: Path): Option[Broken] =
    if !resolved.startsWith(within) then Some(Broken(shown, line, target, "leaves the site"))
    else if !existsExactly(repo, repo.relativize(resolved)) then
      val why = if Files.exists(resolved) then "differs in letter case from the file" else "no such file"
      Some(Broken(shown, line, target, why))
    else None

  /** The sources of each site (SIGMA F_0165): the published one, and any built locally beside it. */
  val Sites: Map[String, String] = Map(
    "open" -> "docs/src",
  )

  /** The broken links of the pages under `site`, each kept inside it. */
  def scanPages(repo: Path, site: Path): Vector[Broken] =
    val pages = Using.resource(Files.walk(site))(_.iterator.asScala
      .filter(p => Files.isRegularFile(p) && p.toString.endsWith(".md")).toVector.sorted)
    pages.flatMap(p => broken(p, targets(Files.readString(p)), p.getParent, site, repo))

  /** Every broken link of the open documentation under `repo`. */
  def scan(repo: Path): Vector[Broken] =
    val site = repo.resolve("docs").resolve("src").normalize
    val pageLinks = scanPages(repo, site)

    val config = site.resolve("_config.yml")
    val configLinks =
      if !Files.isRegularFile(config) then Vector.empty
      else
        val found = Files.readString(config).linesIterator.zipWithIndex.collect {
          case (ConfigUrl(url), i) => (i + 1, url)
        }.toVector
        broken(config, found, site, site, repo)

    val puml = repo.resolve("docs").resolve("structure.puml")
    val pumlLinks =
      if !Files.isRegularFile(puml) then Vector.empty
      else
        val found = Files.readString(puml).linesIterator.zipWithIndex.flatMap { (line, i) =>
          PumlLink.findAllMatchIn(line).map(m => (i + 1, m.group(1)))
        }.toVector
        broken(puml, found, site, site, repo, html = true)

    val readme = repo.resolve("README.md")
    val readmeLinks =
      if !Files.isRegularFile(readme) then Vector.empty
      else broken(readme, targets(Files.readString(readme)), repo, repo, repo)

    pageLinks ++ configLinks ++ pumlLinks ++ readmeLinks

  /** `Right` with the success line, or `Left` with the report, for the site `side` names
    * (`open`: its pages, `_config.yml`, the diagram and the README; `pro`: its pages, each link
    * kept inside the pro site, since the open one is reached by absolute URL). No page at all
    * is a failure: a guard that found nothing to read must not say the links are sound. */
  def check(repo: Path, side: String = "open"): Either[String, String] =
    val name = if side == "open" then "checkDocLinks" else "checkDocLinksPro"
    Sites.get(side) match
      case None => Left(s"$name: no site '$side' (expected one of ${Sites.keys.toVector.sorted.mkString(", ")})")
      case Some(dir) =>
        val root = repo.toAbsolutePath.normalize
        val site = root.resolve(dir).normalize
        if !Files.isDirectory(site) then Left(s"$name: no $site — run from the repository root")
        else
          val found = if side == "open" then scan(root) else scanPages(root, site)
          val pages = Using.resource(Files.walk(site))(_.iterator.asScala.count(_.toString.endsWith(".md")))
          val what  = if side == "open" then s"$pages page(s), the diagram and the README" else s"the pro site's $pages page(s)"
          if pages == 0 then Left(s"$name: no pages under $site")
          else if found.nonEmpty then
            Left(s"$name: ${found.size} broken link(s) (METHODOLOGY §13.3):\n  " + found.mkString("\n  "))
          else Right(s"$name: every relative link and asset of $what resolves")
