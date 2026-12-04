package qupath.ext.qpsc.controller.chain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkflowStepTest {

    @TempDir
    Path dir;

    private WorkflowStep step(String name, String scanType, String command) {
        return new WorkflowStep(
                "existing_image",
                name,
                command,
                dir.toString(),
                "S1",
                scanType,
                "R1",
                "dim = 2\n0.tif; ; (100.0, 200.0)\n",
                "sample: S1\n",
                "/configs/config_LCPolScope.yml",
                "lcpolscope",
                "OBJ20",
                "CAM",
                0.325,
                null,
                "2026-12-03T17:00:00-06:00");
    }

    @Test
    void onlyTheScanTypeOfTheCommandChanges() {
        WorkflowStep s = step("a", "lcpolscope_20x_1", "--yaml c.yml --scan-type lcpolscope_20x_1 --region R1");
        assertEquals("--yaml c.yml --scan-type lcpolscope_20x_4 --region R1", s.commandForScanType("lcpolscope_20x_4"));
        WorkflowStep q = step("b", "x 1", "--projects \"D:/my projects\" --scan-type \"x 1\" --region R1");
        assertEquals("--projects \"D:/my projects\" --scan-type \"x 2\" --region R1", q.commandForScanType("x 2"));
    }

    @Test
    void theNextScanTypeIsAfterTheHighestOnDisk() throws Exception {
        Files.createDirectories(dir.resolve("S1/lcpolscope_20x_1"));
        Files.createDirectories(dir.resolve("S1/lcpolscope_20x_3"));
        Files.createDirectories(dir.resolve("S1/ppm_20x_9"));
        assertEquals(
                "lcpolscope_20x_4",
                step("a", "lcpolscope_20x_1", "--scan-type lcpolscope_20x_1").nextScanType());
    }

    @Test
    void aChainReadsBackInOrderWithEveryField() throws Exception {
        Path file = dir.resolve("chain.json");
        List<WorkflowStep> steps = List.of(
                step("edge before", "t_1", "--scan-type t_1"),
                step("main", "t_2", "--scan-type t_2"),
                step("edge after", "t_1", "--scan-type t_1"));
        WorkflowStep.writePipeline(file, "drift", steps);
        String json = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(json.contains("\"format_version\": \"1.1\""));
        assertTrue(json.contains("\"node_type\": \"WORKFLOW\""));
        assertEquals(steps, WorkflowStep.readPipeline(file));
    }

    @Test
    void preparingAStepWritesItsTilesIntoANewFolder() throws Exception {
        Files.createDirectories(dir.resolve("S1/t_1/R1"));
        WorkflowStep s = step("a", "t_1", "--scan-type t_1");
        String scanType = WorkflowChainRunner.prepareFolder(s);
        assertEquals("t_2", scanType);
        assertEquals(s.tileConfiguration(), Files.readString(dir.resolve("S1/t_2/R1/TileConfiguration.txt")));
        assertEquals(s.acquisitionInfo(), Files.readString(dir.resolve("S1/t_2/acquisition_info.txt")));
    }

    @Test
    void savedStepsGoToTheSamplesWorkflowsFolderUnderTheirOwnNames() throws Exception {
        Path a = step("a", "t_1", "--scan-type t_1").writeToWorkflowsFolder();
        Path b = step("b", "t_2", "--scan-type t_2").writeToWorkflowsFolder();
        assertEquals(dir.resolve("S1/workflows/t_1_R1.json"), a);
        assertEquals(dir.resolve("S1/workflows/t_2_R1.json"), b);
        assertEquals(List.of(step("a", "t_1", "--scan-type t_1")), WorkflowStep.readPipeline(a));
    }
}
