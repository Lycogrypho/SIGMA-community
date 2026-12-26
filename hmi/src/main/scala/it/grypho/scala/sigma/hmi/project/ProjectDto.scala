package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.persistence.{ScadaPoints, SigmaProject}

/** Maps a [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]] to the shared [[it.grypho.scala.sigma.hmicore.HierarchyResponse HierarchyResponse]] DTO tree. */
object ProjectDto:

  def toHierarchy(p: SigmaProject): HierarchyResponse =
    val resolvedCells = p.flattenAll.map(_.cells).getOrElse(p.cells)
    val scadaPoints   = ScadaPoints.all(p.flattenAll.getOrElse(p))
    HierarchyResponse(
      cells = p.cells.zip(resolvedCells).map { (origCell, resCell) =>
        CellNode(origCell.name, origCell.role,
          origCell.units.zip(resCell.units).map { (orig, resolved) => toUnit(p, origCell, orig, resolved) },
          controller = origCell.controller
        )
      },
      classes = ClassCatalogNode(
        unitClasses = p.classes.unitClasses.toVector.sortBy(_._1).map { case (name, uc) =>
          val cat = uc.conditions
          UnitClassNode(
            name       = name,
            emSlots    = uc.emSlots.map(s => EmSlotNode(s.slotName, s.emClassName)),
            conditions = cat.orderedEntries.zipWithIndex.map { case ((n, c), i) =>
              toConditionNode(n, i + 1, c, cat)
            },
            phases     = uc.phases.phases.map(toPhase),
            instanceCount = p.cells.flatMap(_.units).count(_.classRef.contains(name)),
            interfaces    = uc.interfaces.map(InterfaceCodec.classInterface)
          )
        },
        emClasses = p.classes.emClasses.toVector.sortBy(_._1).map { case (name, ec) =>
          EmClassNode(
            name           = name,
            defaultRole    = ec.defaultRole,
            parameters     = ec.parameters.map(paramNode(_, None)),
            // `slotTag` stays as authored, `$level` sigil and all: it is what the
            // instance's tag bindings are keyed by, so rendering it stripped would
            // stop the class view matching the binding table beside it.
            controlModules = ec.controlModules.map(cm =>
              CmShapeNode(cm.cmType.toString, cm.slotTag, cm.description, cm.configParams)),
            states         = ec.states.map(toStateNode),
            innerEmSlots   = ec.innerEmSlots.map(s => EmSlotNode(s.slotName, s.emClassName)),
            // Counted over the *authored* tree, not the resolved one: a bound EM keeps its
            // `classRef` there, and loses it the moment `Flatten` resolves it.
            instanceCount  = p.cells.flatMap(_.units).flatMap(u => emsOf(u.equipmentModules))
                               .count(_.classRef.contains(name))
          )
        },
        cellClasses = p.classes.cellClasses.toVector.sortBy(_._1).map { case (name, cc) =>
          CellClassNode(name, cc.unitSlots.map(s => UnitSlotNode(s.slotName, s.unitClassName)))
        }
      ),
      scenarios = p.scenarios.map(ScenarioCodec.of),
      // SIGMA F_0066 — each with its SCADA blocks, where the exports and the simulation place them
      controllers = p.controllers.zip(p.controllerDecls).map((c, d) =>
        InterfaceCodec.controller(c, resolvedCells, d.brand, scadaPoints)),
      // SIGMA F_0056; SIGMA F_0062 — then the ones unit classes declare, read-only here
      interfaces  = p.interfaces.map(InterfaceCodec.of(_, resolvedCells)) ++ InterfaceCodec.fromClasses(p, resolvedCells),
      deviceInterfaces = p.deviceInterfaces.map(InterfaceCodec.device(_, resolvedCells)),   // SIGMA F_0063
      protocols   = InterfaceCodec.protocols,
      // SIGMA F_0010 — the types `addCm` creates and what each must name, from the model, so the form
      // cannot drift from it.
      cmTypes     = CmType.values.toVector.map(t => CmTypeNode(t.toString, CmFieldRegistry.textFieldsOf(t).map { f =>
        f.refers match
          case CmTextRef.EmState       => CmTypeFieldNode(f.name, "state", required = f.required)
          case CmTextRef.Module(types) => CmTypeFieldNode(f.name, "module", types.toVector.map(_.toString).sorted, f.required)
      }, advanced = t == CmType.AC)),
      // SIGMA F_0095 — each ACA with the controllers it runs, as the instances are: resolved.
      acas        = p.acas.map { a =>
        AcaNode(a.name, a.description, for
          c       <- resolvedCells
          u       <- c.units
          (q, cm) <- AcValidation.modules(u)
          if cm.ac.exists(_.aca == a.name)
        yield s"${c.name}/${u.id}/$q")
      },
      acContract  = acContract(p),
      opcUaSecurity = InterfaceCodec.opcUaSecurity   // SIGMA F_0109
    )

  /** The contract as the editor needs it (SIGMA F_0095 step 1), from the contract port (SIGMA F_0160 step 5a):
    * with no contract, no kind, and the editor takes a kind as free text; and, for p running a
    * `CM_AC` with no contract, the banner's line (SIGMA F_0202). */
  private def acContract(p: SigmaProject): AcContractNode =
    def render(v: AcValue): String = v match
      case AcValue.Num(n)  => Doubles.render(n)
      case AcValue.Text(t) => t
    AcContractNode(AcContract.Capacity, AcContract.AliasPattern.fold("")(_.regex), AcContract.InputRoles, AcContract.CvRoles,
      AcKinds.all.map(k => AcKindNode(k.id, k.name, k.version, k.minimumTs, k.inputRoles, k.cvRoles,
        k.parameters.map(p => AcParamSpecNode(p.name, p.scope.wire, p.paramClass.wire, p.paramType.wire, p.unit,
          p.options, p.optionsNote.getOrElse(""), p.min, p.max, p.default.fold("")(render), p.description)),
        k.hypothesis.wire)),
      AcContractPort.absence(p.flattenAll.getOrElse(p).cells))

  /** The addressing screen's payload (M36b.2): every addressable signal, its
    * current address, and the grammar to grade against.
    *
    * Built from `p.cells` **unflattened**, matching `SigmaProject.validate`
    * exactly — `toHierarchy` resolves class-bound units because the navigator
    * shows what a unit *is*, but an `IoMap` is keyed by the tags validation
    * demands addresses for, and resolving here would list tags the map must not
    * contain.
    *
    * The grammar fields are all-or-nothing: an unrecognised or absent brand
    * yields `None`, which the screen must render as *ungraded* rather than as
    * *invalid* (SIGMA §5.25).
    */
  def toIoMap(p: SigmaProject): IoMapResponse =
    val maps    = p.ioMap.getOrElse(IoMaps())
    val brand   = p.platform.flatMap(_.plc).map(_.brand).filter(_.nonEmpty)
    val signals = IoInventory.signals(p.cells)
    IoMapResponse(
      rows = signals.map { s =>
        IoRowNode(
          tag        = s.tag.value,
          path       = s.path,
          kind       = s.kind,
          origin     = s.origin,
          address    = maps.get(s.controller, s.tag).map(_.value).getOrElse(""),
          unchecked  = maps.isUnchecked(s.controller, s.tag),
          controller = s.controller
        )
      },
      brand    = brand,
      describe = p.addressGrammar.map(_.describe),
      pattern  = p.addressGrammar.map(_.pattern),
      // SIGMA F_0143 — each controller's rows are graded in its own PLC's notation.
      controllers = signals.map(_.controller).distinct.sorted.map { c =>
        val g = p.addressGrammarOf(c)
        IoControllerNode(c, p.plcOf(c).map(_.brand).filter(_.nonEmpty), g.map(_.describe), g.map(_.pattern))
      }
    )

  /** A bound module's instance side: its overrides and its class's parameters (SIGMA F_0004). */
  private final case class Instance(overrides: Map[String, Double], classParams: Vector[Parameter])

  /** `p` as the editors show it. On a bound module `p.initial` is already the override
    * where there is one (`Flatten` applied it); the class default travels beside it. */
  private def paramNode(p: Parameter, inst: Option[Instance]): ParameterNode = inst match
    case None    => ParameterNode(p.name, p.unit, p.min, p.max, p.initial,
                      paramKind = p.kind.toString, initialText = p.initialText)
    case Some(i) => ParameterNode(p.name, p.unit, p.min, p.max, p.initial, instance = true,
                      classInitial = i.classParams.find(_.name == p.name).flatMap(_.initial),
                      overridden   = i.overrides.contains(p.name),
                      paramKind    = p.kind.toString, initialText = p.initialText)

  /** Where module `emId` of `orig` takes its starting values from when it is bound: the
    * unit's binding for a module of a class-bound unit, the module's own overrides for a
    * class-bound module; `None` for an inline one. */
  private def instanceOf(p: SigmaProject, orig: ProcessUnit, emId: String): Option[Instance] =
    orig.classRef match
      case Some(unitClass) =>
        for
          b    <- orig.emBindings.find(_.instanceId == emId)
          uc   <- p.classes.unitClasses.get(unitClass)
          slot <- uc.emSlots.find(_.slotName == b.slotName)
          ec   <- p.classes.emClasses.get(slot.emClassName)
        yield Instance(b.paramOverrides, ec.parameters)
      case None =>
        for
          em <- orig.equipmentModules.find(_.id == emId)
          cn <- em.classRef
          ec <- p.classes.emClasses.get(cn)
        yield Instance(em.paramOverrides, ec.parameters)

  private def toUnit(p: SigmaProject, cell: ProcessCell, orig: ProcessUnit, resolved: ProcessUnit): UnitNode =
    val catalog = resolved.conditions
    UnitNode(
      id         = orig.id,
      role       = orig.role,
      conditions = catalog.orderedEntries.zipWithIndex.map { case ((n, c), i) =>
        toConditionNode(n, i + 1, c, catalog)
      },
      ems        = resolved.equipmentModules.map(r =>
                     toEm(r, orig.equipmentModules.find(_.id == r.id), instanceOf(p, orig, r.id), modulesOf(resolved))),
      phases     = resolved.phases.phases.map(toPhase),
      classRef   = orig.classRef,
      emBindings = orig.emBindings.map(b =>
        EmBindingNode(b.slotName, b.instanceId, b.instanceRole, b.tagBindings, b.paramOverrides)
      ),
      controller = orig.controller,
      runsOn     = ControllerLayout.of(cell, orig),
      nodePath   = NodePaths.unit(cell, orig),
      interfaceBindings = orig.interfaceBindings.map(InterfaceCodec.binding)
    )

  private def toConditionNode(name: String, index: Int, cond: Condition, catalog: ConditionCatalog): ConditionNode =
    // M35.5 — an operand's name is *stored*, so recovering it is a pattern match.
    //
    // This used to be `catalog.byName.collectFirst { case (n, v) if v == c => n }`
    // — a structural search for a name that had never been written down, because
    // `toCondition` inlined the referenced condition's value. It had two failure
    // modes, both now gone by construction: a sub-expression that was not itself
    // a named entry returned `None` and the HMI drew a combinator with a blank
    // operand, and two structurally identical entries resolved to whichever the
    // Map happened to yield first.
    def findRef(c: Condition): Option[String] = c match
      case Condition.Ref(n) => Some(n)
      case _                => None
    // M35.12 — every condition also travels as editable expression text.
    val asExpr = Some(ConditionExpr.render(cond))
    (cond match
      case Condition.Clock(Duration(ms))                         => ConditionNode(name, index, "Clock", periodMs = Some(ms))
      case Condition.Status(tag)                                 => ConditionNode(name, index, "Status", tagField = Some(tag.value))
      case Condition.OverThreshold(tag, Threshold.Literal(v))   => ConditionNode(name, index, "OverThreshold", tagField = Some(tag.value), thresholdLiteral = Some(v))
      case Condition.OverThreshold(tag, Threshold.Param(p))     => ConditionNode(name, index, "OverThreshold", tagField = Some(tag.value), thresholdParam = Some(p.name))
      case Condition.BelowThreshold(tag, Threshold.Literal(v))  => ConditionNode(name, index, "BelowThreshold", tagField = Some(tag.value), thresholdLiteral = Some(v))
      case Condition.BelowThreshold(tag, Threshold.Param(p))    => ConditionNode(name, index, "BelowThreshold", tagField = Some(tag.value), thresholdParam = Some(p.name))
      case Condition.SquareWave(Duration(ms), dc)               => ConditionNode(name, index, "SquareWave", periodMs = Some(ms), dutyCycle = Some(dc))
      case Condition.PeriodicPulse(Duration(ms))                => ConditionNode(name, index, "PeriodicPulse", periodMs = Some(ms))
      case Condition.Negate(inner)                              => ConditionNode(name, index, "Negate", innerRef = findRef(inner))
      case Condition.And(l, r)                                  => ConditionNode(name, index, "And", leftRef = findRef(l), rightRef = findRef(r))
      case Condition.Or(l, r)                                   => ConditionNode(name, index, "Or", leftRef = findRef(l), rightRef = findRef(r))
      case Condition.Xor(l, r)                                  => ConditionNode(name, index, "Xor", leftRef = findRef(l), rightRef = findRef(r))
      case Condition.TimerOver(ref, Threshold.Literal(v))       => ConditionNode(name, index, "TimerOver", timerRef = Some(ref), thresholdLiteral = Some(v))
      case Condition.TimerOver(ref, Threshold.Param(p))         => ConditionNode(name, index, "TimerOver", timerRef = Some(ref), thresholdParam = Some(p.name))
      // A bare reference is not a kind the editor offers on its own — it only
      // appears as an operand — but it is a legal catalog entry, so it renders
      // as one rather than falling through to a match error.
      case Condition.Ref(target)                                => ConditionNode(name, index, "Ref", innerRef = Some(target))
      // SIGMA F_0101 — a fault and a lost link have no form of their own: they are edited as the
      // expression text, which `expr` already carries.
      case Condition.CmFault(_, _) | Condition.CommLost(_)      => ConditionNode(name, index, "Expression")
    ).copy(expr = asExpr)

  private def toCommandNode(cmd: Command): CommandNode =
    def fixed(v: CommandValue.Fixed) = v match
      case CommandValue.Param(p)   => (Some("param"), Some(p.name), None)
      case CommandValue.Literal(x) => (Some("literal"), None, Some(x))
    val ((kind, param, literal), controller) = cmd.value match
      case None                                => ((None, None, None), None)
      case Some(v: CommandValue.Fixed)         => (fixed(v), None)
      // SIGMA F_0096 — the value shown is the fallback, beside the controller and its output.
      case Some(CommandValue.Ac(ac, out, w))   => (fixed(w), Some(ac.value -> out))
    CommandNode(
      cmTag            = cmd.target.tag.value,
      action           = cmd.action,
      valueKind        = kind,
      valueParam       = param,
      valueLiteral     = literal,
      guards           = cmd.guards.map(_.name),
      controller       = controller.map(_._1),
      controllerOutput = controller.map(_._2)
    )

  private def toStateNode(st: State): StateNode =
    StateNode(st.name, st.commands.map(toCommandNode),
      st.children.map(c => DeviceStatusNode(c.device.id, c.status.name, c.params)))   // SIGMA F_0074

  /** `em` is the *resolved* module — what the screen shows; `orig` is the same
    * module as authored, which is the only place a `classRef` still exists after
    * [[it.grypho.scala.sigma.core.behavior.Flatten Flatten]] has done its work (M40.8). `orig` is `None` for every EM of a
    * class-bound unit, whose provenance `UnitNode.classRef` already reports. */
  /** Every equipment module of a subtree, nested ones included (1.24f2).
    *
    * Used over the *authored* tree for the class instance counts: an EM class can be bound
    * at any depth, and a count that stopped at the top level would under-report exactly the
    * nested case `EmClass.innerEmSlots` exists for. */
  private def emsOf(ems: Vector[EquipmentModule]): Vector[EquipmentModule] =
    ems ++ ems.flatMap(e => emsOf(e.equipmentModules))

  /** Every primitive module of a unit with its type: what a text field naming a module may name. */
  private def modulesOf(u: ProcessUnit): Vector[(String, CmType)] =
    emsOf(u.equipmentModules).flatMap(_.controlModules.collect { case c: PrimitiveCM => c.tag.value -> c.cmType })

  private def toEm(
      em: EquipmentModule, orig: Option[EquipmentModule], inst: Option[Instance], modules: Vector[(String, CmType)]
  ): EmNode =
    EmNode(
      id         = em.id,
      role       = em.role,
      parameters = em.parameters.map(paramNode(_, inst)),
      states     = em.states.map(toStateNode),
      cms        = em.controlModules.map(toCm(_, em.states.map(_.name), modules)),
      // An inner module's starting values are shown as resolved; setting them is
      // addressed to top-level modules only, as every EM mutation is.
      innerEms   = em.equipmentModules.map(i =>
                     toEm(i, orig.flatMap(_.equipmentModules.find(_.id == i.id)), None, modules)),
      classRef   = orig.flatMap(_.classRef)
    )

  /** `states` are the module's EM's, `modules` its unit's: what its text fields may name (SIGMA F_0010). */
  private def toCm(cm: ControlModule, states: Vector[String], modules: Vector[(String, CmType)]): CmNode = cm match
    case c: PrimitiveCM =>
      val schema = CmFieldRegistry.fields.getOrElse(c.cmType, Vector.empty).map { fd =>
        CmFieldSchemaNode(fd.name, fd.plcType.toString, fd.default, c.configParams.getOrElse(fd.name, fd.default))
      }
      val text = CmFieldRegistry.textFieldsOf(c.cmType).map { f =>
        val options = f.refers match
          case CmTextRef.EmState       => states
          case CmTextRef.Module(types) => modules.collect { case (t, k) if types(k) && t != c.tag.value => t }
        CmTextFieldNode(f.name, options, f.required, c.configText.get(f.name))
      }
      CmNode(c.cmType.toString, Vector(c.tag.value), c.description, schema, text, commandable = !c.cmType.isInput,
        ac = c.ac.map(AcCodec.node))
    case c: CM_V2S => CmNode("V2S", Vector(c.openCmd.value, c.closedFb.value), c.description)
    case c: CM_CV  => CmNode("CV", Vector(c.positionCmd.value, c.positionFb.value), c.description)
    case c: CM_M2S => CmNode("M2S", Vector(c.runCmd.value, c.runFb.value), c.description)
    case c: CM_MFD => CmNode("MFD", Vector(c.speedCmd.value, c.speedFb.value), c.description)

  private def toDeviceStatusNodes(v: Vector[DeviceStatus]): Vector[DeviceStatusNode] =
    v.map(d => DeviceStatusNode(d.device.id, d.status.name, d.params))

  private def toPhaseSlotNode(slot: PhaseSlot): PhaseSlotNode = slot match
    case PhaseSlot.Flat(assignments) =>
      PhaseSlotNode("Flat", toDeviceStatusNodes(assignments), Vector.empty, Vector.empty)
    case PhaseSlot.Machine(subStatuses, transitions) =>
      PhaseSlotNode(
        "Machine",
        Vector.empty,
        subStatuses.map(ss => SubStatusNode(ss.name, toDeviceStatusNodes(ss.assignments))),
        transitions.map(t =>
          val (kind, name) = t.target match
            case TransitionTarget.ToSubStatus(n)  => ("SubStatus", n)
            case TransitionTarget.ToOuterState(k) => ("OuterState", k)
            case TransitionTarget.ToPhase(n)      => ("Phase", n)
          TransitionNode(t.condition.name, kind, name)
        )
      )

  private def toPhase(ph: Phase): PhaseNode =
    PhaseNode(
      name   = ph.name,
      // Every state, not seven (M42.9). Sent in full rather than only the states
      // the phase authors, so the HMI can render an empty row for a state nobody
      // has filled in yet — which is how one gets filled in.
      slots  = OuterStateRegistry.all.map(s => s.key -> toPhaseSlotNode(ph.slot(s.key))).toMap,
      timers = ph.timers.map(t => t.kind match
        case TimerKind.PhaseDuration    => PhaseTimerNode(t.name, "PhaseDuration")
        case TimerKind.StateDuration(k) => PhaseTimerNode(t.name, "StateDuration", Some(k))
        case TimerKind.SubstateDuration => PhaseTimerNode(t.name, "SubstateDuration")
      ),
      parameters = ph.parameters.map(paramNode(_, None))
    )
