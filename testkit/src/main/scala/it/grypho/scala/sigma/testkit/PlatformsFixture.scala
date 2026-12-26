package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.generators.*

import java.net.URLClassLoader
import java.nio.file.{Files, Path}

/** SIGMA F_0125 — what `PlatformsSpec` and the other backends' specs share: the installed registry and a class
  * loader with one more services file (SIGMA F_0161 step 7b). */
object PlatformsFixture:

  val installed = Platforms.installed

  /** A class loader that sees SIGMA's class path and one more services file listing `providers`. */
  def withServices(providers: String*)(body: ClassLoader => Unit): Unit =
    val dir  = Files.createTempDirectory("sigma-platforms")
    val file = dir.resolve("META-INF/services/it.grypho.scala.sigma.generators.Platform")
    Files.createDirectories(file.getParent)
    Files.writeString(file, providers.mkString(System.lineSeparator))
    val loader = URLClassLoader(Array(dir.toUri.toURL), getClass.getClassLoader)
    try body(loader)
    finally
      loader.close()
      Files.walk(dir).sorted(java.util.Comparator.reverseOrder[Path]()).forEach(Files.delete)
