package qupath.ext.qpsc.model;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ZStackPlanTest {

    @Test
    void aStackAroundACenterReachesTheSameDistanceEachWay() {
        ZStackPlan plan = ZStackPlan.around(-26.0, 0.5, 0.2);

        assertEquals(1.0, plan.rangeUm(), 1e-9);
        assertEquals(-26.5, plan.startUm(), 1e-9);
        assertEquals(-25.5, plan.endUm(), 1e-9);
        assertEquals(6, plan.planes());
    }

    @Test
    void topAndBottomMayBeGivenInEitherOrder() {
        ZStackPlan a = ZStackPlan.between(-30.0, -20.0, 2.0);
        ZStackPlan b = ZStackPlan.between(-20.0, -30.0, 2.0);

        assertEquals(a, b);
        assertEquals(-25.0, a.centerUm(), 1e-9);
        assertEquals(10.0, a.rangeUm(), 1e-9);
        assertEquals(6, a.planes());
        assertEquals(-30.0, a.startUm(), 1e-9);
    }

    @Test
    void theDescriptionNamesTheZValuesOnlyWhenTheyAreFixed() {
        assertEquals(
                "6 planes from Z = -26.50 to -25.50 um (center -26.00), starting at -26.50",
                ZStackPlan.around(-26.0, 0.5, 0.2).describe(true));
        assertEquals(
                "6 planes over +/-0.50 um around the Z the stage is at when the run starts",
                ZStackPlan.around(null, 0.5, 0.2).describe(true));
        assertEquals(
                "6 planes over +/-0.50 um around the focus found at each tile (autofocus is on)",
                ZStackPlan.around(-26.0, 0.5, 0.2).describe(false));
    }

    @Test
    void aStepThatDividesTheRangeExactlyIsNotRoundedUp() {
        assertEquals(11, new ZStackPlan(0.0, 1.0, 0.1).planes());
        assertEquals(1, new ZStackPlan(0.0, 0.0, 0.5).planes());
    }
}
