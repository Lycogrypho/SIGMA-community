package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.{ControllerLayout, IoMap, PlcBrand, ProcessCell}
import it.grypho.scala.sigma.persistence.SigmaProject

/** What each backend emits: one artefact per controller, each controller laid out as the
  * cell its code is for (SIGMA F_0048; SIGMA DesignNotes §5.51). A project that declares no controller
  * has one per cell, unchanged, so every backend's output is what it was.
  *
  * The one place a backend learns which controllers are its own, so the three PLC dialects
  * and the exports cannot disagree about the layout. */
private[generators] object ControllerTargets:

  /** The controllers a PLC backend of `brand` emits: every controller, except one whose own
    * PLC is another platform — a mixed-vendor plant generates each PLC in its own dialect.
    * A controller without a PLC of its own follows `generate --platform`, as before. */
  def plc(project: SigmaProject, brand: PlcBrand): Vector[ProcessCell] =
    ControllerLayout.controllerCells(project.cells).filter { c =>
      project.controllers.find(_.name == c.name).flatMap(_.plc)
        .flatMap(p => PlcBrand.parse(p.brand)).forall(_ == brand)
    }

  /** Every controller — for the exports that address the PLCs rather than program them. */
  def all(project: SigmaProject): Vector[ProcessCell] = ControllerLayout.controllerCells(project.cells)

  /** The controller `cell`, one of [[plc]]'s or [[all]]'s, is laid out for: the one a cell
    * names, else the cell itself (SIGMA F_0191). */
  def controllerOf(cell: ProcessCell): String = cell.controller.getOrElse(cell.name)

  /** The I/O addresses of `cell`'s controller (SIGMA F_0143): only its own, never another's;
    * `None` when the project has no I/O map or none for that controller (SIGMA F_0191). */
  def ioMapOf(project: SigmaProject, cell: ProcessCell): Option[IoMap] =
    project.ioMap.flatMap(_.of(controllerOf(cell)))
