(* SIGMA Control Module - CM_AC (Advanced Controller)
   Generated once per controller by SIGMA F_0096. Do not edit by hand.
   Spec: docs/src/control-modules/CM_AC.md; the exchange is AIACE's CM_AC contract, major 1.
   The record's members are SIGMA's AcRecord, one copy per slot up to the contract's capacity. *)

(* -- Data structure ------------------------------------------------------------------------ *)

TYPE CM_AC :
STRUCT
    (* Description *)
    Config_Tag           : STRING  := '';
    Config_Desc          : STRING  := '';
    Config_ChannelAddr   : STRING  := '';  (* none: an internal module has no channel *)
    Config_Unit          : STRING  := '';

    (* SIGMA:RECORD *)
END_STRUCT
END_TYPE

(* -- Processing function block ------------------------------------------------------------- *)

FUNCTION_BLOCK FB_CM_AC
VAR_IN_OUT
    rec : CM_AC;
END_VAR
VAR_INPUT
    Tick_1s : BOOL;     (* project-global 1 s tick: the controller's clock *)
END_VAR
VAR
    (* transient working values *)
    Publish     : BOOL;
    Ack         : BOOL;
    Stale       : BOOL;
    ContractBad : BOOL;
    Valid       : BOOL;
    Lo          : REAL;
    Hi          : REAL;
    Want        : REAL;
    Delta       : REAL;
END_VAR

(* 1 Commands - rising edges; a request is a counter, robust to a missed scan *)
Ack := rec.Commands_AlmAck AND NOT rec.Prev_AlmAck;
rec.Prev_AlmAck := rec.Commands_AlmAck;
rec.Commands_AlmAck := FALSE;
IF rec.Commands_Autotune AND NOT rec.Prev_Autotune THEN
    rec.Autotune_Request := rec.Autotune_Request + 1;
END_IF;
rec.Prev_Autotune := rec.Commands_Autotune;
rec.Commands_Autotune := FALSE;
IF rec.Commands_Restore AND NOT rec.Prev_Restore THEN
    rec.Restore_Request := rec.Restore_Request + 1;
END_IF;
rec.Prev_Restore := rec.Commands_Restore;
rec.Commands_Restore := FALSE;

(* 2 Pacing - the PLC is the clock: a heartbeat every second, an input set every Ts *)
Publish := FALSE;
IF Tick_1s THEN
    rec.Plc_Heartbeat := rec.Plc_Heartbeat + 1;
    rec.Pace_Elapsed := rec.Pace_Elapsed + 1;
    IF rec.Pace_Elapsed >= rec.Config_Ts THEN
        rec.Pace_Elapsed := 0;
        Publish := TRUE;
    END_IF;
END_IF;
IF Publish THEN
    (* SIGMA:EACH input *)
    rec.Input{n}_Value := rec.Input{n}_Live;
    (* SIGMA:END_EACH *)
    rec.Plc_Cycle := rec.Plc_Cycle + 1;
END_IF;

(* 3 Range checks - an input or a CV of a slot in use outside its range *)
rec.Fault_InputRange := FALSE;
(* SIGMA:EACH input *)
IF ({n} <= rec.Config_Inputs) AND ((rec.Input{n}_Live < rec.Input{n}_RangeLo) OR (rec.Input{n}_Live > rec.Input{n}_RangeHi)) THEN
    rec.Fault_InputRange := TRUE;
END_IF;
(* SIGMA:END_EACH *)
rec.Fault_CvRange := FALSE;
(* SIGMA:EACH cv *)
IF ({n} <= rec.Config_Cvs) AND ((rec.Cv{n}_Live < rec.Cv{n}_RangeLo) OR (rec.Cv{n}_Live > rec.Cv{n}_RangeHi)) THEN
    rec.Fault_CvRange := TRUE;
END_IF;
(* SIGMA:END_EACH *)

(* 4 The ACA - fresh while aca.heartbeat moves; its contract major must be SIGMA's.
     The major is compared without a division: Logix rounds an integer quotient. *)
IF rec.Aca_Heartbeat <> rec.Prev_AcaHeartbeat THEN
    rec.Prev_AcaHeartbeat := rec.Aca_Heartbeat;
    rec.Stale_Elapsed := 0;
ELSIF Tick_1s AND (rec.Stale_Elapsed < rec.Config_StaleCycles * rec.Config_Ts) THEN
    rec.Stale_Elapsed := rec.Stale_Elapsed + 1;
END_IF;
Stale := rec.Stale_Elapsed >= rec.Config_StaleCycles * rec.Config_Ts;
ContractBad := (rec.Aca_Contract < rec.Config_ContractMajor * 100) OR (rec.Aca_Contract >= rec.Config_ContractMajor * 100 + 100);
rec.Fault_AcaStale := (rec.Mode <> 0) AND Stale;
rec.Fault_Contract := (rec.Mode <> 0) AND NOT Stale AND ContractBad;
rec.Fault_Refused := (rec.Mode <> 0) AND (rec.Status_Refusal <> 0);
rec.Status_Active := (rec.Mode <> 0) AND (rec.Station = 0) AND NOT Stale AND NOT ContractBad AND (rec.Status_Refusal = 0);
rec.Val_Eff := rec.Status_Active;

(* 5 What the ACA wrote - taken in the scan aca.cycle changes, every target being written first;
     from the second such scan, a page action (event 18) and an unasked model change are latched
     until acknowledged. A model change is asked for by a request answered, by learn or hybrid mode
     (status.mode 1 or 3), by the PLC's own parameter edit (event 19) or by a tuning (event 12)
     while adaptation is allowed *)
IF rec.Aca_Cycle <> rec.Prev_AcaCycle THEN
    rec.Prev_AcaCycle := rec.Aca_Cycle;
    (* SIGMA:EACH output *)
    rec.Output{n}_Taken := rec.Output{n}_Target;
    (* SIGMA:END_EACH *)
    IF rec.Prev_Seen THEN
        IF (rec.Event_Count <> rec.Prev_EventCount) AND (rec.Event_Code = 18) THEN
            rec.Fault_PageAction := TRUE;
        END_IF;
        IF (rec.Model_Version <> rec.Prev_ModelVersion) AND (rec.Autotune_Answered = rec.Prev_AutotuneAnswered)
           AND (rec.Restore_Answered = rec.Prev_RestoreAnswered)
           AND (rec.Status_Mode <> 1) AND (rec.Status_Mode <> 3)
           AND ((rec.Event_Count = rec.Prev_EventCount)
                OR ((rec.Event_Code <> 19) AND ((rec.Event_Code <> 12) OR NOT rec.Adaptation_Allowed))) THEN
            rec.Fault_ModelUnasked := TRUE;
        END_IF;
    END_IF;
    rec.Prev_Seen := TRUE;
    rec.Prev_EventCount := rec.Event_Count;
    rec.Prev_ModelVersion := rec.Model_Version;
    rec.Prev_AutotuneAnswered := rec.Autotune_Answered;
    rec.Prev_RestoreAnswered := rec.Restore_Answered;
END_IF;
IF Ack THEN
    rec.Fault_PageAction := FALSE;
    rec.Fault_ModelUnasked := FALSE;
END_IF;

(* 6 Outputs - active, each applied value moves to its target: clamped to its range, or to its
     Learn band while the ACA excites (status.phase 2); outside its dead-band; at most Rate a
     second, Rate 0 for no limit. Inactive, it tracks its AO, so the return is bumpless. *)
(* SIGMA:EACH output *)
IF rec.Status_Active THEN
    IF rec.Status_Phase = 2 THEN
        Lo := rec.Output{n}_LearnLo;
        Hi := rec.Output{n}_LearnHi;
    ELSE
        Lo := rec.Output{n}_RangeLo;
        Hi := rec.Output{n}_RangeHi;
    END_IF;
    Want := rec.Output{n}_Taken;
    IF Want < Lo THEN
        Want := Lo;
    END_IF;
    IF Want > Hi THEN
        Want := Hi;
    END_IF;
    Delta := Want - rec.Output{n}_Applied;
    IF (Delta > rec.Output{n}_DeadBand) OR (Delta < -rec.Output{n}_DeadBand) THEN
        IF rec.Output{n}_Rate <= 0.0 THEN
            rec.Output{n}_Applied := Want;
        ELSIF Tick_1s THEN
            IF Delta > rec.Output{n}_Rate THEN
                Delta := rec.Output{n}_Rate;
            END_IF;
            IF Delta < -rec.Output{n}_Rate THEN
                Delta := -rec.Output{n}_Rate;
            END_IF;
            rec.Output{n}_Applied := rec.Output{n}_Applied + Delta;
        END_IF;
    END_IF;
ELSE
    rec.Output{n}_Applied := rec.Output{n}_AoValue;
    rec.Output{n}_Taken := rec.Output{n}_AoValue;
END_IF;
(* SIGMA:END_EACH *)

(* 7 The staged edit - checked whole (lo below hi, a band or learning limit inside its range,
     rate and dead-band not negative) and applied whole; the live set is never left half-written *)
IF rec.Commands_ParamApply AND NOT rec.Prev_ParamApply THEN
    Valid := TRUE;
    (* SIGMA:EACH input *)
    IF NOT (rec.Edit_Input{n}_RangeLo < rec.Edit_Input{n}_RangeHi) THEN
        Valid := FALSE;
    END_IF;
    (* SIGMA:END_EACH *)
    (* SIGMA:EACH cv *)
    IF NOT (rec.Edit_Cv{n}_RangeLo < rec.Edit_Cv{n}_RangeHi) THEN
        Valid := FALSE;
    END_IF;
    IF rec.Cv{n}_LearnLowerOn AND ((rec.Edit_Cv{n}_LearnLower < rec.Edit_Cv{n}_RangeLo) OR (rec.Edit_Cv{n}_LearnLower > rec.Edit_Cv{n}_RangeHi)) THEN
        Valid := FALSE;
    END_IF;
    IF rec.Cv{n}_LearnUpperOn AND ((rec.Edit_Cv{n}_LearnUpper < rec.Edit_Cv{n}_RangeLo) OR (rec.Edit_Cv{n}_LearnUpper > rec.Edit_Cv{n}_RangeHi)) THEN
        Valid := FALSE;
    END_IF;
    IF rec.Cv{n}_LearnLowerOn AND rec.Cv{n}_LearnUpperOn AND NOT (rec.Edit_Cv{n}_LearnLower < rec.Edit_Cv{n}_LearnUpper) THEN
        Valid := FALSE;
    END_IF;
    (* SIGMA:END_EACH *)
    (* SIGMA:EACH output *)
    IF NOT (rec.Edit_Output{n}_RangeLo < rec.Edit_Output{n}_RangeHi) OR NOT (rec.Edit_Output{n}_LearnLo < rec.Edit_Output{n}_LearnHi)
       OR (rec.Edit_Output{n}_LearnLo < rec.Edit_Output{n}_RangeLo) OR (rec.Edit_Output{n}_LearnHi > rec.Edit_Output{n}_RangeHi)
       OR (rec.Edit_Output{n}_Rate < 0.0) OR (rec.Edit_Output{n}_DeadBand < 0.0) THEN
        Valid := FALSE;
    END_IF;
    (* SIGMA:END_EACH *)
    IF Valid THEN
        (* SIGMA:EACH input *)
        rec.Input{n}_RangeLo := rec.Edit_Input{n}_RangeLo;
        rec.Input{n}_RangeHi := rec.Edit_Input{n}_RangeHi;
        (* SIGMA:END_EACH *)
        (* SIGMA:EACH cv *)
        rec.Cv{n}_RangeLo := rec.Edit_Cv{n}_RangeLo;
        rec.Cv{n}_RangeHi := rec.Edit_Cv{n}_RangeHi;
        rec.Cv{n}_LearnLower := rec.Edit_Cv{n}_LearnLower;
        rec.Cv{n}_LearnUpper := rec.Edit_Cv{n}_LearnUpper;
        (* SIGMA:END_EACH *)
        (* SIGMA:EACH output *)
        rec.Output{n}_RangeLo := rec.Edit_Output{n}_RangeLo;
        rec.Output{n}_RangeHi := rec.Edit_Output{n}_RangeHi;
        rec.Output{n}_Rate := rec.Edit_Output{n}_Rate;
        rec.Output{n}_LearnLo := rec.Edit_Output{n}_LearnLo;
        rec.Output{n}_LearnHi := rec.Edit_Output{n}_LearnHi;
        rec.Output{n}_DeadBand := rec.Edit_Output{n}_DeadBand;
        (* SIGMA:END_EACH *)
        rec.Param_Revision := rec.Param_Revision + 1;
        rec.Fault_ParamRefused := FALSE;
    ELSE
        rec.Fault_ParamRefused := TRUE;
    END_IF;
END_IF;
rec.Prev_ParamApply := rec.Commands_ParamApply;
rec.Commands_ParamApply := FALSE;

END_FUNCTION_BLOCK
