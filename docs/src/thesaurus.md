---
title: Thesaurus
nav_order: 14
---

<img src="logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# SIGMA Thesaurus

Definitions of the domain terms used across SIGMA, including the ISA-95 / ISA-88
process hierarchy elements and the PackML vocabulary. Definitions are condensed from Wikipedia; each entry
links to its source article, and all links are collected under
[Sources](#sources).

---

## Standards

### ANSI/ISA-95
An international standard from the International Society of Automation (ISA) for
developing an automated interface between enterprise systems (business/ERP) and
control systems (production). It defines consistent terminology, information
models, and operations models so that business systems and production-control
systems can exchange data. In its hierarchy the Manufacturing Execution System
(MES) sits at level 3, between enterprise-level systems and lower-level control.
([Wikipedia](https://en.wikipedia.org/wiki/ANSI/ISA-95))

### ANSI/ISA-88
The batch-process-control standard whose **physical model** defines the
equipment hierarchy SIGMA uses: Process Cell, Unit, Equipment Module, and Control
Module. It provides a common design philosophy and vocabulary for describing
equipment and procedures in manufacturing.
([Wikipedia](https://en.wikipedia.org/wiki/ISA-88))

### PackML
**PackML** (Packaging Machine Language) is an industry technical standard for the control of packaging machines, as an aspect of industrial automation.

PackML was created by the Organization for Machine Automation and Control (OMAC) in conjunction with the International Society of Automation (ISA).
The primary objective of PackML is to bring a common “look and feel” and operational consistency to all machines that make up a packing line (note: can be used for other types of discrete process)
It was progressively harmonized with ISA-95/ISA-98 standards and was considered superseded when it was harmonized with the S88 Part 5 efforts to become ISA-TR88.00.02.
Anyway, the packaging machine hierarchy specified by PackML is still in use, aside the ISA-88 phisical hierarchy.
([Wikipedia](https://en.wikipedia.org/wiki/PackML))
---

## Process hierarchy (top-down)

### Process Cell
A logical grouping of the production equipment and activities required to make a
product, containing one or more Process Units. In SIGMA it is the **root** of a
generic process tree: a cell contains process units, and the whole tree is what a
user defines, simulates, and generates code for.
([Wikipedia](https://en.wikipedia.org/wiki/ISA-88))

### Process Unit
A collection of Equipment Modules and Control Modules that carries out one major
processing activity (for example, a reactor or a mixing unit). A Unit sits inside
a Process Cell and is where a process's phases execute.
([Wikipedia](https://en.wikipedia.org/wiki/ISA-88))

### Equipment Module (EM)
A functional grouping of Control Modules that performs a specific, coordinated
piece of equipment functionality (for example, a dosing module or a heating
module) as part of a Unit.
([Wikipedia](https://en.wikipedia.org/wiki/ISA-88))

### Control Module (CM)
The lowest level of the physical hierarchy: it manages a single device, sensor,
or actuator (real or virtual) and its associated control logic. Control Modules
are the leaves of the SIGMA process tree.
([Wikipedia](https://en.wikipedia.org/wiki/ISA-88))

---

## Control concepts

### Plant
In control theory, the combination of the process and its actuator — i.e. the
system to be controlled. More broadly, the physical installation (factory,
facility) where the automated process runs.
([Wikipedia](https://en.wikipedia.org/wiki/Plant_(control_theory)))

### System
An interconnected set of components working together as a unified whole. In
control theory the system comprises the plant, the controller, and the feedback
mechanisms needed for regulation.
([Wikipedia](https://en.wikipedia.org/wiki/System))

### Process
The operation or series of transformations performed on materials or energy that
the automation is designed to control (e.g. heating, mixing, filling).
([Wikipedia](https://en.wikipedia.org/wiki/Process_(engineering)))

### Controller
A device or algorithm that monitors a process variable, compares it to a desired
setpoint, and generates corrective control actions to drive the system toward the
target value.
([Wikipedia](https://en.wikipedia.org/wiki/Controller_(control_theory)))

### Regulator
A specialized controller whose objective is to hold a process variable at a
constant setpoint despite external disturbances, as opposed to tracking a
changing setpoint.
([Wikipedia](https://en.wikipedia.org/wiki/Regulator_(automatic_control)))

### PID
A **Proportional-Integral-Derivative** controller: a feedback control-loop
mechanism that continuously computes the error between a setpoint and a measured
process variable and applies a correction based on three terms — proportional
(present error), integral (accumulated past error), and derivative (predicted
future error). Widely used for continuous control of machines and processes.
([Wikipedia](https://en.wikipedia.org/wiki/PID_controller))

### Control loop
A control system with feedback: the deviation between setpoint and measured value
is used to drive a final control element so as to minimize the error.
([Wikipedia](https://en.wikipedia.org/wiki/Control_loop))

---

## Modeling formalisms

### State Machine
A finite-state machine is an abstract model that is in exactly one of a finite
number of **states** at any time and moves between states through **transitions**
triggered by specific inputs or **events**. In SIGMA it is one of the two ways to
express a process phase.
([Wikipedia](https://en.wikipedia.org/wiki/Finite-state_machine))

### Petri Net
A mathematical modeling language for distributed and concurrent systems, built
from **places** (circles), **transitions** (rectangles), and **tokens** (dots): a
transition fires when its input places hold enough tokens, moving tokens onward.
Well suited to modeling concurrent behavior, and the second way SIGMA expresses a
process phase.
([Wikipedia](https://en.wikipedia.org/wiki/Petri_net))

---

## Automation platform components

### PLC
A **Programmable Logic Controller**: an industrial, ruggedized computer adapted
for controlling manufacturing processes (assembly lines, machines, robotic
devices). It executes a control program repeatedly in scan cycles — reading
inputs, evaluating logic, and driving outputs — with high reliability and fault
diagnosis. SIGMA generates PLC software as one of its output artifacts.
([Wikipedia](https://en.wikipedia.org/wiki/Programmable_logic_controller))

### SCADA
**Supervisory Control And Data Acquisition**: a control-system architecture of
computers, networked communications, and graphical user interfaces for high-level
supervision of machines and processes. It monitors sensors and actuators through
PLCs or distributed control systems and lets operators supervise processes from a
central location. SIGMA generates SCADA artifacts (pages, tags, alarm
definitions).
([Wikipedia](https://en.wikipedia.org/wiki/SCADA))

### HMI
**Human-Machine Interface**: the interface through which a human operator
controls and monitors a machine or process, combining input hardware and output
displays. SIGMA includes a minimal HMI to check a generated project locally.
([Wikipedia](https://en.wikipedia.org/wiki/User_interface))

### OPC
**Open Platform Communications** (originally **OLE for Process Control**): a
series of standards and specifications for industrial telecommunication that
enable real-time data exchange between control devices and software from different
manufacturers, removing the need for custom per-device interfaces. SIGMA generates
OPC tag lists and can host a minimal OPC layer.
([Wikipedia](https://en.wikipedia.org/wiki/Open_Platform_Communications))

---

## Operations

### Alarm
An audible or visual notification that alerts an operator to an abnormal
condition — an equipment malfunction, a process deviation, or a value that is
about to exceed (or has exceeded) a design limit — and that requires operator
attention or response. In SIGMA, alarms are one of the event families that can
drive phase transitions (e.g. move to an abort state on an out-of-range
temperature).
([Wikipedia](https://en.wikipedia.org/wiki/Alarm_management))

---

## Sources

Definitions condensed from the following Wikipedia articles:

- [ANSI/ISA-95](https://en.wikipedia.org/wiki/ANSI/ISA-95)
- [ISA-88](https://en.wikipedia.org/wiki/ISA-88)
- [Plant (control theory)](https://en.wikipedia.org/wiki/Plant_(control_theory))
- [System](https://en.wikipedia.org/wiki/System)
- [Process (engineering)](https://en.wikipedia.org/wiki/Process_(engineering))
- [Controller (control theory)](https://en.wikipedia.org/wiki/Controller_(control_theory))
- [Regulator (automatic control)](https://en.wikipedia.org/wiki/Regulator_(automatic_control))
- [PID controller](https://en.wikipedia.org/wiki/PID_controller)
- [Control loop](https://en.wikipedia.org/wiki/Control_loop)
- [Finite-state machine](https://en.wikipedia.org/wiki/Finite-state_machine)
- [Petri net](https://en.wikipedia.org/wiki/Petri_net)
- [Programmable logic controller](https://en.wikipedia.org/wiki/Programmable_logic_controller)
- [SCADA](https://en.wikipedia.org/wiki/SCADA)
- [User interface (HMI)](https://en.wikipedia.org/wiki/User_interface)
- [Open Platform Communications](https://en.wikipedia.org/wiki/Open_Platform_Communications)
- [Alarm management](https://en.wikipedia.org/wiki/Alarm_management)
