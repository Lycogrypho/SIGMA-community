---
title: Runbooks
nav_order: 12
has_children: true
---

<img src="../logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />

# Deployment runbooks

Manual procedures for taking generated code onto a soft PLC and checking it against the
simulation. Each is a checklist a commissioning engineer follows once per target, not
something SIGMA automates.

| Runbook | Target | Generated with |
|---|---|---|
| [OpenPLC](openplc-runbook.md) | OpenPLC Runtime 3, reached over OPC UA | Structured Text |
| [CODESYS](codesys-runbook.md) | CODESYS Control 3.5, reached over OPC UA or Modbus TCP | Structured Text |

What each backend generates is described in [Code generation](../generation.md); the HMI's
connection to a live soft PLC, `sigma-comm`'s `OpcValueSource`, in [OPC UA and the HMI](../opc-hmi.md).
