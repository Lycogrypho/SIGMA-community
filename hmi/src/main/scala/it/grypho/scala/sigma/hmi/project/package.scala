package it.grypho.scala.sigma.hmi

/** The project as the browser edits it: the REST API, the wire mapping and the one mutation
  * layer.
  *
  * Every edit, from the browser, the REPL or a test, is a function of
  * [[it.grypho.scala.sigma.hmi.project.ProjectMutations ProjectMutations]] from a project to a new
  * one or a refusal, and passes its validation gate; a structural edit to a class-bound element is
  * routed to its class. [[it.grypho.scala.sigma.hmi.project.ProjectApi ProjectApi]] exposes them
  * over HTTP, `ProjectDto` maps the model to the `hmicore` wire types, and the codecs and CSV
  * importers read what the browser uploads.
  */
package object project
