package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.runtime.{AssertionResult, ScenarioResult}

/** Between `core.Scenario` and its wire form (M38.6).
  *
  * A mirror rather than a shared type because `core` is JVM-only and these
  * cross to the browser — the same seam `hmi-core` exists for. Both directions
  * live here so the pair cannot drift apart in separate files.
  */
object ScenarioCodec:

  def of(s: Scenario): ScenarioDto =
    ScenarioDto(
      name = s.name, cell = s.cell, starts = s.starts.map(st => ScenarioStartDto(st.unit, st.phase)),
      ticks = s.ticks,
      injections   = s.injections.map(i => ScenarioInjectionDto(i.tick, i.tag.value, i.value)),
      expectations = s.expectations.map(e => ScenarioExpectationDto(e.tick, e.outerState, e.subStatus, e.unit))
    )

  def toModel(d: ScenarioDto): Scenario =
    Scenario(
      name = d.name, cell = d.cell, starts = d.starts.map(st => ScenarioStart(st.unit, st.phase)),
      ticks = d.ticks,
      injections   = d.injections.map(i => ScenarioInjection(i.tick, Tag(i.tag), i.value)),
      expectations = d.expectations.map(e => ScenarioExpectation(e.tick, e.outerState, e.subStatus, e.unit))
    )

  def resultOf(r: ScenarioResult): ScenarioResultDto =
    ScenarioResultDto(
      name    = r.name,
      passed  = r.passed,
      results = r.results.map(a => AssertionResultDto(a.tick, a.expected, a.actual, a.passed)),
      error   = r.error
    )
