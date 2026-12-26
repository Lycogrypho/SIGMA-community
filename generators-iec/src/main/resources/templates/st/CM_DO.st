(* SIGMA Control Module — CM_DO (Generic ISA-88 Digital Output)
   Generated once per controller by SIGMA M11a. Do not edit by hand. *)

(* ── Enumerated types ─────────────────────────────────────────────────────── *)

TYPE eDiagAlarmState :
(
    Diag_Inactive,
    Diag_Active
);
END_TYPE

(* ── Data structure ───────────────────────────────────────────────────────── *)

TYPE CM_DO :
STRUCT
    (* 4.1 Configuration *)
    Config_Tag           : STRING  := '';
    Config_Desc          : STRING  := '';
    Config_ChannelAddr   : STRING  := '';
    Config_Unit          : STRING  := '';
    Config_Invert        : BOOL    := FALSE;
    Config_AlmOn         : BOOL    := TRUE;
    Config_DiagInterlock : BOOL    := FALSE;
    Config_AlmClass      : INT     := 1;

    (* 4.2 Status *)
    Status_Enabled       : BOOL    := FALSE;
    Status_Auto          : BOOL    := FALSE;
    Status_SimEnabled    : BOOL    := FALSE;

    (* 4.3 Commands — all edge-triggered *)
    Commands_EnableCmd     : BOOL  := FALSE;
    Commands_DisableCmd    : BOOL  := FALSE;
    Commands_EnableAutoCmd : BOOL  := FALSE;
    Commands_EnableManCmd  : BOOL  := FALSE;
    Commands_AutoIn        : BOOL  := FALSE;
    Commands_ManIn         : BOOL  := FALSE;
    Commands_AlmAck        : BOOL  := FALSE;
    Commands_AlmClr        : BOOL  := FALSE;

    (* 4.4 Values *)
    Val_AutoIn           : BOOL    := FALSE;
    Val_ManIn            : BOOL    := FALSE;
    Val_Sim              : BOOL    := FALSE;
    Val_Interlock        : BOOL    := FALSE; (* set by generated interlock eval before FB call *)
    Val_Eff              : BOOL    := FALSE;
    Val_Act              : BOOL    := FALSE; (* written to %Q by map_io after FB call *)

    (* 4.5 Faults *)
    Fault_AlmDiagCond    : BOOL    := FALSE; (* external diagnostic input via map_io *)
    Fault_AlmMismatchCond: BOOL    := FALSE;
    Fault_AlmDiag        : BOOL    := FALSE;
    Fault_Alm            : BOOL    := FALSE;
    Fault_AlmNotAckd     : BOOL    := FALSE;
    Fault_AlmNotClr      : BOOL    := FALSE;
    Fault_AlmDiagLatched : BOOL    := FALSE;

    (* 4.6 Internal / retained *)
    Prev_EnableCmd       : BOOL    := FALSE;
    Prev_DisableCmd      : BOOL    := FALSE;
    Prev_EnableAutoCmd   : BOOL    := FALSE;
    Prev_EnableManCmd    : BOOL    := FALSE;
    Prev_AutoIn          : BOOL    := FALSE;
    Prev_ManIn           : BOOL    := FALSE;
    Prev_AlmAck          : BOOL    := FALSE;
    Prev_AlmClr          : BOOL    := FALSE;
    Diag_State           : eDiagAlarmState := Diag_Inactive;
END_STRUCT
END_TYPE

(* ── Processing function block ────────────────────────────────────────────── *)

FUNCTION_BLOCK FB_CM_DO
VAR_IN_OUT
    rec : CM_DO; (* the control-module record — single source of truth *)
END_VAR
VAR
    EnableEdge     : BOOL;
    DisableEdge    : BOOL;
    EnableAutoEdge : BOOL;
    EnableManEdge  : BOOL;
    AutoInEdge     : BOOL;
    ManInEdge      : BOOL;
    AckEdge        : BOOL;
    ClrEdge        : BOOL;
END_VAR

(* §7 Edge detection *)
EnableEdge     := rec.Commands_EnableCmd     AND NOT rec.Prev_EnableCmd;
DisableEdge    := rec.Commands_DisableCmd    AND NOT rec.Prev_DisableCmd;
EnableAutoEdge := rec.Commands_EnableAutoCmd AND NOT rec.Prev_EnableAutoCmd;
EnableManEdge  := rec.Commands_EnableManCmd  AND NOT rec.Prev_EnableManCmd;
AutoInEdge     := rec.Commands_AutoIn        AND NOT rec.Prev_AutoIn;
ManInEdge      := rec.Commands_ManIn         AND NOT rec.Prev_ManIn;
AckEdge        := rec.Commands_AlmAck        AND NOT rec.Prev_AlmAck;
ClrEdge        := rec.Commands_AlmClr        AND NOT rec.Prev_AlmClr;

(* §8 Command processing *)
IF EnableEdge     THEN rec.Status_Enabled := TRUE;  END_IF;
IF DisableEdge    THEN rec.Status_Enabled := FALSE; END_IF;
IF EnableAutoEdge THEN rec.Status_Auto    := TRUE;  END_IF;
IF EnableManEdge  THEN rec.Status_Auto    := FALSE; END_IF;

(* §9.1 Auto/manual latching and mismatch *)
IF AutoInEdge THEN rec.Val_AutoIn := TRUE;  END_IF;
IF ManInEdge  THEN rec.Val_ManIn  := TRUE;  END_IF;
IF NOT rec.Commands_AutoIn THEN rec.Val_AutoIn := FALSE; END_IF;
IF NOT rec.Commands_ManIn  THEN rec.Val_ManIn  := FALSE; END_IF;

rec.Fault_AlmMismatchCond := rec.Commands_AutoIn AND rec.Commands_ManIn;

(* §9.2 Output selection: disabled/interlock > sim > auto > manual, then invert *)
IF (NOT rec.Status_Enabled) OR rec.Val_Interlock THEN
    rec.Val_Eff := FALSE;
    rec.Val_Act := FALSE; (* forced safe — de-energised, bypasses Config_Invert *)
ELSE
    IF    rec.Status_SimEnabled THEN rec.Val_Eff := rec.Val_Sim;
    ELSIF rec.Status_Auto       THEN rec.Val_Eff := rec.Val_AutoIn;
    ELSE                             rec.Val_Eff := rec.Val_ManIn;
    END_IF;

    IF rec.Config_Invert THEN rec.Val_Act := NOT rec.Val_Eff;
    ELSE                      rec.Val_Act := rec.Val_Eff;
    END_IF;
END_IF;

(* §10 Diagnostic alarm state machine *)
CASE rec.Diag_State OF

    Diag_Inactive:
        rec.Fault_AlmDiag := FALSE;

        IF rec.Status_Enabled AND rec.Config_AlmOn
           AND (rec.Fault_AlmDiagCond OR rec.Fault_AlmMismatchCond) THEN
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

        ELSIF NOT (rec.Fault_AlmDiagCond OR rec.Fault_AlmMismatchCond) THEN
            IF rec.Config_DiagInterlock THEN
                rec.Diag_State := Diag_Active; (* latched until condition clears *)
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

(* §11 Acknowledge and clear — both edge-triggered *)
IF AckEdge THEN rec.Fault_AlmNotAckd := FALSE; END_IF;

IF ClrEdge THEN
    IF NOT (rec.Fault_AlmDiagCond OR rec.Fault_AlmMismatchCond) THEN
        rec.Fault_AlmDiagLatched := FALSE;
        rec.Fault_AlmNotClr      := FALSE;
    END_IF;
END_IF;

(* §12 Overall fault *)
IF NOT rec.Status_Enabled THEN
    rec.Fault_Alm := FALSE;
ELSE
    rec.Fault_Alm := rec.Fault_AlmDiag;
END_IF;

(* §7 Store previous values for next-scan edge detection *)
rec.Prev_EnableCmd     := rec.Commands_EnableCmd;
rec.Prev_DisableCmd    := rec.Commands_DisableCmd;
rec.Prev_EnableAutoCmd := rec.Commands_EnableAutoCmd;
rec.Prev_EnableManCmd  := rec.Commands_EnableManCmd;
rec.Prev_AutoIn        := rec.Commands_AutoIn;
rec.Prev_ManIn         := rec.Commands_ManIn;
rec.Prev_AlmAck        := rec.Commands_AlmAck;
rec.Prev_AlmClr        := rec.Commands_AlmClr;

END_FUNCTION_BLOCK
