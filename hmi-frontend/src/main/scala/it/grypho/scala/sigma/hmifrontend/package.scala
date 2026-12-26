package it.grypho.scala.sigma

/** The browser editor: a Laminar application linked into one JavaScript file and embedded in the
  * `hmi` JAR.
  *
  * `App` mounts the page; `AppState` holds the reactive state and `Selection` what is selected;
  * `ProjectService`, `SimulationService` and `MonitoringService` call the server's endpoints. The
  * views, one file each, are in `views`. It sees only `hmicore`'s wire types, never the model.
  */
package object hmifrontend
