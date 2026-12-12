package qupath.ext.qpsc.preferences;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class AutofocusPolicyTest {

    @Test
    void aZStackTurnsAutofocusOffOnlyWhenItsCheckboxIsSelected() {
        assertTrue(AutofocusPolicy.off(false, true, true, false, false), "Z-stack with the checkbox: off");
        assertFalse(AutofocusPolicy.off(false, true, false, false, false), "Z-stack without it: the settings decide");
        assertFalse(
                AutofocusPolicy.off(false, false, true, false, false), "not a Z-stack: the checkbox does not apply");
        assertTrue(AutofocusPolicy.off(true, false, false, false, false), "Disable All Autofocus still wins");
    }

    @Test
    void aTimeLapseTurnsAutofocusOffOnlyWhenItsCheckboxIsSelected() {
        assertTrue(AutofocusPolicy.off(false, false, false, true, true), "time-lapse with the checkbox: off");
        assertFalse(
                AutofocusPolicy.off(false, false, false, true, false), "time-lapse without it: the settings decide");
        assertFalse(
                AutofocusPolicy.off(false, false, false, false, true), "not a time-lapse: the checkbox does not apply");
        assertTrue(
                AutofocusPolicy.off(false, true, true, true, false),
                "a Z-stack time-lapse with only the Z-stack box: off");
    }
}
