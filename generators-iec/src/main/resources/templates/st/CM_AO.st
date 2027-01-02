(* SIGMA Control Module — CM_AO (Generic ISA-88 Analog Output)
   Generated once per controller by SIGMA M11b. Do not edit by hand. *)

(* ── Enumerated types ─────────────────────────────────────────────────────── *)

TYPE eDiagAlarmState :
(
    Diag_Inactive,
    Diag_Active
);
END_TYPE

TYPE eRangeAlarmState :
(
    Range_Inactive,
    Range_Active
);
END_TYPE

(* ── Data structure ───────────────────────────────────────────────────────── *)

TYPE CM_AO :
STRUCT
    (* 4.1 Configuration *)
    Config_Tag           : STRING  := '';
    Config_Desc          : STRING  := '';
    Config_ChannelAddr   : STRING  := '';
    Config_Unit          : STRING  := '';
    Config_Min           : REAL    := 0.0;
    Config_Max           : REAL    := 100.0;
    Config_MinOut        : REAL    := 0.0;
    Config_MaxOut        : REAL    := 100.0;
    Config_LinearScale   : BOOL    := TRUE;
    Config_AlmOn         : BOOL    := TRUE;
    Config_DiagInterlock : BOOL    := FALSE;
    Config_RangeInterlock : BOOL   := FALSE;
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
    Commands_EnableSimCmd  : BOOL  := FALSE;
    Commands_DisableSimCmd : BOOL  := FALSE;
    Commands_AlmAck        : BOOL  := FALSE;
    Commands_AlmClr        : BOOL  := FALSE;

    (* 4.4 Values *)
    Val_AutoIn           : REAL    := 0.0;  (* written by phase logic / parameters *)
    Val_ManIn            : REAL    := 0.0;
    Val_Sim              : REAL    := 0.0;
    Val_Interlock        : BOOL    := FALSE; (* set by generated interlock eval before FB call *)
    Val_Eff              : REAL    := 0.0;
    Val_Act              : REAL    := 0.0;  (* written to %Q by map_io after FB call *)

    (* 4.5 Faults *)
    Fault_AlmDiagCond    : BOOL    := FALSE;
    Fault_AlmRangeCond   : BOOL    := FALSE;
    Fault_AlmDiag        : BOOL    := FALSE;
    Fault_AlmRange       : BOOL    := FALSE;
    Fault_Alm            : BOOL    := FALSE;
    Fault_AlmNotAckd     : BOOL    := FALSE;
    Fault_AlmNotClr      : BOOL    := FALSE;
    Fault_AlmDiagLatched  : BOOL   := FALSE;
    Fault_AlmRangeLatched : BOOL   := FALSE;

    (* 4.6 Internal / retained *)
    Prev_EnableCmd       : BOOL    := FALSE;
    Prev_DisableCmd      : BOOL    := FALSE;
    Prev_EnableAutoCmd   : BOOL    := FALSE;
    Prev_EnableManCmd    : BOOL    := FALSE;
    Prev_EnableSimCmd    : BOOL    := FALSE;
    Prev_DisableSimCmd   : BOOL    := FALSE;
    Prev_AlmAck          : BOOL    := FALSE;
    Prev_AlmClr          : BOOL    := FALSE;
    Diag_State           : eDiagAlarmState  := Diag_Inactive;
    Range_State          : eRangeAlarmState := Range_Inactive;
END_STRUCT
END_TYPE

(* ── Processing function block ────────────────────────────────────────────── *)

FUNCTION_BLOCK FB_CM_AO
VAR_IN_OUT
    rec : CM_AO;
END_VAR
VAR
    (* edge flags — transient working values *)
    EnableEdge     : BOOL;
    DisableEdge    : BOOL;
    EnableAutoEdge : BOOL;
    EnableManEdge  : BOOL;
    EnableSimEdge  : BOOL;
    DisableSimEdge : BOOL;
    AckEdge        : BOOL;
    ClrEdge        : BOOL;
END_VAR

(* §7 Edge detection *)
EnableEdge     := rec.Commands_EnableCmd     AND NOT rec.Prev_EnableCmd;
DisableEdge    := rec.Commands_DisableCmd    AND NOT rec.Prev_DisableCmd;
EnableAutoEdge := rec.Commands_EnableAutoCmd AND NOT rec.Prev_EnableAutoCmd;
EnableManEdge  := rec.Commands_EnableManCmd  AND NOT rec.Prev_EnableManCmd;
EnableSimEdge  := rec.Commands_EnableSimCmd  AND NOT rec.Prev_EnableSimCmd;
DisableSimEdge := rec.Commands_DisableSimCmd AND NOT rec.Prev_DisableSimCmd;
AckEdge        := rec.Commands_AlmAck        AND NOT rec.Prev_AlmAck;
ClrEdge        := rec.Commands_AlmClr        AND NOT rec.Prev_AlmClr;

(* §8 Command processing *)
IF EnableEdge     THEN rec.Status_Enabled    := TRUE;  END_IF;
IF DisableEdge    THEN rec.Status_Enabled    := FALSE; END_IF;
IF EnableAutoEdge THEN rec.Status_Auto       := TRUE;  END_IF;
IF EnableManEdge  THEN rec.Status_Auto       := FALSE; END_IF;
IF EnableSimEdge  THEN rec.Status_SimEnabled := TRUE;  END_IF;
IF DisableSimEdge THEN rec.Status_SimEnabled := FALSE; END_IF;

(* §9.1 Effective value selection *)
IF NOT rec.Status_Enabled THEN
    rec.Val_Eff := 0.0;
ELSIF rec.Status_SimEnabled THEN
    rec.Val_Eff := rec.Val_Sim;
ELSIF rec.Status_Auto THEN
    rec.Val_Eff := rec.Val_AutoIn;
ELSE
    rec.Val_Eff := rec.Val_ManIn;
END_IF;

(* §9.2 Range alarm condition — on the value asked for, before the interlock *)
rec.Fault_AlmRangeCond := (rec.Val_Eff < rec.Config_Min) OR (rec.Val_Eff > rec.Config_Max);

(* §9.3 Interlock and scaling *)
IF (NOT rec.Status_Enabled) OR rec.Val_Interlock THEN
    rec.Val_Eff := 0.0;
    rec.Val_Act := 0.0; (* forced safe — bypasses the scaling *)
ELSIF rec.Config_LinearScale THEN
    rec.Val_Act := rec.Config_MinOut +
                   ((rec.Val_Eff - rec.Config_Min) *
                    (rec.Config_MaxOut - rec.Config_MinOut)) /
                   (rec.Config_Max - rec.Config_Min);
ELSIF (rec.Val_Eff <= 0.0) OR (rec.Config_Min <= 0.0) THEN  (* no logarithm: the low end *)
    rec.Val_Act := rec.Config_MinOut;
ELSE
    rec.Val_Act := rec.Config_MinOut +
                   ((LN(rec.Val_Eff) - LN(rec.Config_Min)) /
                    (LN(rec.Config_Max) - LN(rec.Config_Min))) *
                   (rec.Config_MaxOut - rec.Config_MinOut);
END_IF;

(* §10.1 Range alarm state machine *)
CASE rec.Range_State OF

    Range_Inactive:
        rec.Fault_AlmRange := FALSE;

        IF rec.Status_Enabled AND rec.Config_AlmOn AND rec.Fault_AlmRangeCond THEN
            rec.Range_State           := Range_Active;
            rec.Fault_AlmRange        := TRUE;
            rec.Fault_AlmNotAckd      := TRUE;
            rec.Fault_AlmNotClr       := TRUE;
            rec.Fault_AlmRangeLatched := TRUE;
        END_IF;

    Range_Active:
        rec.Fault_AlmRange := TRUE;

        IF NOT rec.Status_Enabled THEN
            rec.Range_State    := Range_Inactive;
            rec.Fault_AlmRange := FALSE;

        ELSIF NOT rec.Fault_AlmRangeCond THEN
            IF rec.Config_RangeInterlock THEN
                rec.Range_State := Range_Active;
            ELSIF ClrEdge THEN
                rec.Range_State           := Range_Inactive;
                rec.Fault_AlmRange        := FALSE;
                rec.Fault_AlmRangeLatched := FALSE;
                rec.Fault_AlmNotClr       := FALSE;
            ELSE
                rec.Range_State           := Range_Inactive;
                rec.Fault_AlmRange        := FALSE;
                rec.Fault_AlmRangeLatched := FALSE;
            END_IF;
        END_IF;

        IF AckEdge THEN rec.Fault_AlmNotAckd := FALSE; END_IF;

END_CASE;

(* §10.2 Diagnostic alarm state machine *)
CASE rec.Diag_State OF

    Diag_Inactive:
        rec.Fault_AlmDiag := FALSE;

        IF rec.Status_Enabled AND rec.Config_AlmOn AND rec.Fault_AlmDiagCond THEN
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

(* §11 Acknowledge and clear rules *)
IF AckEdge THEN rec.Fault_AlmNotAckd := FALSE; END_IF;

IF ClrEdge THEN
    IF NOT rec.Fault_AlmRangeCond THEN
        rec.Fault_AlmRangeLatched := FALSE;
        rec.Fault_AlmNotClr       := FALSE;
    END_IF;
    IF NOT rec.Fault_AlmDiagCond THEN
        rec.Fault_AlmDiagLatched := FALSE;
        rec.Fault_AlmNotClr      := FALSE;
    END_IF;
END_IF;

(* §12 Overall fault output *)
IF NOT rec.Status_Enabled THEN
    rec.Fault_Alm := FALSE;
ELSE
    rec.Fault_Alm := rec.Fault_AlmDiag OR rec.Fault_AlmRange;
END_IF;

(* §7 Store Prev_* for next scan *)
rec.Prev_EnableCmd     := rec.Commands_EnableCmd;
rec.Prev_DisableCmd    := rec.Commands_DisableCmd;
rec.Prev_EnableAutoCmd := rec.Commands_EnableAutoCmd;
rec.Prev_EnableManCmd  := rec.Commands_EnableManCmd;
rec.Prev_EnableSimCmd  := rec.Commands_EnableSimCmd;
rec.Prev_DisableSimCmd := rec.Commands_DisableSimCmd;
rec.Prev_AlmAck        := rec.Commands_AlmAck;
rec.Prev_AlmClr        := rec.Commands_AlmClr;

END_FUNCTION_BLOCK
