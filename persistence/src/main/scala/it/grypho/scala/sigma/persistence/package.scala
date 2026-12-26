package it.grypho.scala.sigma

/** The project envelope, and how a project is stored and read back.
  *
  *  - [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]] wraps the model's cells with
  *    what a whole plant needs: the class catalog, the platform configuration, controllers,
  *    interfaces and devices, unit modes, the I/O map and scenarios — and the validation that
  *    needs all of them at once.
  *  - [[it.grypho.scala.sigma.persistence.Codecs Codecs]] (JSON, the project file) and
  *    [[it.grypho.scala.sigma.persistence.XmlCodecs XmlCodecs]] (XML, an export) encode it; a
  *    file that does not decode is a typed error, never a partial project.
  *  - [[it.grypho.scala.sigma.persistence.Migration Migration]] takes a file of any earlier format
  *    version to the current one, one step per adjacent pair.
  *  - [[it.grypho.scala.sigma.persistence.ProjectFolder ProjectFolder]] is the project on disk: the
  *    model file named after its folder, the P&ID layout
  *    ([[it.grypho.scala.sigma.persistence.LayoutSidecar LayoutSidecar]]), the assets, and the
  *    exports with the [[it.grypho.scala.sigma.persistence.GenerationManifest GenerationManifest]]
  *    that keeps a regeneration from overwriting a file edited since.
  *  - [[it.grypho.scala.sigma.persistence.LibraryStore LibraryStore]] is the user's library of
  *    reusable classes, outside any project.
  *
  * Depends on `core`, uPickle and scala-xml. The DSL re-exports `SigmaProject`, so authoring a
  * project needs one import. The published guide is the page *Persistence and formats*.
  */
package object persistence
