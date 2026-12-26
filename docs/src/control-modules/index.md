---
title: Control modules
nav_order: 11
has_children: true
---

<img src="../logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# Control modules

A control module (CM) is the lowest level of the ISA-88 hierarchy: one field device or one
internal accumulator, with a fixed record and one function block per backend. Each page below
is both the generators' blueprint and the commissioning engineer's reference for its type.

| Type | Name | Channel |
|---|---|---|
| [CM_DI](CM_DI.md) | Digital input | Input |
| [CM_DO](CM_DO.md) | Digital output | Output |
| [CM_AI](CM_AI.md) | Analog input | Input, REAL |
| [CM_AO](CM_AO.md) | Analog output | Output, REAL |
| [CM_RunHour](CM_RunHour.md) | Operating-hours meter | Internal |
| [CM_Totalizer](CM_Totalizer.md) | Flow totalizer | Internal |
| [CM_Counter](CM_Counter.md) | Event counter | Internal |
| [CM_AC](CM_AC.md) | Advanced controller, run by an ACA | Internal |

The composite types (`CM_V2S`, `CM_CV`, `CM_M2S`, `CM_MFD`) have no specification yet
(SIGMA F_0076). The DSL builders and the type table are in the [cheat sheet](../cheatsheet.md).
