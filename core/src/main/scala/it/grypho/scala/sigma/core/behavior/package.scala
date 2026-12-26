package it.grypho.scala.sigma.core

/** The model itself: every type a SIGMA project is made of, and the rules it must satisfy.
  *
  *  - **The hierarchy** (`model.scala`): `ProcessCell` → `ProcessUnit` → `EquipmentModule` →
  *    control module, with the unit, equipment-module and cell classes of a `ClassCatalog`; a
  *    class holds the structure, an instance its identity and wiring.
  *  - **Behaviour**: phases, their states and the PackML machine (`OuterStateRegistry`,
  *    `UnitMode`, `PackTagRegistry`); conditions (`Condition`, `ConditionExpr`); commands
  *    (`CommandRegistry`).
  *  - **Control modules**: what each type is (`CmType`), its configuration (`CmFieldRegistry`) and
  *    its alarms (`CmFaults`).
  *  - **Controllers**: what runs where (`ControllerLayout`), where every OPC UA node is
  *    (`NodePaths`), the interfaces between controllers (`Interfaces`) and the devices outside the
  *    project (`Devices`), the SCADA blocks (`ScadaBlocks`) and the names a simulation uses
  *    (`RuntimeTags`); the `ValueSource` a simulation or a controller answers through
  *    (`signals.scala`).
  *  - **Validation** (`Validate`): every error at once, before anything is derived.
  *
  * Each of these tables is the one definition of its fact; the generators and the simulation
  * read it and never keep a copy. The published guide is the page *The model*.
  */
package object behavior
