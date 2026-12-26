package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmicore.*

/** A `CM_AC`'s configuration between the model and the wire (SIGMA F_0095): roles by the names the
  * contract spells, ranges as `lo`/`hi`, a parameter as a number or a text. What the gate checks
  * (aliases, wiring, ranges, the ACA) is the gate's; this refuses only what the model cannot
  * hold. */
object AcCodec:

  def node(a: AcConfig): AcConfigNode =
    AcConfigNode(
      identity    = a.identity.toString,
      kind        = a.kind,
      aca         = a.aca,
      kindVersion = a.kindVersion,
      ts          = a.ts,
      inputs      = a.inputs.map(i => AcInputNode(i.alias, i.source.tag.value, i.unit, i.role.wire, range(i.range))),
      cvs         = a.cvs.map(c => AcCvNode(c.alias, c.unit, c.terms, c.role.wire, range(c.range), c.learnLower, c.learnUpper)),
      outputs     = a.outputs.map(o =>
        AcOutputNode(o.alias, o.target.tag.value, o.unit, range(o.range), o.rate, range(o.learnBand), o.deadBand)),
      parameters  = a.parameters.toVector.sortBy(_._1).map {
        case (n, AcValue.Num(v))  => AcParamNode(n, number = Some(v))
        case (n, AcValue.Text(t)) => AcParamNode(n, text = Some(t))
      },
      hypothesis  = a.hypothesis
    )

  /** `n` as the model holds it. Its identity is a placeholder the mutation replaces: a new
    * controller's is made by the server, an edited one's kept. */
  def model(n: AcConfigNode): Either[String, AcConfig] =
    for
      inputs <- traverse(n.inputs) { i =>
        AcInputRole.fromWire(i.role).toRight(s"input '${i.alias}': unknown role '${i.role}'")
          .map(r => AcInput(i.alias.trim, CmRef(Tag(i.source.trim)), i.unit, r, range(i.range)))
      }
      cvs <- traverse(n.cvs) { c =>
        AcCvRole.fromWire(c.role).toRight(s"CV '${c.alias}': unknown role '${c.role}'")
          .map(r => AcCv(c.alias.trim, c.unit, c.terms, r, range(c.range), c.learnLower, c.learnUpper))
      }
      params <- traverse(n.parameters) { p =>
        val name = p.name.trim
        if name.isEmpty then Left("a parameter needs a name")
        else (p.number, p.text) match
          case (Some(v), None) => Right(name -> AcValue.Num(v))
          case (None, Some(t)) => Right(name -> AcValue.Text(t))
          case _               => Left(s"parameter '$name': a number or a text, exactly one")
      }
      _ <- params.map(_._1).diff(params.map(_._1).distinct).headOption
             .map(x => s"parameter '$x' is given twice").toLeft(())
    yield AcConfig(
      identity    = AcId.parse(n.identity).getOrElse(AcId.random()),
      kind        = n.kind.trim,
      aca         = n.aca.trim,
      kindVersion = n.kindVersion,
      ts          = n.ts,
      inputs      = inputs,
      cvs         = cvs,
      outputs     = n.outputs.map(o => AcOutput(o.alias.trim, CmRef(Tag(o.target.trim)), o.unit, range(o.range),
                      o.rate, range(o.learnBand), o.deadBand)),
      parameters  = params.toMap,
      // SIGMA F_0158 - a blank field is no hypothesis; the gate judges the name.
      hypothesis  = n.hypothesis.map(_.trim).filter(_.nonEmpty)
    )

  private def range(r: AcRange): AcRangeNode = AcRangeNode(r.lo, r.hi)
  private def range(r: AcRangeNode): AcRange = AcRange(r.lo, r.hi)

  private def traverse[A, B](as: Vector[A])(f: A => Either[String, B]): Either[String, Vector[B]] =
    as.foldLeft(Right(Vector.empty): Either[String, Vector[B]])((acc, a) => acc.flatMap(bs => f(a).map(bs :+ _)))
