package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.*
import it.grypho.scala.sigma.hmifrontend.AppState.*
import org.scalajs.dom

import scala.concurrent.ExecutionContext.Implicits.global

/** The inspectors of a controller and of an interface, and the member tree (SIGMA F_0056;
  * SIGMA DesignNotes §5.52). Every list here is the server's: a controller's signals and an
  * interface's resolved members arrive on the hierarchy, so nothing walks the model a second
  * time in the browser. */
private[hmifrontend] object InterfaceViews:

  private def field(text: String, control: HtmlElement): HtmlElement =
    div(cls := "form-field", span(cls := "form-label", text), control)

  // ── controller ───────────────────────────────────────────────────────────────────────────────

  /** A controller's ID, saved on leaving the field; its PLC; and its connection data, one
    * connection id per other controller. */
  def controller(c: ControllerNode, h: HierarchyResponse): HtmlElement =
    val idVar      = Var(c.id.getOrElse(""))
    val brandVar   = Var(c.brand.getOrElse(""))
    val addressVar = Var(c.address.getOrElse(""))
    val connVar    = Var(c.conn)
    def number(text: String, now: Option[Int], set: (ConnectionNode, Option[Int]) => ConnectionNode) =
      field(text, input(typ := "number", cls := "form-input iface-num", defaultValue := now.fold("")(_.toString),
        onInput.mapToValue --> { v => connVar.update(set(_, v.trim.toIntOption)) }))
    def textField(text: String, now: Option[String], hint: String, set: (ConnectionNode, Option[String]) => ConnectionNode) =
      field(text, input(cls := "form-input", placeholder := hint, defaultValue := now.getOrElse(""),
        onInput.mapToValue --> { v => connVar.update(set(_, Option(v.trim).filter(_.nonEmpty))) }))
    // A choice among the model's names, its first entry "default" for unset.
    def choice(text: String, klass: String, among: Vector[String], now: Option[String],
        set: (ConnectionNode, Option[String]) => ConnectionNode) =
      field(text, select(cls := s"form-input $klass",
        option(value := "", "default", selected := now.isEmpty),
        among.map(o => option(value := o, o, selected := now.contains(o))),
        onChange.mapToValue --> { v => connVar.update(set(_, Option(v).filter(_.nonEmpty))) }))
    val partners = h.controllers.map(_.name).filterNot(_ == c.name)
    div(cls := "controller-inspector",
      field("ID", input(cls := "form-input controller-id", placeholder := "3 to 5 characters",
        defaultValue := idVar.now(), onInput.mapToValue --> idVar.writer,
        onBlur --> { _ =>
          val id = Option(idVar.now().trim).filter(_.nonEmpty)
          if id != c.id then commit(ProjectService.setControllerId(ControllerIdRequest(c.name, id)))
        })),
      field("PLC brand", input(cls := "form-input", defaultValue := brandVar.now(),
        onInput.mapToValue --> brandVar.writer)),
      field("PLC address", input(cls := "form-input", defaultValue := addressVar.now(),
        onInput.mapToValue --> addressVar.writer)),
      button(cls := "btn btn-sm", "Save PLC", onClick --> { _ =>
        commit(ProjectService.setControllerPlc(ControllerRequest(c.name,
          Option(brandVar.now().trim).filter(_.nonEmpty), Option(addressVar.now().trim).filter(_.nonEmpty))))
      }),
      div(cls := "inspector-section", "Connection"),
      number("Rack", c.conn.rack, (k, v) => k.copy(rack = v)),
      number("Slot", c.conn.slot, (k, v) => k.copy(slot = v)),
      number("PUT/GET payload limit (bytes)", c.conn.putGetLimitBytes, (k, v) => k.copy(putGetLimitBytes = v)),
      number("First interface DB number", c.conn.interfaceDbBase, (k, v) => k.copy(interfaceDbBase = v)),
      partners.map { p =>
        number(s"Connection id to $p", c.conn.connectionIds.get(p),
          (k, v) => k.copy(connectionIds = v.fold(k.connectionIds - p)(k.connectionIds.updated(p, _))))
      },
      // SIGMA F_0061 — what Modbus TCP and OPC UA need to reach it, when it serves.
      number("Modbus port", c.conn.modbusPort, (k, v) => k.copy(modbusPort = v)),
      number("Modbus unit id", c.conn.modbusUnitId, (k, v) => k.copy(modbusUnitId = v)),
      number("First holding register", c.conn.registerBase, (k, v) => k.copy(registerBase = v)),
      textField("OPC UA endpoint", c.conn.opcUaEndpoint, "opc.tcp://<address>:4840",
        (k, v) => k.copy(opcUaEndpoint = v)),
      textField("OPC UA namespace URI", c.conn.opcUaNamespaceUri, "the brand's, where known",
        (k, v) => k.copy(opcUaNamespaceUri = v)),
      textField("OPC UA device (CODESYS)", c.conn.opcUaDevice, "device name in node ids",
        (k, v) => k.copy(opcUaDevice = v)),
      // SIGMA F_0109 - what a client of its OPC UA server (an ACA) asks for and says it is.
      p(cls := "opcua-security-defaults", s"OPC UA security, when unset: ${h.opcUaSecurity.defaults}"),
      choice("OPC UA security policy", "opcua-policy", h.opcUaSecurity.policies, c.conn.opcUaSecurityPolicy,
        (k, v) => k.copy(opcUaSecurityPolicy = v)),
      choice("OPC UA security mode", "opcua-mode", h.opcUaSecurity.modes, c.conn.opcUaSecurityMode,
        (k, v) => k.copy(opcUaSecurityMode = v)),
      choice("OPC UA identity", "opcua-identity", h.opcUaSecurity.identities, c.conn.opcUaIdentity,
        (k, v) => k.copy(opcUaIdentity = v)),
      textField("OPC UA user", c.conn.opcUaUser, "for identity user; the password stays in the ACA's keystore",
        (k, v) => k.copy(opcUaUser = v)),
      button(cls := "btn btn-sm", "Save connection", onClick --> { _ =>
        commit(ProjectService.setControllerConnection(ControllerConnectionRequest(c.name, connVar.now())))
      }),
      scadaBlocks(c)
    )

  /** SIGMA F_0066 — the controller's SCADA blocks, derived from the model and read-only: each member
    * with its type and the node id the SCADA reaches it under, in the namespace above. */
  private def scadaBlocks(c: ControllerNode): Modifier[HtmlElement] =
    if c.scada.isEmpty then emptyMod
    else Seq[Modifier[HtmlElement]](
      div(cls := "inspector-section", "SCADA blocks"),
      c.scadaNamespace.toList.map(ns => p(cls := "scada-ns", s"Namespace: $ns")),
      c.scada.map { b =>
        div(cls := "scada-block",
          p(cls := "scada-block-name", s"${b.name} — ${if b.written then "written" else "read"} by the SCADA"),
          table(cls := "param-table scada-members",
            thead(tr(th("Member"), th("Type"), th("Node id"))),
            tbody(b.members.map(m => tr(td(m.name), td(m.dataType), td(code(m.nodeId)))))))
      })

  // ── interface ────────────────────────────────────────────────────────────────────────────────

  /** An interface being edited, or a new one: nothing is sent until Save, and the server's
    * gate says what is wrong with it. Changing the producer clears the members, which were
    * the old producer's. */
  def interface(existing: Option[InterfaceNode], h: HierarchyResponse): HtmlElement =
    val names = h.controllers.map(_.name)
    val chosen = Var(existing.isDefined)
    val draft = Var(existing.getOrElse {
      val blank = InterfaceNode("", names.headOption.getOrElse(""), Vector.empty, "PutGet", 1000, 1, Vector.empty)
      blank.copy(protocol = defaultProtocol(h, blank))
    })
    def ends(f: InterfaceNode => InterfaceNode): Unit = editEnds(h, draft, chosen)(f)
    def save(): Unit =
      val d = draft.now().copy(members = Vector.empty)
      ProjectService.saveInterface(SaveInterfaceRequest(d, existing.map(_.name))).foreach {
        case Right(h2) =>
          hierVar.set(Some(h2)); errorVar.set(None); inspectorVar.set(Inspector.Interface(d.name.trim))
        case Left(e) => errorVar.set(Some(e.error))
      }
    div(cls := "interface-inspector",
      field("Name", input(cls := "form-input", defaultValue := draft.now().name,
        onInput.mapToValue --> { v => draft.update(_.copy(name = v)) })),
      field("Producer", select(cls := "form-input",
        names.map(n => option(value := n, selected := n == draft.now().producer, n)),
        onChange.mapToValue --> { v =>
          ends(d => d.copy(producer = v, consumers = d.consumers.filterNot(_ == v), selections = Vector.empty))
        })),
      wiringFields(h, draft, chosen),
      div(cls := "inspector-section", "Members"),
      child <-- draft.signal.map(_.producer).map { prod =>
        memberTree(h.controllers.find(_.name == prod).fold(Vector.empty[SignalNode])(_.signals), draft)
      },
      existing.filter(_.members.nonEmpty).toList.map(i =>
        p(cls := "iface-carries", s"Carries: ${i.members.mkString(", ")}")),
      div(cls := "form-actions iface-actions",
        button(cls := "btn btn-sm", "Save", onClick --> { _ => save() }),
        existing.toList.map { i =>
          button(cls := "btn btn-sm btn-del", "Remove", onClick --> { _ =>
            if dom.window.confirm(s"Remove interface '${i.name}'?") then
              ProjectService.removeInterface(i.name).foreach {
                case Right(h2) => hierVar.set(Some(h2)); errorVar.set(None); inspectorVar.set(Inspector.Empty)
                case Left(e)   => errorVar.set(Some(e.error))
              }
          })
        })
    )

  // SIGMA F_0061 — PUT/GET between Siemens controllers, Modbus TCP otherwise, until the user picks;
  // SIGMA F_0064 — produced/consumed between Logix controllers.
  private def defaultProtocol(h: HierarchyResponse, d: InterfaceNode): String =
    val families = (d.producer +: d.consumers).map(n => h.controllers.find(_.name == n).flatMap(_.family))
    if families.forall(_.contains("Siemens")) then "PutGet"
    else if families.forall(_.contains("Rockwell")) then "ProducedConsumed"
    else "ModbusTcp"

  /** Apply `f`, an edit of the ends, re-defaulting the protocol until the user has chosen one. */
  private def editEnds(h: HierarchyResponse, draft: Var[InterfaceNode], chosen: Var[Boolean])(
      f: InterfaceNode => InterfaceNode): Unit =
    draft.update(d => { val e = f(d); if chosen.now() then e else e.copy(protocol = defaultProtocol(h, e)) })

  /** What an interface and an instance's wiring of a class interface share (SIGMA F_0062): the
    * consumers, any controller but the producer; the protocol; who initiates; the word order
    * under Modbus; the period and the heartbeat. */
  private def wiringFields(h: HierarchyResponse, draft: Var[InterfaceNode], chosen: Var[Boolean]): Modifier[HtmlElement] =
    Seq[Modifier[HtmlElement]](
      div(cls := "form-field", span(cls := "form-label", "Consumers"),
        children <-- draft.signal.map { d =>
          h.controllers.map(_.name).filterNot(_ == d.producer).toList.map { n =>
            span(cls := "iface-consumer",
              input(typ := "checkbox", checked := d.consumers.contains(n),
                onChange.mapToChecked --> { on =>
                  editEnds(h, draft, chosen)(x =>
                    x.copy(consumers = if on then (x.consumers :+ n).distinct else x.consumers.filterNot(_ == n)))
                }),
              n)
          }
        }),
      field("Protocol", select(cls := "form-input iface-protocol",
        h.protocols.map { p =>
          option(value := p.name,
            if p.pendingIn.isEmpty then p.label else s"${p.label} (not generated yet, ${p.pendingIn})")
        },
        value <-- draft.signal.map(_.protocol),
        onChange.mapToValue --> { v => chosen.set(true); draft.update(_.copy(protocol = v)) })),
      // SIGMA F_0061 — who starts each exchange; the other end serves.
      field("Initiated by", select(cls := "form-input iface-initiator",
        option(value := "Consumer", "each consumer (reads)"),
        option(value := "Producer", "the producer (writes)"),
        value <-- draft.signal.map(_.initiator),
        onChange.mapToValue --> { v => draft.update(_.copy(initiator = v)) })),
      child.maybe <-- draft.signal.map(_.protocol == "ModbusTcp").distinct.map { modbus =>
        Option.when(modbus)(field("Word order", select(cls := "form-input iface-word-order",
          option(value := "HighFirst", "high word first"),
          option(value := "LowFirst", "low word first"),
          value <-- draft.signal.map(_.wordOrder),
          onChange.mapToValue --> { v => draft.update(_.copy(wordOrder = v)) })))
      },
      field("Update period (ms)", input(typ := "number", cls := "form-input iface-num",
        defaultValue := draft.now().updatePeriodMs.toString,
        onInput.mapToValue --> { v => v.trim.toIntOption.foreach(n => draft.update(_.copy(updatePeriodMs = n))) })),
      field("Heartbeat (s)", input(typ := "number", cls := "form-input iface-num",
        defaultValue := draft.now().heartbeatS.toString,
        onInput.mapToValue --> { v => v.trim.toIntOption.foreach(n => draft.update(_.copy(heartbeatS = n))) }))
    )

  // ── interfaces to devices outside the project (SIGMA F_0063; SIGMA DesignNotes §5.56) ──────────────────────

  /** A device interface being edited, or a new one: the controller and the direction, the
    * mechanism and the controller's role in it, timing, the device's end, and the points —
    * received ones by name and kind, sent ones chosen among the controller's signals. A point's
    * address is typed where the controller is the client, and where it lies is the server's to
    * say. Nothing is sent until Save. */
  def device(existing: Option[DeviceInterfaceNode], h: HierarchyResponse): HtmlElement =
    val names = h.controllers.map(_.name)
    val start = existing.getOrElse(DeviceInterfaceNode("", names.headOption.getOrElse(""), DeviceEndNode("")))
    val draft = Var(start)
    // Each row keeps an id of its own, so editing one never re-renders another (or loses focus).
    var lastId = 0
    def fresh(p: DevicePointNode) = { lastId += 1; lastId -> p }
    val rows = Var(start.points.map(fresh))
    def end(f: DeviceEndNode => DeviceEndNode): Unit = draft.update(d => d.copy(device = f(d.device)))
    def opt(v: String): Option[String] = Option(v.trim).filter(_.nonEmpty)
    def text(label: String, now: String, hint: String)(set: String => Unit) =
      field(label, input(cls := "form-input", placeholder := hint, defaultValue := now, onInput.mapToValue --> { v => set(v) }))
    def number(label: String, now: Option[Int])(set: Option[Int] => Unit) =
      field(label, input(typ := "number", cls := "form-input iface-num", defaultValue := now.fold("")(_.toString),
        onInput.mapToValue --> { v => set(v.trim.toIntOption) }))
    def choice(label: String, options: Seq[(String, String)], get: DeviceInterfaceNode => String)(set: String => Unit) =
      field(label, select(cls := "form-input", options.map((v, t) => option(value := v, t)),
        value <-- draft.signal.map(get), onChange.mapToValue --> { v => set(v) }))
    def save(): Unit =
      val d = draft.now().copy(points = rows.now().map(_._2))
      ProjectService.saveDeviceInterface(SaveDeviceInterfaceRequest(d, existing.map(_.name))).foreach {
        case Right(h2) =>
          hierVar.set(Some(h2)); errorVar.set(None); inspectorVar.set(Inspector.DeviceInterface(d.name.trim))
        case Left(e) => errorVar.set(Some(e.error))
      }
    val e0 = start.device
    div(cls := "interface-inspector",
      text("Name", start.name, "")(v => draft.update(_.copy(name = v))),
      choice("Controller", names.map(n => n -> n), _.controller)(v => draft.update(_.copy(controller = v))),
      choice("Direction", Seq("FromDevice" -> "from the device", "ToDevice" -> "to the device"), _.direction) { v =>
        draft.update(_.copy(direction = v, heartbeat = "")); rows.set(Vector.empty)
      },
      choice("Protocol", h.protocols.filter(_.pendingIn.isEmpty).map(p => p.name -> p.label), _.protocol)(v =>
        draft.update(_.copy(protocol = v))),
      choice("Controller's role", Seq("Client" -> "client: it reaches the device",
        "Server" -> "server: the device reaches it"), _.plcRole)(v => draft.update(_.copy(plcRole = v))),
      child.maybe <-- draft.signal.map(_.protocol == "ModbusTcp").distinct.map { modbus =>
        Option.when(modbus)(choice("Word order", Seq("HighFirst" -> "high word first", "LowFirst" -> "low word first"),
          _.wordOrder)(v => draft.update(_.copy(wordOrder = v))))
      },
      number("Update period (ms)", Some(start.updatePeriodMs))(_.foreach(n => draft.update(_.copy(updatePeriodMs = n)))),
      number("Timeout (s)", Some(start.timeoutS))(_.foreach(n => draft.update(_.copy(timeoutS = n)))),
      div(cls := "inspector-section", "Device"),
      text("Device ID", e0.id, "3 to 5 characters")(v => end(_.copy(id = v))),
      text("Address", e0.address, "IPv4 address")(v => end(_.copy(address = v))),
      number("Modbus port", e0.port)(v => end(_.copy(port = v))),
      number("Modbus unit id", e0.unitId)(v => end(_.copy(unitId = v))),
      text("OPC UA endpoint", e0.endpoint.getOrElse(""), "opc.tcp://<address>:4840")(v => end(_.copy(endpoint = opt(v)))),
      text("OPC UA namespace URI", e0.namespaceUri.getOrElse(""), "the device's")(v => end(_.copy(namespaceUri = opt(v)))),
      number("S7 DB number", e0.dbNumber)(v => end(_.copy(dbNumber = v))),
      number("S7 rack", e0.rack)(v => end(_.copy(rack = v))),
      number("S7 slot", e0.slot)(v => end(_.copy(slot = v))),
      number("Connection id", e0.connectionId)(v => end(_.copy(connectionId = v))),
      div(cls := "inspector-section", "Points"),
      child <-- draft.signal.map(d => (d.direction, d.controller)).distinct.map { (dir, ctrl) =>
        val signals = h.controllers.find(_.name == ctrl).fold(Vector.empty[String])(_.signals.map(_.tag))
        devicePoints(rows, dir == "FromDevice", signals, existing.fold(Map.empty)(_.points.map(p => p.name -> p.resolved).toMap))
      },
      button(cls := "btn btn-sm", "+ Point", onClick --> { _ => rows.update(_ :+ fresh(DevicePointNode(""))) }),
      child.maybe <-- draft.signal.map(_.direction == "FromDevice").distinct.map { receives =>
        Option.when(receives)(field("Heartbeat point", select(cls := "form-input",
          children <-- rows.signal.map(rs => ("" +: rs.map(_._2.name).filter(_.nonEmpty)).toList.map(n =>
            option(value := n, if n.isEmpty then "none" else n, selected := n == draft.now().heartbeat))),
          onChange.mapToValue --> { v => draft.update(_.copy(heartbeat = v)) })))
      },
      div(cls := "form-actions iface-actions",
        button(cls := "btn btn-sm", "Save", onClick --> { _ => save() }),
        existing.toList.map { d =>
          button(cls := "btn btn-sm btn-del", "Remove", onClick --> { _ =>
            if dom.window.confirm(s"Remove device interface '${d.name}'?") then
              ProjectService.removeDeviceInterface(d.name).foreach {
                case Right(h2) => hierVar.set(Some(h2)); errorVar.set(None); inspectorVar.set(Inspector.Empty)
                case Left(e)   => errorVar.set(Some(e.error))
              }
          })
        })
    )

  /** The points as a table, one row per point: a received point's name and kind, or a sent
    * one's signal; its address as typed; where the server says it lies, once saved. */
  private def devicePoints(
      rows: Var[Vector[(Int, DevicePointNode)]], receives: Boolean, signals: Vector[String], resolved: Map[String, String]
  ): HtmlElement =
    def edit(id: Int)(f: DevicePointNode => DevicePointNode): Unit =
      rows.update(_.map((i, p) => if i == id then (i, f(p)) else (i, p)))
    table(cls := "binding-table",
      thead(tr(th("Point"), th(if receives then "REAL" else ""), th("Address"), th("Lies at"), th(""))),
      tbody(children <-- rows.signal.split(_._1) { (id, init, _) =>
        val p = init._2
        tr(
          td(if receives then input(cls := "binding-input", defaultValue := p.name, placeholder := "name",
                onInput.mapToValue --> { v => edit(id)(_.copy(name = v)) })
             else select(cls := "form-input", ("" +: signals).map(t => option(value := t, selected := t == p.name, t)),
                onChange.mapToValue --> { v => edit(id)(_.copy(name = v)) })),
          td(if receives then input(typ := "checkbox", checked := p.analog,
                onChange.mapToChecked --> { on => edit(id)(_.copy(analog = on)) })
             else span()),
          td(input(cls := "binding-input", defaultValue := p.at, placeholder := "SIGMA's image",
            onInput.mapToValue --> { v => edit(id)(_.copy(at = v)) })),
          td(resolved.getOrElse(p.name, "")),
          td(button(cls := "btn-icon btn-del", "✕", title := "Remove point",
            onClick --> { _ => rows.update(_.filterNot(_._1 == id)) }))
        )
      })
    )

  // ── interfaces declared on unit classes (SIGMA F_0062; SIGMA DesignNotes §5.55) ──────────────────────

  /** A class interface's member, as a table cell says it. */
  def describe(m: ClassMemberNode): String = m.kind match
    case "unit"    => "whole unit"
    case "slotTag" => s"${m.path}.${m.tag}"
    case _         => m.path

  /** An interface of unit class `uc`, or a new one: its name and members, the same for every
    * instance. Nothing is sent until Save. */
  def classInterface(uc: UnitClassNode, existing: Option[ClassInterfaceNode], h: HierarchyResponse): HtmlElement =
    val draft = Var(existing.getOrElse(ClassInterfaceNode("")))
    def save(): Unit =
      val d = draft.now()
      ProjectService.saveClassInterface(ClassInterfaceRequest(uc.name, d, existing.map(_.name))).foreach {
        case Right(h2) =>
          hierVar.set(Some(h2)); errorVar.set(None); inspectorVar.set(Inspector.ClassInterface(uc.name, d.name.trim))
        case Left(e) => errorVar.set(Some(e.error))
      }
    div(cls := "interface-inspector",
      field("Name", input(cls := "form-input", defaultValue := draft.now().name,
        onInput.mapToValue --> { v => draft.update(_.copy(name = v)) })),
      p(cls := "class-info", "Each instance wires its own: consumers, protocol and timing are set in its unit view."),
      div(cls := "inspector-section", "Members"),
      classMemberTree(uc, h.classes, draft),
      div(cls := "form-actions iface-actions",
        button(cls := "btn btn-sm", "Save", onClick --> { _ => save() }),
        existing.toList.map { ci =>
          button(cls := "btn btn-sm btn-del", "Remove", onClick --> { _ =>
            if dom.window.confirm(s"Remove interface '${ci.name}' from class '${uc.name}' and every instance?") then
              ProjectService.removeClassInterface(uc.name, ci.name).foreach {
                case Right(h2) => hierVar.set(Some(h2)); errorVar.set(None); inspectorVar.set(Inspector.Empty)
                case Left(e)   => errorVar.set(Some(e.error))
              }
          })
        })
    )

  /** Unit `u`'s wiring of its class's interface `name`: who consumes it and over what. The
    * members are the class's, so they are shown, not chosen. Nothing is sent until Save. */
  def wiring(cell: String, u: UnitNode, name: String, h: HierarchyResponse): HtmlElement =
    val existing = u.interfaceBindings.find(_.name == name)
    val chosen   = Var(existing.isDefined)
    val b        = existing.getOrElse(InterfaceBindingNode(name))
    val start    = InterfaceNode(name, u.runsOn, b.consumers, b.protocol, b.updatePeriodMs, b.heartbeatS, Vector.empty,
                     initiator = b.initiator, wordOrder = b.wordOrder)
    val draft    = Var(if existing.isDefined then start else start.copy(protocol = defaultProtocol(h, start)))
    val offered  = h.interfaces.find(_.origin.exists(o => o.cell == cell && o.unit == u.id && o.declared == name))
    def done(f: => scala.concurrent.Future[Either[MutationError, HierarchyResponse]], close: Boolean): Unit =
      f.foreach {
        case Right(h2) => hierVar.set(Some(h2)); errorVar.set(None); if close then inspectorVar.set(Inspector.Empty)
        case Left(e)   => errorVar.set(Some(e.error))
      }
    div(cls := "interface-inspector",
      p(cls := "class-info", s"Produced by ${u.runsOn}, which runs this unit."),
      wiringFields(h, draft, chosen),
      offered.toList.flatMap(i => List(
        p(cls := "iface-carries", s"Generated as ${i.name}."),
        p(cls := "iface-carries", s"Carries: ${i.members.mkString(", ")}")
      )),
      div(cls := "form-actions iface-actions",
        button(cls := "btn btn-sm", "Save", onClick --> { _ =>
          val d = draft.now()
          done(ProjectService.setInterfaceBinding(InterfaceBindingRequest(cell, u.id,
            InterfaceBindingNode(name, d.consumers, d.protocol, d.updatePeriodMs, d.heartbeatS, d.initiator, d.wordOrder))),
            close = false)
        }),
        existing.toList.map { _ =>
          button(cls := "btn btn-sm btn-del", "Remove", onClick --> { _ =>
            if dom.window.confirm(s"Stop offering interface '$name' from unit '${u.id}'?") then
              done(ProjectService.removeInterfaceBinding(cell, u.id, name), close = true)
          })
        })
    )

  /** Unit class `uc`'s slots as a check-tree — the whole unit, each slot nested by path, each
    * slot's control modules by slot tag — checked as [[memberTree]] is: a checked group
    * carries what is inside it, which then shows checked and disabled. */
  def classMemberTree(uc: UnitClassNode, classes: ClassCatalogNode, draft: Var[ClassInterfaceNode]): HtmlElement =
    // every slot path with its EM class, depth first; a class already on the path is not
    // descended into again, so a cyclic catalog cannot loop here
    def slots(prefix: String, of: Vector[EmSlotNode], seen: Set[String]): List[(String, EmClassNode)] =
      of.toList.flatMap { s =>
        classes.emClasses.find(_.name == s.emClassName).toList.flatMap { ec =>
          val path = if prefix.isEmpty then s.slotName else s"$prefix/${s.slotName}"
          (path, ec) :: (if seen(ec.name) then Nil else slots(path, ec.innerEmSlots, seen + ec.name))
        }
      }
    def inside(group: ClassMemberNode, m: ClassMemberNode): Boolean = group.kind match
      case "unit" => m.kind != "unit"
      case "slot" => m.path.startsWith(s"${group.path}/") || (m.kind == "slotTag" && m.path == group.path)
      case _      => false
    def row(level: Int, text: String, m: ClassMemberNode, sels: Vector[ClassMemberNode]) =
      val covered = sels.exists(g => g != m && inside(g, m))
      val kind = m.kind match
        case "unit" => "member-unit"
        case "slot" => "member-em"
        case _      => "member-signal"
      div(cls := s"member-row $kind", paddingLeft := s"${level * 1.2}em",
        input(typ := "checkbox", checked := covered || sels.contains(m), disabled := covered,
          onChange.mapToChecked --> { on =>
            draft.update(d => d.copy(members =
              if on then d.members.filterNot(inside(m, _)) :+ m else d.members.filterNot(_ == m)))
          }),
        span(text))
    val all = slots("", uc.emSlots, Set.empty)
    div(cls := "member-tree",
      children <-- draft.signal.map(_.members).map { sels =>
        row(0, "Whole unit", ClassMemberNode("unit"), sels) :: all.flatMap { (path, ec) =>
          val depth = path.count(_ == '/')
          row(1 + depth, s"${path.split('/').last} (${ec.name})", ClassMemberNode("slot", path), sels) ::
            ec.controlModules.toList.map { cm =>
              row(2 + depth, s"${cm.slotTag} (${cm.kind})", ClassMemberNode("slotTag", path, cm.slotTag), sels)
            }
        }
      })

  // ── member tree ────────────────────────────────────────────────────────────────────────────────

  /** The producer's signals as a check-tree — unit, module (nested by path), signal —
    * where checking a node selects it as a group (decided 2026-10-19: groups and single
    * signals, never typed). A node a checked group already carries shows checked and
    * disabled; checking a group drops the selections inside it, which it now carries. */
  def memberTree(signals: Vector[SignalNode], draft: Var[InterfaceNode]): HtmlElement =
    // `a/b/c` → `a`, `a/b`, `a/b/c`: a module and every module above it.
    def prefixes(path: String): Vector[String] =
      val parts = path.split('/').toVector
      (1 to parts.size).toVector.map(n => parts.take(n).mkString("/"))
    def inside(group: SelectionNode, s: SelectionNode): Boolean = (group.kind, s.kind) match
      case ("unit", "em")     => s.cell == group.cell && s.unit == group.unit
      case ("em", "em")       => s.cell == group.cell && s.unit == group.unit && s.emPath.startsWith(s"${group.emPath}/")
      case (g, "signal") if g != "signal" =>
        signals.exists(x => x.tag == s.tag && x.cell == group.cell && x.unit == group.unit &&
          (g == "unit" || x.emPath == group.emPath || x.emPath.startsWith(s"${group.emPath}/")))
      case _ => false
    def toggle(sels: Vector[SelectionNode], sel: SelectionNode, on: Boolean): Vector[SelectionNode] =
      if on then sels.filterNot(inside(sel, _)) :+ sel else sels.filterNot(_ == sel)
    def row(level: Int, text: String, sel: SelectionNode, covered: Boolean, sels: Vector[SelectionNode]) =
      val kind = sel.kind match
        case "unit" => "member-unit"
        case "em"   => "member-em"
        case _      => "member-signal"
      div(cls := s"member-row $kind", paddingLeft := s"${level * 1.2}em",
        input(typ := "checkbox", checked := covered || sels.contains(sel), disabled := covered,
          onChange.mapToChecked --> { on => draft.update(d => d.copy(selections = toggle(d.selections, sel, on))) }),
        span(text))
    div(cls := "member-tree",
      children <-- draft.signal.map(_.selections).map { sels =>
        if signals.isEmpty then List(p(cls := "empty-msg", "This controller owns no signal."))
        else signals.map(s => (s.cell, s.unit)).distinct.toList.flatMap { (c, u) =>
          val here    = signals.filter(s => s.cell == c && s.unit == u)
          val unitSel = SelectionNode("unit", c, u)
          row(0, s"$c / $u", unitSel, false, sels) ::
            here.flatMap(s => prefixes(s.emPath)).distinct.toList.flatMap { em =>
              val emSel     = SelectionNode("em", c, u, em)
              val emCovered = sels.contains(unitSel) ||
                prefixes(em).filterNot(_ == em).exists(a => sels.contains(SelectionNode("em", c, u, a)))
              val depth = em.count(_ == '/')
              row(1 + depth, em.split('/').last, emSel, emCovered, sels) ::
                here.filter(_.emPath == em).toList.map { s =>
                  row(2 + depth, s"${s.tag} (${s.kind})", SelectionNode("signal", tag = s.tag),
                    emCovered || sels.contains(emSel), sels)
                }
            }
        }
      })
