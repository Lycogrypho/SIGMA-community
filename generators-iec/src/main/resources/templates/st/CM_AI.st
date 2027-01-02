(* SIGMA Control Module — CM_AI (Generic ISA-88 Analog Input)
   Generated once per controller by SIGMA M11b. Do not edit by hand. *)

(* ── Enumerated types ─────────────────────────────────────────────────────── *)

TYPE eACMAlarmState :
(
    Al_Inactive,
    Al_Delay,
    Al_Active
);
END_TYPE

(* ── Data structure ───────────────────────────────────────────────────────── *)

TYPE CM_AI :
STRUCT
    (* 4.1 Configuration *)
    Config_Tag          : STRING  := '';
    Config_Desc         : STRING  := '';
    Config_ChannelAddr  : STRING  := '';
    Config_Unit         : STRING  := '';
    Config_MinRaw       : REAL    := 0.0;
    Config_MaxRaw       : REAL    := 100.0;
    Config_MinAct       : REAL    := 0.0;
    Config_MaxAct       : REAL    := 100.0;
    Config_LinearScale  : BOOL    := TRUE;
    Config_AlmOn        : BOOL    := TRUE;
    Config_AlmClass     : INT     := 1;
    Config_LL           : REAL    := 0.0;
    Config_L            : REAL    := 10.0;
    Config_H            : REAL    := 90.0;
    Config_HH           : REAL    := 100.0;
    Config_LLDelay      : UINT    := 0;
    Config_LDelay       : UINT    := 0;
    Config_HDelay       : UINT    := 0;
    Config_HHDelay      : UINT    := 0;
    Config_LLDeadband   : REAL    := 0.0;
    Config_LDeadband    : REAL    := 0.0;
    Config_HDeadband    : REAL    := 0.0;
    Config_HHDeadband   : REAL    := 0.0;
    Config_Enable_LL    : BOOL    := TRUE;
    Config_Enable_L     : BOOL    := TRUE;
    Config_Enable_H     : BOOL    := TRUE;
    Config_Enable_HH    : BOOL    := TRUE;
    Config_LLInterlock  : BOOL    := FALSE;
    Config_LInterlock   : BOOL    := FALSE;
    Config_HInterlock   : BOOL    := FALSE;
    Config_HHInterlock  : BOOL    := FALSE;

    (* 4.2 Status *)
    Status_Enabled      : BOOL    := FALSE;
    Status_SimEnabled   : BOOL    := FALSE;

    (* 4.3 Commands — all edge-triggered *)
    Commands_EnableCmd     : BOOL  := FALSE;
    Commands_DisableCmd    : BOOL  := FALSE;
    Commands_EnableSimCmd  : BOOL  := FALSE;
    Commands_DisableSimCmd : BOOL  := FALSE;
    Commands_AlmAck        : BOOL  := FALSE;
    Commands_AlmClr        : BOOL  := FALSE;

    (* 4.4 Values *)
    Val_Raw             : REAL    := 0.0;  (* %I -> record, written by map_io before FB call *)
    Val_Sim             : REAL    := 0.0;
    Val_Eff             : REAL    := 0.0;
    Val_Act             : REAL    := 0.0;  (* read by conditions / phase logic *)

    (* 4.5 Faults *)
    Fault_AlmLLCond     : BOOL    := FALSE;
    Fault_AlmLCond      : BOOL    := FALSE;
    Fault_AlmHCond      : BOOL    := FALSE;
    Fault_AlmHHCond     : BOOL    := FALSE;
    Fault_AlmLL         : BOOL    := FALSE;
    Fault_AlmL          : BOOL    := FALSE;
    Fault_AlmH          : BOOL    := FALSE;
    Fault_AlmHH         : BOOL    := FALSE;
    Fault_Alm           : BOOL    := FALSE;
    Fault_AlmNotAckd    : BOOL    := FALSE;
    Fault_AlmNotClr     : BOOL    := FALSE;
    Fault_AlmLLLatched  : BOOL    := FALSE;
    Fault_AlmLLatched   : BOOL    := FALSE;
    Fault_AlmHLatched   : BOOL    := FALSE;
    Fault_AlmHHLatched  : BOOL    := FALSE;

    (* 4.6 Internal / retained *)
    Prev_EnableCmd      : BOOL    := FALSE;
    Prev_DisableCmd     : BOOL    := FALSE;
    Prev_EnableSimCmd   : BOOL    := FALSE;
    Prev_DisableSimCmd  : BOOL    := FALSE;
    Prev_AlmAck         : BOOL    := FALSE;
    Prev_AlmClr         : BOOL    := FALSE;
    LL_State            : eACMAlarmState := Al_Inactive;
    L_State             : eACMAlarmState := Al_Inactive;
    H_State             : eACMAlarmState := Al_Inactive;
    HH_State            : eACMAlarmState := Al_Inactive;
    LL_Timer            : UINT    := 0;
    L_Timer             : UINT    := 0;
    H_Timer             : UINT    := 0;
    HH_Timer            : UINT    := 0;
END_STRUCT
END_TYPE

(* ── Processing function block ────────────────────────────────────────────── *)

FUNCTION_BLOCK FB_CM_AI
VAR_IN_OUT
    rec : CM_AI;
END_VAR
VAR_INPUT
    Tick_1s : BOOL;     (* project-global 1-second tick (alarm delay counters) *)
END_VAR
VAR
    (* edge flags — transient working values *)
    EnableEdge     : BOOL;
    DisableEdge    : BOOL;
    EnableSimEdge  : BOOL;
    DisableSimEdge : BOOL;
    AckEdge        : BOOL;
    ClrEdge        : BOOL;
END_VAR

(* §7 Edge detection *)
EnableEdge     := rec.Commands_EnableCmd     AND NOT rec.Prev_EnableCmd;
DisableEdge    := rec.Commands_DisableCmd    AND NOT rec.Prev_DisableCmd;
EnableSimEdge  := rec.Commands_EnableSimCmd  AND NOT rec.Prev_EnableSimCmd;
DisableSimEdge := rec.Commands_DisableSimCmd AND NOT rec.Prev_DisableSimCmd;
AckEdge        := rec.Commands_AlmAck        AND NOT rec.Prev_AlmAck;
ClrEdge        := rec.Commands_AlmClr        AND NOT rec.Prev_AlmClr;

(* §8 Command processing *)
IF EnableEdge     THEN rec.Status_Enabled    := TRUE;  END_IF;
IF DisableEdge    THEN rec.Status_Enabled    := FALSE; END_IF;
IF EnableSimEdge  THEN rec.Status_SimEnabled := TRUE;  END_IF;
IF DisableSimEdge THEN rec.Status_SimEnabled := FALSE; END_IF;

(* §9.1 Effective value selection *)
IF NOT rec.Status_Enabled THEN
    rec.Val_Eff := 0.0;
ELSIF rec.Status_SimEnabled THEN
    rec.Val_Eff := rec.Val_Sim;
ELSE
    rec.Val_Eff := rec.Val_Raw;
END_IF;

(* §9.2 Scaling *)
IF NOT rec.Status_Enabled THEN
    rec.Val_Act := 0.0;
ELSIF rec.Config_LinearScale THEN
    rec.Val_Act := rec.Config_MinAct +
                   ((rec.Val_Eff - rec.Config_MinRaw) *
                    (rec.Config_MaxAct - rec.Config_MinAct)) /
                   (rec.Config_MaxRaw - rec.Config_MinRaw);
ELSIF (rec.Val_Eff <= 0.0) OR (rec.Config_MinRaw <= 0.0) THEN  (* no logarithm: the low end *)
    rec.Val_Act := rec.Config_MinAct;
ELSE
    rec.Val_Act := rec.Config_MinAct +
                   ((LN(rec.Val_Eff) - LN(rec.Config_MinRaw)) /
                    (LN(rec.Config_MaxRaw) - LN(rec.Config_MinRaw))) *
                   (rec.Config_MaxAct - rec.Config_MinAct);
END_IF;

(* §9.3 Threshold alarm conditions *)
rec.Fault_AlmLLCond := rec.Val_Act <= rec.Config_LL;
rec.Fault_AlmLCond  := rec.Val_Act <= rec.Config_L;
rec.Fault_AlmHCond  := rec.Val_Act >= rec.Config_H;
rec.Fault_AlmHHCond := rec.Val_Act >= rec.Config_HH;

(* §10.1 LL alarm state machine — low-limit, clear above threshold + deadband *)
CASE rec.LL_State OF

    Al_Inactive:
        rec.Fault_AlmLL := FALSE;

        IF rec.Status_Enabled AND rec.Config_AlmOn
           AND rec.Config_Enable_LL AND rec.Fault_AlmLLCond THEN
            rec.LL_State := Al_Delay;
            rec.LL_Timer := 0;
        END_IF;

    Al_Delay:
        rec.Fault_AlmLL := FALSE;

        IF NOT (rec.Status_Enabled AND rec.Config_AlmOn
                AND rec.Config_Enable_LL AND rec.Fault_AlmLLCond) THEN
            rec.LL_State := Al_Inactive;
            rec.LL_Timer := 0;

        ELSIF Tick_1s THEN
            rec.LL_Timer := rec.LL_Timer + 1;
            IF rec.LL_Timer >= rec.Config_LLDelay THEN
                rec.LL_State           := Al_Active;
                rec.Fault_AlmLL        := TRUE;
                rec.Fault_AlmNotAckd   := TRUE;
                rec.Fault_AlmLLLatched := TRUE;
            END_IF;
        END_IF;

    Al_Active:
        rec.Fault_AlmLL := TRUE;

        IF NOT rec.Status_Enabled THEN
            rec.LL_State   := Al_Inactive;
            rec.Fault_AlmLL := FALSE;

        ELSIF rec.Val_Act > (rec.Config_LL + rec.Config_LLDeadband) THEN
            IF rec.Config_LLInterlock THEN
                IF ClrEdge THEN
                    rec.LL_State           := Al_Inactive;
                    rec.Fault_AlmLL        := FALSE;
                    rec.Fault_AlmLLLatched := FALSE;
                END_IF;
            ELSE
                rec.LL_State           := Al_Inactive;
                rec.Fault_AlmLL        := FALSE;
                rec.Fault_AlmLLLatched := FALSE;
            END_IF;
        END_IF;

        IF AckEdge THEN rec.Fault_AlmNotAckd := FALSE; END_IF;

END_CASE;

(* §10.2 L alarm state machine — low-limit, clear above threshold + deadband *)
CASE rec.L_State OF

    Al_Inactive:
        rec.Fault_AlmL := FALSE;

        IF rec.Status_Enabled AND rec.Config_AlmOn
           AND rec.Config_Enable_L AND rec.Fault_AlmLCond THEN
            rec.L_State := Al_Delay;
            rec.L_Timer := 0;
        END_IF;

    Al_Delay:
        rec.Fault_AlmL := FALSE;

        IF NOT (rec.Status_Enabled AND rec.Config_AlmOn
                AND rec.Config_Enable_L AND rec.Fault_AlmLCond) THEN
            rec.L_State := Al_Inactive;
            rec.L_Timer := 0;

        ELSIF Tick_1s THEN
            rec.L_Timer := rec.L_Timer + 1;
            IF rec.L_Timer >= rec.Config_LDelay THEN
                rec.L_State           := Al_Active;
                rec.Fault_AlmL        := TRUE;
                rec.Fault_AlmNotAckd  := TRUE;
                rec.Fault_AlmLLatched := TRUE;
            END_IF;
        END_IF;

    Al_Active:
        rec.Fault_AlmL := TRUE;

        IF NOT rec.Status_Enabled THEN
            rec.L_State    := Al_Inactive;
            rec.Fault_AlmL := FALSE;

        ELSIF rec.Val_Act > (rec.Config_L + rec.Config_LDeadband) THEN
            IF rec.Config_LInterlock THEN
                IF ClrEdge THEN
                    rec.L_State           := Al_Inactive;
                    rec.Fault_AlmL        := FALSE;
                    rec.Fault_AlmLLatched := FALSE;
                END_IF;
            ELSE
                rec.L_State           := Al_Inactive;
                rec.Fault_AlmL        := FALSE;
                rec.Fault_AlmLLatched := FALSE;
            END_IF;
        END_IF;

        IF AckEdge THEN rec.Fault_AlmNotAckd := FALSE; END_IF;

END_CASE;

(* §10.3 H alarm state machine — high-limit, clear below threshold - deadband *)
CASE rec.H_State OF

    Al_Inactive:
        rec.Fault_AlmH := FALSE;

        IF rec.Status_Enabled AND rec.Config_AlmOn
           AND rec.Config_Enable_H AND rec.Fault_AlmHCond THEN
            rec.H_State := Al_Delay;
            rec.H_Timer := 0;
        END_IF;

    Al_Delay:
        rec.Fault_AlmH := FALSE;

        IF NOT (rec.Status_Enabled AND rec.Config_AlmOn
                AND rec.Config_Enable_H AND rec.Fault_AlmHCond) THEN
            rec.H_State := Al_Inactive;
            rec.H_Timer := 0;

        ELSIF Tick_1s THEN
            rec.H_Timer := rec.H_Timer + 1;
            IF rec.H_Timer >= rec.Config_HDelay THEN
                rec.H_State           := Al_Active;
                rec.Fault_AlmH        := TRUE;
                rec.Fault_AlmNotAckd  := TRUE;
                rec.Fault_AlmHLatched := TRUE;
            END_IF;
        END_IF;

    Al_Active:
        rec.Fault_AlmH := TRUE;

        IF NOT rec.Status_Enabled THEN
            rec.H_State    := Al_Inactive;
            rec.Fault_AlmH := FALSE;

        ELSIF rec.Val_Act < (rec.Config_H - rec.Config_HDeadband) THEN
            IF rec.Config_HInterlock THEN
                IF ClrEdge THEN
                    rec.H_State           := Al_Inactive;
                    rec.Fault_AlmH        := FALSE;
                    rec.Fault_AlmHLatched := FALSE;
                END_IF;
            ELSE
                rec.H_State           := Al_Inactive;
                rec.Fault_AlmH        := FALSE;
                rec.Fault_AlmHLatched := FALSE;
            END_IF;
        END_IF;

        IF AckEdge THEN rec.Fault_AlmNotAckd := FALSE; END_IF;

END_CASE;

(* §10.4 HH alarm state machine — high-limit, clear below threshold - deadband *)
CASE rec.HH_State OF

    Al_Inactive:
        rec.Fault_AlmHH := FALSE;

        IF rec.Status_Enabled AND rec.Config_AlmOn
           AND rec.Config_Enable_HH AND rec.Fault_AlmHHCond THEN
            rec.HH_State := Al_Delay;
            rec.HH_Timer := 0;
        END_IF;

    Al_Delay:
        rec.Fault_AlmHH := FALSE;

        IF NOT (rec.Status_Enabled AND rec.Config_AlmOn
                AND rec.Config_Enable_HH AND rec.Fault_AlmHHCond) THEN
            rec.HH_State := Al_Inactive;
            rec.HH_Timer := 0;

        ELSIF Tick_1s THEN
            rec.HH_Timer := rec.HH_Timer + 1;
            IF rec.HH_Timer >= rec.Config_HHDelay THEN
                rec.HH_State            := Al_Active;
                rec.Fault_AlmHH         := TRUE;
                rec.Fault_AlmNotAckd    := TRUE;
                rec.Fault_AlmHHLatched  := TRUE;
            END_IF;
        END_IF;

    Al_Active:
        rec.Fault_AlmHH := TRUE;

        IF NOT rec.Status_Enabled THEN
            rec.HH_State    := Al_Inactive;
            rec.Fault_AlmHH := FALSE;

        ELSIF rec.Val_Act < (rec.Config_HH - rec.Config_HHDeadband) THEN
            IF rec.Config_HHInterlock THEN
                IF ClrEdge THEN
                    rec.HH_State            := Al_Inactive;
                    rec.Fault_AlmHH         := FALSE;
                    rec.Fault_AlmHHLatched  := FALSE;
                END_IF;
            ELSE
                rec.HH_State            := Al_Inactive;
                rec.Fault_AlmHH         := FALSE;
                rec.Fault_AlmHHLatched  := FALSE;
            END_IF;
        END_IF;

        IF AckEdge THEN rec.Fault_AlmNotAckd := FALSE; END_IF;

END_CASE;

(* §11 Acknowledge and clear rules *)
IF AckEdge THEN rec.Fault_AlmNotAckd := FALSE; END_IF;

(* Fault_AlmNotClr is live — recomputed each scan as the OR of all latch flags *)
rec.Fault_AlmNotClr := rec.Fault_AlmLLLatched OR rec.Fault_AlmLLatched
                    OR rec.Fault_AlmHLatched   OR rec.Fault_AlmHHLatched;

(* §12 Overall fault output *)
IF NOT rec.Status_Enabled THEN
    rec.Fault_Alm := FALSE;
ELSE
    rec.Fault_Alm := rec.Fault_AlmLL OR rec.Fault_AlmL
                  OR rec.Fault_AlmH  OR rec.Fault_AlmHH;
END_IF;

(* §7 Store Prev_* for next scan *)
rec.Prev_EnableCmd     := rec.Commands_EnableCmd;
rec.Prev_DisableCmd    := rec.Commands_DisableCmd;
rec.Prev_EnableSimCmd  := rec.Commands_EnableSimCmd;
rec.Prev_DisableSimCmd := rec.Commands_DisableSimCmd;
rec.Prev_AlmAck        := rec.Commands_AlmAck;
rec.Prev_AlmClr        := rec.Commands_AlmClr;

END_FUNCTION_BLOCK
