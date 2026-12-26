(* SIGMA Control Module — CM_Counter (Event Counter)
   Generated once per controller by SIGMA F_0010. Do not edit by hand.
   Spec: docs/src/control-modules/CM_Counter.md *)

(* ── Data structure ───────────────────────────────────────────────────────────────────── *)

TYPE CM_Counter :
STRUCT
    (* 4.1 Configuration *)
    Config_Tag           : STRING  := '';
    Config_Desc          : STRING  := '';
    Config_ChannelAddr   : STRING  := '';  (* none: an internal module has no channel *)
    Config_Unit          : STRING  := '';
    Config_Preset        : DINT    := 0;     (* the target count; 0 = none *)

    (* 4.2 Status *)
    Status_Reached       : BOOL    := FALSE;

    (* 4.3 Commands *)
    Commands_Reset       : BOOL    := FALSE; (* level: zeroes the count, then clears itself *)

    (* 4.4 Values *)
    Val_Input            : BOOL    := FALSE; (* wired from the source module's Val_Eff before the FB call *)
    Val_Count            : DINT    := 0;     (* the record is RETAIN *)
    Val_Eff              : REAL    := 0.0;   (* the count, read by conditions and the SCADA *)

    (* 4.6 Internal *)
    Prev_Input           : BOOL    := FALSE;
END_STRUCT
END_TYPE

(* ── Processing function block ────────────────────────────────────────────────────────────── *)

FUNCTION_BLOCK FB_CM_Counter
VAR_IN_OUT
    rec : CM_Counter;
END_VAR

(* §8 Reset — level-triggered and self-clearing *)
IF rec.Commands_Reset THEN
    rec.Val_Count      := 0;
    rec.Commands_Reset := FALSE;
END_IF;

(* §9 Counting — each rising edge of the input *)
IF rec.Val_Input AND NOT rec.Prev_Input THEN
    rec.Val_Count := rec.Val_Count + 1;
END_IF;
rec.Prev_Input := rec.Val_Input;
rec.Val_Eff    := DINT_TO_REAL(rec.Val_Count);

(* §10 Preset *)
rec.Status_Reached := (rec.Config_Preset > 0) AND (rec.Val_Count >= rec.Config_Preset);

END_FUNCTION_BLOCK
