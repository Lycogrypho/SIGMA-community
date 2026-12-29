(* SIGMA Control Module — CM_Totalizer (Flow Totalizer)
   Generated once per controller by SIGMA F_0010. Do not edit by hand.
   Spec: docs/src/control-modules/CM_Totalizer.md *)

(* ── Data structure ───────────────────────────────────────────────────────────────────── *)

TYPE CM_Totalizer :
STRUCT
    (* 4.1 Configuration *)
    Config_Tag           : STRING  := '';
    Config_Desc          : STRING  := '';
    Config_ChannelAddr   : STRING  := '';  (* none: an internal module has no channel *)
    Config_Unit          : STRING  := '';
    Config_RateTimeBase  : REAL    := 1.0;   (* seconds per unit of rate: 1 per second, 60 per minute, 3600 per hour *)
    Config_LowCutoff     : REAL    := 0.0;   (* a rate at or below this adds nothing *)
    Config_Preset        : REAL    := 0.0;   (* the target; 0 = none *)

    (* 4.2 Status *)
    Status_Reached       : BOOL    := FALSE;

    (* 4.3 Commands *)
    Commands_Reset       : BOOL    := FALSE; (* level: zeroes the total, then clears itself *)

    (* 4.4 Values *)
    Val_Rate             : REAL    := 0.0;   (* wired from the source module's Val_Eff before the FB call *)
    Val_Total            : LREAL   := 0.0;   (* the record is RETAIN; a REAL stops counting once a second's share is under half its last bit *)
    Val_Eff              : REAL    := 0.0;   (* the total, read by conditions and the SCADA *)
END_STRUCT
END_TYPE

(* ── Processing function block ────────────────────────────────────────────────────────────── *)

FUNCTION_BLOCK FB_CM_Totalizer
VAR_IN_OUT
    rec : CM_Totalizer;
END_VAR
VAR_INPUT
    Tick_1s : BOOL;     (* project-global 1 s tick *)
END_VAR

(* §8 Reset — level-triggered and self-clearing *)
IF rec.Commands_Reset THEN
    rec.Val_Total      := 0.0;
    rec.Commands_Reset := FALSE;
END_IF;

(* §9 Integration — one second of the rate per tick, above the cut-off *)
IF Tick_1s AND (rec.Val_Rate > rec.Config_LowCutoff) AND (rec.Config_RateTimeBase > 0.0) THEN
    rec.Val_Total := rec.Val_Total + REAL_TO_LREAL(rec.Val_Rate / rec.Config_RateTimeBase);
END_IF;
rec.Val_Eff := LREAL_TO_REAL(rec.Val_Total);

(* §10 Preset *)
rec.Status_Reached := (rec.Config_Preset > 0.0) AND (rec.Val_Total >= REAL_TO_LREAL(rec.Config_Preset));

END_FUNCTION_BLOCK
