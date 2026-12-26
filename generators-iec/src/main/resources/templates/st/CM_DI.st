(* SIGMA Control Module — CM_DI (Generic ISA-88 Digital Input)
   Generated once per controller by SIGMA M11a. Do not edit by hand. *)

(* ── Enumerated types ─────────────────────────────────────────────────────── *)

TYPE eIOAlarmState :
(
    IO_Inactive,
    IO_Pending,
    IO_ActiveUnacked,
    IO_ActiveAcked,
    IO_Interlocked,
    IO_ResetPending
);
END_TYPE

TYPE eDiagAlarmState :
(
    Diag_Inactive,
    Diag_Active
);
END_TYPE

(* ── Data structure ───────────────────────────────────────────────────────── *)

TYPE CM_DI :
STRUCT
    (* 4.1 Configuration *)
    Config_Tag           : STRING  := '';
    Config_Desc          : STRING  := '';
    Config_ChannelAddr   : STRING  := '';
    Config_Unit          : STRING  := '';
    Config_Invert        : BOOL    := FALSE;
    Config_AlmTOut       : TIME    := T#0s;
    Config_AlmOn         : BOOL    := TRUE;
    Config_AlmPersist    : BOOL    := FALSE;
    Config_AlmInterlock  : BOOL    := FALSE;
    Config_DiagInterlock : BOOL    := FALSE;
    Config_AlmClass      : INT     := 1;

    (* 4.2 Status *)
    Status_Enabled       : BOOL    := FALSE;
    Status_SimEnabled    : BOOL    := FALSE;
    Status_AlmEnabled    : BOOL    := FALSE;

    (* 4.3 Commands — all edge-triggered *)
    Commands_EnableCmd     : BOOL  := FALSE;
    Commands_DisableCmd    : BOOL  := FALSE;
    Commands_EnableSimCmd  : BOOL  := FALSE;
    Commands_DisableSimCmd : BOOL  := FALSE;
    Commands_EnableAlmCmd  : BOOL  := FALSE;
    Commands_DisableAlmCmd : BOOL  := FALSE;
    Commands_AlmAck        : BOOL  := FALSE;
    Commands_AlmClr        : BOOL  := FALSE;

    (* 4.4 Values *)
    Val_Raw              : BOOL    := FALSE;  (* %I -> record, written by map_io before FB call *)
    Val_Sim              : BOOL    := FALSE;
    Val_Eff              : BOOL    := FALSE;
    Val_Act              : BOOL    := FALSE;  (* read by conditions / phase logic *)

    (* 4.5 Faults *)
    Fault_AlmCond        : BOOL    := FALSE;
    Fault_AlmDiagCond    : BOOL    := FALSE;
    Fault_AlmIO          : BOOL    := FALSE;
    Fault_AlmDiag        : BOOL    := FALSE;
    Fault_Alm            : BOOL    := FALSE;
    Fault_AlmTmr         : TIME    := T#0s;
    Fault_AlmNotAckd     : BOOL    := FALSE;
    Fault_AlmNotClr      : BOOL    := FALSE;
    Fault_AlmDiagLatched : BOOL    := FALSE;

    (* 4.6 Internal / retained *)
    Prev_EnableCmd       : BOOL    := FALSE;
    Prev_DisableCmd      : BOOL    := FALSE;
    Prev_EnableSimCmd    : BOOL    := FALSE;
    Prev_DisableSimCmd   : BOOL    := FALSE;
    Prev_EnableAlmCmd    : BOOL    := FALSE;
    Prev_DisableAlmCmd   : BOOL    := FALSE;
    Prev_AlmAck          : BOOL    := FALSE;
    Prev_AlmClr          : BOOL    := FALSE;
    IO_State             : eIOAlarmState   := IO_Inactive;
    Diag_State           : eDiagAlarmState := Diag_Inactive;
END_STRUCT
END_TYPE

(* ── Processing function block ────────────────────────────────────────────── *)

FUNCTION_BLOCK FB_CM_DI
VAR_IN_OUT
    rec : CM_DI;
END_VAR
VAR_INPUT
    Tick_1s : BOOL;     (* project-global 1 s tick (alarm-timeout accumulator) *)
END_VAR
VAR
    (* edge flags — transient working values *)
    EnableEdge     : BOOL;
    DisableEdge    : BOOL;
    EnableSimEdge  : BOOL;
    DisableSimEdge : BOOL;
    EnableAlmEdge  : BOOL;
    DisableAlmEdge : BOOL;
    AckEdge        : BOOL;
    ClrEdge        : BOOL;
    (* derived conditions — transient *)
    IO_AlarmCond   : BOOL;
    IO_TimedOut    : BOOL;
END_VAR

(* §7 Edge detection *)
EnableEdge     := rec.Commands_EnableCmd     AND NOT rec.Prev_EnableCmd;
DisableEdge    := rec.Commands_DisableCmd    AND NOT rec.Prev_DisableCmd;
EnableSimEdge  := rec.Commands_EnableSimCmd  AND NOT rec.Prev_EnableSimCmd;
DisableSimEdge := rec.Commands_DisableSimCmd AND NOT rec.Prev_DisableSimCmd;
EnableAlmEdge  := rec.Commands_EnableAlmCmd  AND NOT rec.Prev_EnableAlmCmd;
DisableAlmEdge := rec.Commands_DisableAlmCmd AND NOT rec.Prev_DisableAlmCmd;
AckEdge        := rec.Commands_AlmAck        AND NOT rec.Prev_AlmAck;
ClrEdge        := rec.Commands_AlmClr        AND NOT rec.Prev_AlmClr;

(* §8 Command processing *)
IF EnableEdge     THEN rec.Status_Enabled    := TRUE;  END_IF;
IF DisableEdge    THEN rec.Status_Enabled    := FALSE; END_IF;
IF EnableSimEdge  THEN rec.Status_SimEnabled := TRUE;  END_IF;
IF DisableSimEdge THEN rec.Status_SimEnabled := FALSE; END_IF;
IF EnableAlmEdge  THEN rec.Status_AlmEnabled := TRUE;  END_IF;
IF DisableAlmEdge THEN rec.Status_AlmEnabled := FALSE; END_IF;

(* §9 Value processing *)
IF NOT rec.Status_Enabled THEN
    rec.Val_Eff := FALSE;
ELSIF rec.Status_SimEnabled THEN
    rec.Val_Eff := rec.Val_Sim;
ELSE
    rec.Val_Eff := rec.Val_Raw XOR rec.Config_Invert;
END_IF;

rec.Val_Act := rec.Val_Eff;

(* §10.1 I/O alarm conditions *)
IO_AlarmCond := rec.Status_Enabled AND rec.Status_AlmEnabled AND rec.Config_AlmOn AND rec.Fault_AlmCond;
IO_TimedOut  := (rec.Fault_AlmTmr >= rec.Config_AlmTOut);

(* §10.2 Timer — increments on Tick_1s while alarm condition holds; resets otherwise *)
IF NOT rec.Status_Enabled THEN
    rec.Fault_AlmTmr := T#0s;
ELSIF IO_AlarmCond THEN
    IF Tick_1s THEN
        rec.Fault_AlmTmr := rec.Fault_AlmTmr + T#1s;
    END_IF;
ELSE
    rec.Fault_AlmTmr := T#0s;
END_IF;

(* §10.3 I/O alarm state machine *)
CASE rec.IO_State OF

    IO_Inactive:
        rec.Fault_AlmIO := FALSE;

        IF NOT rec.Status_Enabled THEN
            rec.Fault_AlmNotAckd := FALSE;
            rec.Fault_AlmNotClr  := FALSE;

        ELSIF rec.Status_AlmEnabled AND rec.Config_AlmOn AND rec.Fault_AlmCond THEN
            rec.Fault_AlmNotAckd := TRUE;
            rec.Fault_AlmNotClr  := TRUE;

            IF IO_TimedOut THEN
                rec.IO_State    := IO_ActiveUnacked;
                rec.Fault_AlmIO := TRUE;
            ELSE
                rec.IO_State := IO_Pending;
            END_IF;
        END_IF;

    IO_Pending:
        rec.Fault_AlmIO := FALSE;

        IF NOT rec.Status_Enabled THEN
            rec.IO_State     := IO_Inactive;
            rec.Fault_AlmTmr := T#0s;

        ELSIF NOT rec.Status_AlmEnabled OR NOT rec.Config_AlmOn THEN
            rec.IO_State := IO_Pending;

        ELSIF NOT rec.Fault_AlmCond THEN
            rec.IO_State     := IO_Inactive;
            rec.Fault_AlmTmr := T#0s;

        ELSIF IO_TimedOut THEN
            rec.IO_State         := IO_ActiveUnacked;
            rec.Fault_AlmIO      := TRUE;
            rec.Fault_AlmNotAckd := TRUE;
            rec.Fault_AlmNotClr  := TRUE;
        END_IF;

    IO_ActiveUnacked:
        rec.Fault_AlmIO := TRUE;

        IF AckEdge AND rec.Fault_AlmCond AND NOT rec.Config_AlmInterlock THEN
            rec.Fault_AlmNotAckd := FALSE;
            rec.IO_State         := IO_ActiveAcked;
        END_IF;

        IF NOT rec.Fault_AlmCond THEN
            IF rec.Config_AlmPersist OR rec.Config_AlmInterlock THEN
                rec.IO_State := IO_ResetPending;
            ELSE
                rec.IO_State        := IO_Inactive;
                rec.Fault_AlmIO     := FALSE;
                rec.Fault_AlmNotClr := FALSE;
            END_IF;
        END_IF;

    IO_ActiveAcked:
        rec.Fault_AlmIO      := TRUE;
        rec.Fault_AlmNotAckd := FALSE;

        IF NOT rec.Fault_AlmCond THEN
            IF rec.Config_AlmPersist OR rec.Config_AlmInterlock THEN
                rec.IO_State := IO_ResetPending;
            ELSIF ClrEdge THEN
                rec.Fault_AlmNotClr := FALSE;
                rec.IO_State        := IO_Inactive;
                rec.Fault_AlmIO     := FALSE;
            ELSE
                rec.IO_State        := IO_Inactive;
                rec.Fault_AlmIO     := FALSE;
                rec.Fault_AlmNotClr := FALSE;
            END_IF;
        END_IF;

    IO_Interlocked:
        rec.Fault_AlmIO := TRUE;

        IF ClrEdge AND NOT rec.Fault_AlmCond THEN
            rec.Fault_AlmNotClr := FALSE;
            rec.IO_State        := IO_Inactive;
            rec.Fault_AlmIO     := FALSE;
        END_IF;

    IO_ResetPending:
        rec.Fault_AlmIO := TRUE;

        IF rec.Fault_AlmCond THEN
            IF IO_TimedOut THEN
                rec.IO_State := IO_ActiveUnacked;
            ELSE
                rec.IO_State := IO_Pending;
            END_IF;

        ELSIF ClrEdge THEN
            rec.Fault_AlmNotClr := FALSE;
            rec.IO_State        := IO_Inactive;
            rec.Fault_AlmIO     := FALSE;

        ELSE
            rec.IO_State := IO_ResetPending;
        END_IF;

END_CASE;

(* §11 Diagnostic alarm state machine *)
CASE rec.Diag_State OF

    Diag_Inactive:
        rec.Fault_AlmDiag := FALSE;

        IF rec.Status_Enabled AND rec.Fault_AlmDiagCond THEN
            rec.Diag_State           := Diag_Active;
            rec.Fault_AlmDiag        := TRUE;
            rec.Fault_AlmNotAckd     := TRUE;
            rec.Fault_AlmNotClr      := TRUE;
            rec.Fault_AlmDiagLatched := TRUE;
        END_IF;

    Diag_Active:
        rec.Fault_AlmDiag := TRUE;

        IF NOT rec.Status_Enabled THEN
            rec.Diag_State    := Diag_Inactive;
            rec.Fault_AlmDiag := FALSE;

        ELSIF NOT rec.Fault_AlmDiagCond THEN
            IF rec.Config_DiagInterlock THEN
                rec.Diag_State := Diag_Active;
            ELSIF ClrEdge THEN
                rec.Diag_State           := Diag_Inactive;
                rec.Fault_AlmDiag        := FALSE;
                rec.Fault_AlmDiagLatched := FALSE;
                rec.Fault_AlmNotClr      := FALSE;
            ELSE
                rec.Diag_State           := Diag_Inactive;
                rec.Fault_AlmDiag        := FALSE;
                rec.Fault_AlmDiagLatched := FALSE;
            END_IF;
        END_IF;

        IF AckEdge THEN rec.Fault_AlmNotAckd := FALSE; END_IF;

END_CASE;

(* §12 Overall fault output *)
IF NOT rec.Status_Enabled THEN
    rec.Fault_Alm := FALSE;
ELSE
    rec.Fault_Alm := rec.Fault_AlmIO OR rec.Fault_AlmDiag;
END_IF;

(* §7 Store Prev_* for next scan *)
rec.Prev_EnableCmd     := rec.Commands_EnableCmd;
rec.Prev_DisableCmd    := rec.Commands_DisableCmd;
rec.Prev_EnableSimCmd  := rec.Commands_EnableSimCmd;
rec.Prev_DisableSimCmd := rec.Commands_DisableSimCmd;
rec.Prev_EnableAlmCmd  := rec.Commands_EnableAlmCmd;
rec.Prev_DisableAlmCmd := rec.Commands_DisableAlmCmd;
rec.Prev_AlmAck        := rec.Commands_AlmAck;
rec.Prev_AlmClr        := rec.Commands_AlmClr;

END_FUNCTION_BLOCK
