(* SIGMA Control Module — CM_RunHour (Operating-Hours Meter)
   Generated once per controller by SIGMA F_0010. Do not edit by hand.
   Spec: docs/src/control-modules/CM_RunHour.md *)

(* ── Data structure ───────────────────────────────────────────────────────────────────── *)

TYPE CM_RunHour :
STRUCT
    (* 4.1 Configuration *)
    Config_Tag           : STRING  := '';
    Config_Desc          : STRING  := '';
    Config_ChannelAddr   : STRING  := '';  (* none: an internal module has no channel *)
    Config_Unit          : STRING  := 'h';
    Config_MaintInterval : DINT    := 0;     (* hours between services; 0 = no maintenance alarm *)
    Config_AlmOn         : BOOL    := TRUE;
    Config_AlmClass      : INT     := 1;

    (* 4.2 Status *)
    Status_MaintDue      : BOOL    := FALSE;

    (* 4.3 Commands *)
    Commands_Reset       : BOOL    := FALSE; (* level: zeroes the count, then clears itself *)
    Commands_AlmAck      : BOOL    := FALSE; (* edge-triggered *)

    (* 4.4 Values *)
    Val_Input            : BOOL    := FALSE; (* the trigger, wired from the EM state before the FB call *)
    Val_Seconds          : DINT    := 0;     (* running time; the record is RETAIN *)
    Val_Eff              : REAL    := 0.0;   (* hours, read by conditions and the SCADA *)

    (* 4.5 Faults *)
    Fault_AlmMaint       : BOOL    := FALSE;
    Fault_AlmNotAckd     : BOOL    := FALSE;

    (* 4.6 Internal *)
    Prev_AlmAck          : BOOL    := FALSE;
END_STRUCT
END_TYPE

(* ── Processing function block ────────────────────────────────────────────────────────────── *)

FUNCTION_BLOCK FB_CM_RunHour
VAR_IN_OUT
    rec : CM_RunHour;
END_VAR
VAR_INPUT
    Tick_1s : BOOL;     (* project-global 1 s tick *)
END_VAR
VAR
    AckEdge : BOOL;
END_VAR

(* §7 Edge detection *)
AckEdge := rec.Commands_AlmAck AND NOT rec.Prev_AlmAck;

(* §8 Reset — level-triggered and self-clearing: a state that holds it keeps the count at zero *)
IF rec.Commands_Reset THEN
    rec.Val_Seconds    := 0;
    rec.Commands_Reset := FALSE;
END_IF;

(* §9 Accumulation — one second per tick while the trigger holds *)
IF rec.Val_Input AND Tick_1s THEN
    rec.Val_Seconds := rec.Val_Seconds + 1;
END_IF;
rec.Val_Eff := DINT_TO_REAL(rec.Val_Seconds) / 3600.0;

(* §10 Maintenance — whole hours run: the division truncates, so never early, and no product overflows *)
rec.Status_MaintDue := (rec.Config_MaintInterval > 0) AND (rec.Val_Seconds / 3600 >= rec.Config_MaintInterval);
IF rec.Status_MaintDue AND rec.Config_AlmOn THEN
    IF NOT rec.Fault_AlmMaint THEN
        rec.Fault_AlmNotAckd := TRUE;
    END_IF;
    rec.Fault_AlmMaint := TRUE;
ELSE
    rec.Fault_AlmMaint := FALSE;
END_IF;
IF AckEdge THEN rec.Fault_AlmNotAckd := FALSE; END_IF;

(* §7 Store previous values for next-scan edge detection *)
rec.Prev_AlmAck := rec.Commands_AlmAck;

END_FUNCTION_BLOCK
