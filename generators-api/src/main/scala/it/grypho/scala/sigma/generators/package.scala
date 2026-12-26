package it.grypho.scala.sigma

/** Everything SIGMA derives from a project as files, and the one path back.
  *
  * A backend is a pure [[it.grypho.scala.sigma.generators.Generator Generator]]: a project and
  * its [[it.grypho.scala.sigma.generators.GenerateOptions GenerateOptions]] in, a list of
  * [[it.grypho.scala.sigma.generators.GeneratedFile GeneratedFile]]s out; the caller decides where
  * they are written.
  *
  *  - **PLC code**: `StGenerator` (IEC 61131-3 Structured Text) and any vendor dialect a
  *    platform installs, with the interface blocks each lays out through `InterfaceLayout` and
  *    the shared spellings in `TagReads`, `CmTemplates` and `CmWiring`.
  *  - **SCADA**: the OPC tag list and the shared SCADA code, all addressing the controllers'
  *    SCADA blocks through [[it.grypho.scala.sigma.core.behavior.ScadaAddresses ScadaAddresses]].
  *  - **Documents and models**: the Markdown specification, the Scala DSL export.
  *  - **Back**: the reverse generators, which read generated code into a project and preview
  *    before they apply, and the P&ID importer.
  *
  * `GuardedOutput` refuses to overwrite a file edited since the last run. The published guide is
  * the page *Code generation*.
  */
package object generators
