package it.grypho.scala.sigma.testkit

import java.nio.file.{Files, Path}

/** Links between folders, for the specs that check a link is followed before a path is trusted. */
object Links:

  /** `link` made to lead to the folder `to`: a junction on Windows, where a symbolic link needs a
    * privilege, a symbolic link elsewhere. */
  def folder(link: Path, to: Path): Unit =
    if System.getProperty("os.name").startsWith("Windows") then
      val p    = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString, to.toString).redirectErrorStream(true).start()
      val said = new String(p.getInputStream.readAllBytes())
      if p.waitFor() != 0 then throw IllegalStateException(s"no junction $link: $said")
    else Files.createSymbolicLink(link, to)
