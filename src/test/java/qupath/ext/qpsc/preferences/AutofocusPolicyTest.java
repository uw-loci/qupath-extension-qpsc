package qupath.ext.qpsc.preferences;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class AutofocusPolicyTest {

    @Test
    void aZStackTurnsAutofocusOffOnlyWhenItsCheckboxIsSelected() {
        assertTrue(AutofocusPolicy.off(false, true, true), "Z-stack with the checkbox: off");
        assertFalse(AutofocusPolicy.off(false, true, false), "Z-stack without it: the settings decide");
        assertFalse(AutofocusPolicy.off(false, false, true), "not a Z-stack: the checkbox does not apply");
        assertTrue(AutofocusPolicy.off(true, false, false), "Disable All Autofocus still wins");
    }
}
