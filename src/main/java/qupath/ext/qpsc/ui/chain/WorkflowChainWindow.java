package qupath.ext.qpsc.ui.chain;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.controller.chain.WorkflowChainRunner;
import qupath.ext.qpsc.controller.chain.WorkflowStep;
import qupath.ext.qpsc.ui.QpscWindows;
import qupath.ext.qpsc.ui.UserErrors;
import qupath.lib.gui.QuPathGUI;

/**
 * Lists saved workflow steps and runs them in order, each when the previous one has finished.
 * Steps come from the {@code workflow_step.json} files that acquisitions and "Save Workflow"
 * write, or from a saved chain; the list can be saved as a chain (one pipeline JSON).
 */
public final class WorkflowChainWindow {

    private static final Logger logger = LoggerFactory.getLogger(WorkflowChainWindow.class);
    private static WorkflowChainWindow instance;

    private final Stage stage = new Stage();
    private final ObservableList<Row> rows = FXCollections.observableArrayList();
    private final ListView<Row> list = new ListView<>(rows);
    private final Label status =
            new Label("Add saved steps (workflow_step.json), drop them on the list, or load a saved chain.");
    private final javafx.scene.control.ProgressBar chainBar = new javafx.scene.control.ProgressBar(0);
    private final javafx.scene.control.ProgressBar stepBar = new javafx.scene.control.ProgressBar(0);
    private final Label chainLabel = new Label();
    private final Label stepLabel = new Label();
    private final Button runButton = new Button("Run");
    private final Button stopButton = new Button("Stop");
    private final List<Button> editButtons = new ArrayList<>();
    private volatile WorkflowChainRunner runner;
    private VBox progressBox;
    /** When the running step's first tile was reported, for the time-left estimate; 0 before. */
    private long stepTimerStart;

    private int stepTimerFirstTile;
    private int stitchesDone;
    private int stitchesStarted;
    private File lastFolder;

    /** Folder of the step saved most recently in this session; where the file choosers open. */
    private static volatile File lastSavedFolder;

    /** Steps saved this session and not yet added to the chain, listed in {@link #savedWindow}. */
    private static final List<Path> savedSteps = new ArrayList<>();

    private static Stage savedWindow;
    private static javafx.scene.control.TextArea savedList;

    /** One step in the list, with what happened to it in the current run. */
    private static final class Row {
        final WorkflowStep step;
        String state = "";
        String stitch = "";

        Row(WorkflowStep step) {
            this.step = step;
        }
    }

    /**
     * Tells the operator where a workflow step was saved: lists it in the "Workflow Steps Saved"
     * window, which offers to add the listed steps to the chain, and makes its folder the one the
     * chain's file choosers open in. Any thread.
     *
     * @param stepFile the saved {@code workflow_step.json}
     */
    public static void stepSaved(Path stepFile) {
        lastSavedFolder = stepFile.getParent().toFile();
        Platform.runLater(() -> {
            savedSteps.add(stepFile);
            if (savedWindow == null) {
                buildSavedWindow();
            }
            savedList.appendText(stepFile + "\n");
            savedWindow.show();
            savedWindow.toFront();
        });
    }

    private static void buildSavedWindow() {
        savedWindow = new Stage();
        QpscWindows.track(savedWindow);
        qupath.ext.qpsc.ui.style.QpscStyle.markNeutral(savedWindow);
        savedWindow.setTitle("Workflow Steps Saved");
        QuPathGUI gui = QuPathGUI.getInstance();
        if (gui != null && gui.getStage() != null) {
            savedWindow.initOwner(gui.getStage());
        }
        Label header = new Label("Saved without acquiring. Each file is a step that Extensions > QuPath SCope >"
                + " Acquisition controls > Workflow Chain... can run; its Add steps... opens this folder.");
        header.setWrapText(true);
        savedList = new javafx.scene.control.TextArea();
        savedList.setEditable(false);
        savedList.setWrapText(true);
        savedList.setPrefRowCount(6);
        VBox.setVgrow(savedList, Priority.ALWAYS);
        Button add = new Button("Add to Workflow Chain");
        add.setOnAction(e -> {
            show();
            instance.addFiles(savedSteps.stream().map(Path::toFile).toList());
            savedSteps.clear();
            savedList.clear();
            savedWindow.hide();
        });
        Button close = new Button("Close");
        close.setOnAction(e -> savedWindow.hide());
        VBox root = new VBox(8, header, savedList, new HBox(8, add, close));
        root.setPadding(new Insets(10));
        savedWindow.setScene(new Scene(root, 640, 260));
    }

    /**
     * Where a file chooser opens: the last folder used here, the last saved step's, the current
     * project's workflows folder (created if needed), or the project's folder.
     */
    private File startFolder() {
        for (File f : new File[] {lastFolder, lastSavedFolder, projectWorkflowsFolder(), projectFolder()}) {
            if (f != null && f.isDirectory()) {
                return f;
            }
        }
        return null;
    }

    /**
     * {@code <project folder>/workflows}, where saved steps and chains for this sample go, created
     * if missing; null without a project or if it cannot be created.
     */
    private static File projectWorkflowsFolder() {
        File project = projectFolder();
        if (project == null) {
            return null;
        }
        File folder = new File(project, WorkflowStep.WORKFLOWS_FOLDER);
        return folder.isDirectory() || folder.mkdirs() ? folder : null;
    }

    private static File projectFolder() {
        QuPathGUI gui = QuPathGUI.getInstance();
        if (gui == null || gui.getProject() == null || gui.getProject().getPath() == null) {
            return null;
        }
        return gui.getProject().getPath().getParent().toFile();
    }

    /** Opens the window, or brings it to the front. FX thread. */
    public static void show() {
        if (instance == null) {
            instance = new WorkflowChainWindow();
        }
        instance.stage.show();
        instance.stage.toFront();
    }

    private WorkflowChainWindow() {
        qupath.ext.qpsc.ui.style.QpscStyle.markNeutral(stage);
        stage.setTitle("Workflow Chain");
        QpscWindows.track(stage);
        QuPathGUI gui = QuPathGUI.getInstance();
        if (gui != null && gui.getStage() != null) {
            stage.initOwner(gui.getStage());
        }

        list.setCellFactory(v -> new ListCell<>() {
            @Override
            protected void updateItem(Row row, boolean empty) {
                super.updateItem(row, empty);
                if (empty || row == null) {
                    setText(null);
                } else {
                    int n = getIndex() + 1;
                    String states = row.state + (row.stitch.isEmpty() ? "" : ", " + row.stitch);
                    setText(n + ". " + (states.isEmpty() ? "" : "[" + states + "]  ") + row.step.summary());
                }
            }
        });
        list.setPrefHeight(260);
        // Drop workflow_step.json or chain files onto the list to add them.
        list.setOnDragOver(e -> {
            if (e.getDragboard().hasFiles() && runner == null) {
                e.acceptTransferModes(javafx.scene.input.TransferMode.COPY);
            }
            e.consume();
        });
        list.setOnDragDropped(e -> {
            boolean added = false;
            if (e.getDragboard().hasFiles()) {
                addFiles(e.getDragboard().getFiles());
                added = true;
            }
            e.setDropCompleted(added);
            e.consume();
        });
        VBox.setVgrow(list, Priority.ALWAYS);

        Button add = button("Add steps...", this::addSteps);
        Button remove = button("Remove", this::removeSelected);
        Button up = button("Up", () -> move(-1));
        Button down = button("Down", () -> move(1));
        Button load = button("Load chain...", this::loadChain);
        Button save = button("Save chain...", this::saveChain);
        Button check = button("Check", this::checkOnly);
        editButtons.addAll(List.of(add, remove, up, down, load, save, check));

        runButton.setOnAction(e -> run());
        runButton.setDefaultButton(false);
        stopButton.setOnAction(e -> {
            WorkflowChainRunner r = runner;
            if (r != null) {
                r.requestStop();
                status.setText("Stopping: the running step is being canceled...");
            }
        });
        stopButton.setDisable(true);

        HBox editRow = new HBox(6, add, remove, up, down);
        HBox fileRow = new HBox(6, load, save);
        HBox runRow = new HBox(6, check, runButton, stopButton);
        status.setWrapText(true);
        status.setMaxWidth(560);
        chainBar.setMaxWidth(Double.MAX_VALUE);
        stepBar.setMaxWidth(Double.MAX_VALUE);
        VBox progress = new VBox(4, chainLabel, chainBar, stepLabel, stepBar);
        progress.setVisible(false);
        progress.setManaged(false);
        progressBox = progress;
        VBox root = new VBox(8, list, editRow, fileRow, runRow, progress, status);
        root.setPadding(new Insets(10));
        stage.setScene(new Scene(root, 640, 540));
    }

    private Button button(String text, Runnable action) {
        Button b = new Button(text);
        b.setOnAction(e -> action.run());
        return b;
    }

    private void addSteps() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Add saved workflow steps");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Workflow JSON", "*.json"));
        chooser.setInitialDirectory(startFolder());
        List<File> files = chooser.showOpenMultipleDialog(stage);
        if (files != null) {
            addFiles(files);
        }
    }

    private void addFiles(List<File> files) {
        for (File f : files) {
            lastFolder = f.getParentFile();
            try {
                WorkflowStep.readPipeline(f.toPath()).forEach(s -> rows.add(new Row(s)));
            } catch (IOException e) {
                UserErrors.show(logger, "Workflow Chain - Error", "Could not read " + f + ":\n" + e.getMessage());
            }
        }
        status.setText(rows.size() + " step(s) in the chain.");
    }

    private void removeSelected() {
        int i = list.getSelectionModel().getSelectedIndex();
        if (i >= 0) {
            rows.remove(i);
        }
    }

    private void move(int delta) {
        int i = list.getSelectionModel().getSelectedIndex();
        int j = i + delta;
        if (i < 0 || j < 0 || j >= rows.size()) {
            return;
        }
        Row r = rows.remove(i);
        rows.add(j, r);
        list.getSelectionModel().select(j);
    }

    private void loadChain() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Load a workflow chain");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Workflow JSON", "*.json"));
        chooser.setInitialDirectory(startFolder());
        File f = chooser.showOpenDialog(stage);
        if (f == null) {
            return;
        }
        lastFolder = f.getParentFile();
        try {
            List<WorkflowStep> steps = WorkflowStep.readPipeline(f.toPath());
            rows.clear();
            steps.forEach(s -> rows.add(new Row(s)));
            status.setText("Loaded " + steps.size() + " step(s) from " + f.getName() + ".");
        } catch (IOException e) {
            UserErrors.show(logger, "Workflow Chain - Error", "Could not read " + f + ":\n" + e.getMessage());
        }
    }

    private void saveChain() {
        if (rows.isEmpty()) {
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Save the workflow chain");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Workflow JSON", "*.json"));
        chooser.setInitialFileName("workflow_chain.json");
        File workflows = projectWorkflowsFolder();
        chooser.setInitialDirectory(workflows != null ? workflows : startFolder());
        File f = chooser.showSaveDialog(stage);
        if (f == null) {
            return;
        }
        try {
            Path file = f.toPath();
            String name = file.getFileName().toString().replaceFirst("\\.json$", "");
            WorkflowStep.writePipeline(file, name, steps());
            lastFolder = f.getParentFile();
            status.setText("Saved the chain to " + file + ".");
        } catch (IOException e) {
            UserErrors.show(logger, "Workflow Chain - Error", "Could not save " + f + ":\n" + e.getMessage());
        }
    }

    private List<WorkflowStep> steps() {
        List<WorkflowStep> steps = new ArrayList<>();
        rows.forEach(r -> steps.add(r.step));
        return steps;
    }

    private void checkOnly() {
        List<WorkflowStep> steps = steps();
        if (steps.isEmpty()) {
            return;
        }
        status.setText("Checking...");
        Thread t = new Thread(
                () -> {
                    List<String> problems = WorkflowChainRunner.check(steps);
                    Platform.runLater(() -> status.setText(
                            problems.isEmpty()
                                    ? "All " + steps.size() + " step(s) can run on this microscope as it is now."
                                    : String.join("\n", problems)));
                },
                "WorkflowChain-Check");
        t.setDaemon(true);
        t.start();
    }

    private void run() {
        List<WorkflowStep> steps = steps();
        if (steps.isEmpty() || runner != null) {
            return;
        }
        rows.forEach(r -> {
            r.state = "";
            r.stitch = "";
        });
        list.refresh();
        setRunning(true);
        int n = steps.size();
        stitchesDone = 0;
        stitchesStarted = 0;
        progressBox.setVisible(true);
        progressBox.setManaged(true);
        chainBar.setProgress(0);
        stepBar.setProgress(0);
        chainLabel.setText("Chain: step 1 of " + n);
        stepLabel.setText("Checking the steps against the microscope...");
        WorkflowChainRunner r = new WorkflowChainRunner();
        runner = r;
        Thread t = new Thread(
                () -> r.run(steps, new WorkflowChainRunner.Listener() {
                    @Override
                    public void stepStarted(int index, String folder) {
                        ui(() -> {
                            rows.get(index).state = "acquiring";
                            stepTimerStart = 0;
                            chainBar.setProgress((double) index / n);
                            chainLabel.setText(chainText(index, n));
                            stepBar.setProgress(-1);
                            stepLabel.setText("Step " + (index + 1) + ": starting, into " + folder);
                            status.setText("Step " + (index + 1) + " of " + n + ": acquiring into " + folder);
                        });
                    }

                    @Override
                    public void stepProgress(int index, int current, int total) {
                        ui(() -> {
                            rows.get(index).state = "acquiring " + current + "/" + total;
                            if (total <= 0) {
                                return;
                            }
                            double fraction = Math.min(1.0, (double) current / total);
                            stepBar.setProgress(fraction);
                            chainBar.setProgress((index + fraction) / n);
                            stepLabel.setText("Step " + (index + 1) + ": tile " + current + " of " + total
                                    + timeLeft(current, total));
                        });
                    }

                    @Override
                    public void stepFinished(int index, boolean ok, String message) {
                        ui(() -> {
                            rows.get(index).state = ok ? "acquired" : "stopped: " + message;
                            if (ok) {
                                stepBar.setProgress(1);
                                chainBar.setProgress((index + 1.0) / n);
                            }
                        });
                    }

                    @Override
                    public void stitchStarted(int index) {
                        ui(() -> {
                            rows.get(index).stitch = "stitching";
                            stitchesStarted++;
                            chainLabel.setText(chainText(-1, n));
                        });
                    }

                    @Override
                    public void stitchFinished(int index, String error) {
                        ui(() -> {
                            rows.get(index).stitch = error == null ? "stitched" : "not stitched: " + error;
                            stitchesDone++;
                            chainLabel.setText(chainText(-1, n));
                        });
                    }

                    @Override
                    public void chainFinished(boolean allOk, String message) {
                        ui(() -> {
                            status.setText(message);
                            stepLabel.setText(allOk ? "Done." : "Stopped.");
                            if (allOk) {
                                chainBar.setProgress(1);
                            }
                            runner = null;
                            setRunning(false);
                        });
                    }
                }),
                "WorkflowChain-Run");
        t.setDaemon(true);
        t.start();
        stage.toFront();
    }

    /** "Chain: step 2 of 3 - stitched 1, stitching 1"; {@code index} -1 keeps the step text. */
    private String chainText(int index, int n) {
        String stepPart = index >= 0
                ? "Chain: step " + (index + 1) + " of " + n
                : chainLabel.getText().replaceFirst(" - .*$", "");
        int running = stitchesStarted - stitchesDone;
        String stitchPart = stitchesStarted == 0
                ? ""
                : " - stitched " + stitchesDone + (running > 0 ? ", stitching " + running : "");
        return stepPart + stitchPart;
    }

    /** ", about N min left" from the rate since the step's first reported tile; "" until known. */
    private String timeLeft(int current, int total) {
        long now = System.currentTimeMillis();
        if (stepTimerStart == 0) {
            stepTimerStart = now;
            stepTimerFirstTile = current;
            return "";
        }
        int done = current - stepTimerFirstTile;
        if (done <= 0) {
            return "";
        }
        double msPerTile = (now - stepTimerStart) / (double) done;
        long leftS = Math.round(msPerTile * (total - current) / 1000.0);
        return leftS < 60 ? ", under a minute left" : ", about " + Math.round(leftS / 60.0) + " min left";
    }

    private void ui(Runnable r) {
        Platform.runLater(() -> {
            r.run();
            list.refresh();
        });
    }

    private void setRunning(boolean running) {
        runButton.setDisable(running);
        stopButton.setDisable(!running);
        editButtons.forEach(b -> b.setDisable(running));
    }
}
