package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.generators.Platforms

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

/** The `sigma generate` command's specs — the minimal project, the temporary folder it is written
  * to, and the installed platforms by name. Shared by `GenerateSpec` and the other backends' specs
  * (SIGMA F_0161 step 7c). */
object GenerateFixture:

  // Minimal SIGMA project JSON — one cell, one unit, one EM, one phase
  val minimalProjectJson =
    """|{
       |  "sigmaFormatVersion": 1,
       |  "sigmaVersion": "test",
       |  "cells": [{
       |    "name": "test_cell",
       |    "role": "test",
       |    "units": [{
       |      "id": "TK-01",
       |      "role": "tank",
       |      "conditions": {"byName": {}},
       |      "equipmentModules": [{
       |        "id": "EM-01",
       |        "role": "heater",
       |        "parameters": [],
       |        "controlModules": [
       |          {"cmType":"AI","tag":"TT-01","description":"temperature","interlock":{"name":"__always_true__"}}
       |        ],
       |        "states": [
       |          {"name":"heating","commands":[{"target":{"tag":"TT-01"},"action":"start","value":null,"guards":[]}]},
       |          {"name":"off",    "commands":[{"target":{"tag":"TT-01"},"action":"stop", "value":null,"guards":[]}]}
       |        ]
       |      }],
       |      "phases": {
       |        "kind": "StateMachine",
       |        "phases": [{
       |          "name": "heat-up",
       |          "execute":    [{"device":{"id":"EM-01"},"status":{"name":"heating"}}],
       |          "aborting":   [{"device":{"id":"EM-01"},"status":{"name":"off"}}],
       |          "resetting": [], "starting": [], "completing": [], "holding": [], "held": []
       |        }]
       |      }
       |    }]
       |  }],
       |  "platform": null,
       |  "binding": null
       |}""".stripMargin

  /** Creates a temp dir, writes the project file, calls body(dir, projFile), then cleans up. */
  def withTempSetup(body: (Path, Path) => Unit): Unit =
    val dir      = Files.createTempDirectory("sigma-gen-test")
    val projFile = dir.resolve("project.sigma")
    Files.writeString(projFile, minimalProjectJson, StandardCharsets.UTF_8)
    try body(dir, projFile)
    finally deleteRecursive(dir)

  def deleteRecursive(p: Path): Unit =
    if Files.isDirectory(p) then Files.list(p).forEach(deleteRecursive)
    Files.deleteIfExists(p)

  def generatorOf(name: String) = Platforms.installed.named(name).map(_.generator)
