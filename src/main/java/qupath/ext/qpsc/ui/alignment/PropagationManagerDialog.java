package qupath.ext.qpsc.ui.alignment;

import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import javafx.application.Platform;
import javafx.beans.property.SimpleObjectProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.controller.ForwardPropagationWorkflow;
import qupath.ext.qpsc.controller.ForwardPropagationWorkflow.Direction;
import qupath.ext.qpsc.controller.ForwardPropagationWorkflow.FanOutResult;
import qupath.ext.qpsc.controller.ForwardPropagationWorkflow.MissingSourceConfigException;
import qupath.ext.qpsc.controller.PropagationMapping;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.ui.DialogOwner;
import qupath.ext.qpsc.ui.QpscWindows;
import qupath.ext.qpsc.ui.ThemeColors;
import qupath.ext.qpsc.ui.UserErrors;
import qupath.ext.qpsc.utilities.ImageMetadataManager;
import qupath.lib.common.GeneralTools;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.objects.PathObject;
import qupath.lib.objects.classes.PathClass;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.roi.interfaces.ROI;

/**
 * Propagation Manager dialog.
 *
 * <p>The math layer stays in the controller; this class owns layout, observable state,
 * and the propagate-button action.
 *
 * <p>Layout:
 * <ul>
 *   <li>Top: title + group summary table (one row per base image with sub-acquisitions)</li>
 *   <li>Middle: per-row sub-image checkbox list (driven by the selected table row)</li>
 *   <li>Bottom-left: direction toggle + class filter + auto-create checkbox</li>
 *   <li>Bottom-right: Propagate / Refresh / Close + progress bar + results area</li>
 * </ul>
 *
 * <p>Non-modal so the user can navigate QuPath while the dialog is open.
 */
public final class PropagationManagerDialog {

    private static final Logger logger = LoggerFactory.getLogger(PropagationManagerDialog.class);

    private PropagationManagerDialog() {}

    /**
     * Show the dialog. Must be called on the JavaFX Application thread or it will dispatch.
     *
     * @param qupath the QuPath GUI (project is read from this)
     * @param defaultDirection initial direction selection
     */
    public static void show(QuPathGUI qupath, Direction defaultDirection) {
        if (!Platform.isFxApplicationThread()) {
            Platform.runLater(() -> show(qupath, defaultDirection));
            return;
        }
        if (qupath == null || qupath.getProject() == null) {
            UserErrors.show(logger, "Propagation Manager - Error", "No project is open.");
            return;
        }
        new PropagationManagerDialog().build(qupath, defaultDirection);
    }

    // ----- instance state (FX thread only) ------------------------------

    @SuppressWarnings("unchecked")
    private void build(QuPathGUI qupath, Direction defaultDirection) {
        Project<BufferedImage> project = qupath.getProject();
        List<PropagationGroupItem> groups = ForwardPropagationWorkflow.buildGroups(project);

        Stage dialog = new Stage();
        QpscWindows.track(dialog);
        dialog.setTitle("Propagation Manager");
        // Deliberately NOT initOwner(qupath.getStage()): owner-bound stages can be hidden
        // by the FX runtime when the owner's window state changes (image switch, focus
        // shuffle), and users have reported the propagation results window vanishing
        // mid-inspection. Independent stage survives those events.
        dialog.setOnCloseRequest(e -> logger.info("PropagationManagerDialog close requested"));
        dialog.setOnHidden(e -> logger.info("PropagationManagerDialog hidden"));

        // -- Header --------------------------------------------------------
        Label header = new Label("Propagate annotations between base images and their sub-acquisitions.");
        header.setStyle("-fx-font-size: 12px;");
        Label countLabel = new Label(groups.size() + " group(s) with sub-acquisitions");
        countLabel.setStyle("-fx-font-size: 11px; -fx-text-fill: " + ThemeColors.MUTED + ";");

        // -- Direction toggle ----------------------------------------------
        ToggleGroup dirGroup = new ToggleGroup();
        RadioButton forwardBtn = new RadioButton("Forward (base -> sub-images)");
        RadioButton backBtn = new RadioButton("Back (sub-images -> all base siblings)");
        forwardBtn.setToggleGroup(dirGroup);
        backBtn.setToggleGroup(dirGroup);
        forwardBtn.setTooltip(new Tooltip("Copy objects FROM the base image TO every selected sub-image."));
        backBtn.setTooltip(new Tooltip("Copy objects FROM selected sub-images TO every base sibling "
                + "(base + Camera View). Auto-creates missing siblings if enabled."));
        if (defaultDirection == Direction.BACK) backBtn.setSelected(true);
        else forwardBtn.setSelected(true);
        HBox dirBox = new HBox(12, new Label("Direction:"), forwardBtn, backBtn);
        dirBox.setAlignment(Pos.CENTER_LEFT);

        // -- Replace-existing toggle ---------------------------------------
        CheckBox replaceExistingCheck = new CheckBox("Remove existing objects of copied classes");
        replaceExistingCheck.setSelected(false);
        replaceExistingCheck.setTooltip(
                new Tooltip("Before propagating, delete any existing objects on each target image whose class is "
                        + "in the selected set (and unclassified objects, if 'Unclassified' is also "
                        + "selected). Use this when re-propagating refined source annotations -- the old "
                        + "copies on the targets will be removed first so you don't get overlapping "
                        + "duplicates with slightly different shapes."));

        // -- Skip-partial toggle (forward only) ----------------------------
        // When set, an annotation is propagated only if it lies entirely
        // within the sub-acquisition footprint; partially-overlapping
        // annotations are dropped instead of being clipped to image bounds.
        // Useful when sub-acquisitions target specific objects and the user
        // doesn't want nearby objects sneaking in as clipped fragments.
        CheckBox excludePartialCheck = new CheckBox("Skip annotations that don't fit fully inside the sub-image");
        excludePartialCheck.setSelected(false);
        excludePartialCheck.setTooltip(
                new Tooltip("Forward propagation only. When checked, only annotations whose transformed bounding box "
                        + "lies entirely within a sub-image are copied; annotations that merely overlap "
                        + "the sub-image (and would otherwise be clipped to its bounds) are skipped. "
                        + "Use this to limit propagation to the targeted annotation for each sub-acquisition "
                        + "and exclude nearby objects."));
        excludePartialCheck.disableProperty().bind(backBtn.selectedProperty());

        // -- SIFT refinement toggle + reference selectors ------------------
        CheckBox siftRefineCheck = new CheckBox("Refine with SIFT after propagation (slow)");
        siftRefineCheck.setSelected(PersistentPreferences.isPropSiftEnabled());
        siftRefineCheck.setTooltip(
                new Tooltip("After propagation, run a per-position SIFT match between the base image and a "
                        + "user-selected reference channel of each position (e.g. PPM 90deg vs OCUS40 H&E). "
                        + "The matched offset is applied to all subs at that position to remove residual "
                        + "alignment-fit error. Requires the reference channel to be image-type-compatible "
                        + "with the base (brightfield-like vs brightfield-like). Slow: ~10s per position."));
        siftRefineCheck
                .selectedProperty()
                .addListener((obs, was, sel) -> PersistentPreferences.setPropSiftEnabled(sel));

        Button siftSettingsBtn = new Button("SIFT Settings...");
        siftSettingsBtn.setTooltip(
                new Tooltip("Configure the SIFT matching parameters used by post-propagation refinement. "
                        + "Independent of the alignment-time SIFT settings."));
        siftSettingsBtn.setOnAction(e -> SiftAutoAlignHelper.showPropagationSettingsDialog(
                siftSettingsBtn.getScene() != null ? siftSettingsBtn.getScene().getWindow() : null));
        siftSettingsBtn
                .disableProperty()
                .bind(siftRefineCheck.selectedProperty().not());

        HBox siftRow = new HBox(8, siftRefineCheck, siftSettingsBtn);
        siftRow.setAlignment(Pos.CENTER_LEFT);

        // Reference selector: discriminator key + value. Populated lazily from
        // the project's first selected (or first non-empty) group's subs.
        Label refLabel = new Label("Reference image:");
        ComboBox<String> refKeyCombo = new ComboBox<>();
        ComboBox<String> refValueCombo = new ComboBox<>();
        refKeyCombo.setEditable(false);
        refValueCombo.setEditable(false);
        refKeyCombo.setPrefWidth(140);
        refValueCombo.setPrefWidth(140);

        refKeyCombo.disableProperty().bind(siftRefineCheck.selectedProperty().not());
        refValueCombo.disableProperty().bind(siftRefineCheck.selectedProperty().not());

        // Populate the key combo with metadata fields likely to discriminate
        // channels within a position group. The user picks one to act as the
        // reference selector key.
        refKeyCombo
                .getItems()
                .addAll(
                        ImageMetadataManager.ANGLE,
                        ImageMetadataManager.MODALITY,
                        ImageMetadataManager.OBJECTIVE,
                        ImageMetadataManager.IMAGE_INDEX,
                        ImageMetadataManager.DETECTOR_ID);
        String savedRefKey = PersistentPreferences.getPropSiftReferenceMetadataKey();
        if (savedRefKey != null && refKeyCombo.getItems().contains(savedRefKey)) {
            refKeyCombo.setValue(savedRefKey);
        } else {
            refKeyCombo.setValue(ImageMetadataManager.ANGLE);
        }

        // Repopulate the value combo whenever the key changes; pull the
        // distinct values across all subs in all groups so the user sees
        // every option that exists in the project.
        Runnable repopulateValues = () -> {
            String key = refKeyCombo.getValue();
            if (key == null) {
                refValueCombo.getItems().clear();
                return;
            }
            java.util.Set<String> distinct = new java.util.TreeSet<>();
            for (PropagationGroupItem grp : groups) {
                for (ProjectImageEntry<BufferedImage> sub : grp.getSubAcquisitions()) {
                    String v = sub.getMetadata().get(key);
                    if (v != null && !v.isEmpty()) distinct.add(v);
                }
            }
            refValueCombo.getItems().setAll(distinct);
            String savedVal = PersistentPreferences.getPropSiftReferenceMetadataValue();
            if (savedVal != null && distinct.contains(savedVal)) {
                refValueCombo.setValue(savedVal);
            } else if (!distinct.isEmpty()) {
                refValueCombo.setValue(distinct.iterator().next());
            } else {
                refValueCombo.setValue(null);
            }
        };
        refKeyCombo.valueProperty().addListener((obs, oldK, newK) -> {
            if (newK != null) PersistentPreferences.setPropSiftReferenceMetadataKey(newK);
            repopulateValues.run();
        });
        refValueCombo.valueProperty().addListener((obs, oldV, newV) -> {
            if (newV != null) PersistentPreferences.setPropSiftReferenceMetadataValue(newV);
        });
        repopulateValues.run();

        HBox refSelectorRow = new HBox(8, refLabel, refKeyCombo, new Label("="), refValueCombo);
        refSelectorRow.setAlignment(Pos.CENTER_LEFT);
        refLabel.disableProperty().bind(siftRefineCheck.selectedProperty().not());

        // -- Group summary table -------------------------------------------
        TableView<PropagationGroupItem> groupTable = new TableView<>(FXCollections.observableArrayList(groups));
        groupTable.setPlaceholder(
                new Label("No groups found. Sub-images need 'base_image' metadata (set during acquisition)."));
        groupTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        groupTable.setEditable(true);

        // Per-group selection checkbox -- drives multi-group propagation.
        TableColumn<PropagationGroupItem, Boolean> selCol = new TableColumn<>("");
        selCol.setCellValueFactory(c -> c.getValue().selectedProperty());
        selCol.setCellFactory(col -> new TableCell<>() {
            private final CheckBox cb = new CheckBox();

            {
                cb.setOnAction(e -> {
                    PropagationGroupItem item =
                            (PropagationGroupItem) getTableRow().getItem();
                    if (item != null) item.setSelected(cb.isSelected());
                });
            }

            @Override
            protected void updateItem(Boolean v, boolean empty) {
                super.updateItem(v, empty);
                if (empty) {
                    setGraphic(null);
                    return;
                }
                cb.setSelected(v != null && v);
                setGraphic(cb);
            }
        });
        selCol.setEditable(true);
        selCol.setPrefWidth(34);
        selCol.setMinWidth(34);
        selCol.setMaxWidth(34);
        selCol.setSortable(false);

        TableColumn<PropagationGroupItem, String> baseCol = new TableColumn<>("Base image");
        baseCol.setCellValueFactory(c -> new SimpleObjectProperty<>(c.getValue().getBaseName()));
        baseCol.setPrefWidth(180);

        TableColumn<PropagationGroupItem, String> siblingCol = new TableColumn<>("Siblings");
        siblingCol.setCellValueFactory(c -> c.getValue().siblingSummaryProperty());
        siblingCol.setPrefWidth(220);

        TableColumn<PropagationGroupItem, String> subCol = new TableColumn<>("Sub-images");
        subCol.setCellValueFactory(c -> c.getValue().subAcquisitionSummaryProperty());
        subCol.setPrefWidth(110);

        TableColumn<PropagationGroupItem, Boolean> alignCol = new TableColumn<>("Alignment");
        alignCol.setCellValueFactory(c -> c.getValue().alignmentFoundProperty());
        alignCol.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(Boolean v, boolean empty) {
                super.updateItem(v, empty);
                if (empty || v == null) setText("");
                else setText(v ? "[OK]" : "[missing]");
            }
        });
        alignCol.setPrefWidth(80);

        TableColumn<PropagationGroupItem, String> statusCol = new TableColumn<>("Status");
        statusCol.setCellValueFactory(c -> c.getValue().statusProperty());

        groupTable.getColumns().addAll(selCol, baseCol, siblingCol, subCol, alignCol, statusCol);
        groupTable.setPrefHeight(220);

        // Select-all / select-none buttons above the table.
        Button selectAllBtn = new Button("Select all");
        Button selectNoneBtn = new Button("Select none");
        Runnable[] refreshSubAndClassRefs = new Runnable[2]; // holds {rebuildSubList, refreshClasses}
        selectAllBtn.setOnAction(e -> {
            for (PropagationGroupItem g : groups) g.setSelected(true);
            groupTable.refresh();
            if (refreshSubAndClassRefs[0] != null) refreshSubAndClassRefs[0].run();
            if (refreshSubAndClassRefs[1] != null) refreshSubAndClassRefs[1].run();
        });
        selectNoneBtn.setOnAction(e -> {
            for (PropagationGroupItem g : groups) g.setSelected(false);
            groupTable.refresh();
            if (refreshSubAndClassRefs[0] != null) refreshSubAndClassRefs[0].run();
            if (refreshSubAndClassRefs[1] != null) refreshSubAndClassRefs[1].run();
        });
        HBox selectBar = new HBox(8, new Label("Groups:"), selectAllBtn, selectNoneBtn);
        selectBar.setAlignment(Pos.CENTER_LEFT);

        // Default: pre-check groups whose alignment is found, so first run does
        // something useful without requiring a click on every row.
        for (PropagationGroupItem g : groups) g.setSelected(g.isAlignmentFound());

        // -- Sub-image checklist (mirrors the union of CHECKED groups) -----
        Map<ProjectImageEntry<BufferedImage>, CheckBox> subChecks = new LinkedHashMap<>();
        VBox subList = new VBox(2);
        subList.setPadding(new Insets(2, 6, 2, 6));
        ScrollPane subScroll = new ScrollPane(subList);
        subScroll.setFitToWidth(true);
        subScroll.setPrefHeight(160);
        Label subListLabel = new Label("Sub-images across all checked groups:");
        subListLabel.setStyle("-fx-font-weight: bold; -fx-font-size: 11px;");

        Runnable rebuildSubList = () -> {
            subList.getChildren().clear();
            subChecks.clear();
            List<PropagationGroupItem> checked =
                    groups.stream().filter(PropagationGroupItem::isSelected).collect(Collectors.toList());
            if (checked.isEmpty()) {
                subList.getChildren().add(new Label("(no groups checked -- check one or more above)"));
                return;
            }
            for (PropagationGroupItem g : checked) {
                if (g.getSubAcquisitions().isEmpty()) continue;
                Label groupHeader = new Label(g.getBaseName());
                groupHeader.setStyle("-fx-font-weight: bold; -fx-font-size: 11px; -fx-padding: 4 0 2 0;");
                subList.getChildren().add(groupHeader);
                for (ProjectImageEntry<BufferedImage> sub : g.getSubAcquisitions()) {
                    CheckBox cb = new CheckBox(sub.getImageName());
                    cb.setSelected(true);
                    subChecks.put(sub, cb);
                    subList.getChildren().add(cb);
                }
            }
            if (subChecks.isEmpty()) subList.getChildren().add(new Label("(no sub-images in checked groups)"));
        };

        // -- Class filter --------------------------------------------------
        VBox classBox = new VBox(2);
        classBox.setPadding(new Insets(2, 6, 2, 6));
        Map<PathClass, CheckBox> classChecks = new HashMap<>();
        CheckBox unclassifiedCheck = new CheckBox("Unclassified");
        unclassifiedCheck.setSelected(true);

        Runnable refreshClasses = () -> {
            classBox.getChildren().clear();
            classChecks.clear();
            Direction dir = forwardBtn.isSelected() ? Direction.FORWARD : Direction.BACK;
            List<PropagationGroupItem> checked =
                    groups.stream().filter(PropagationGroupItem::isSelected).collect(Collectors.toList());
            Set<ProjectImageEntry<BufferedImage>> selectedSubs = subChecks.entrySet().stream()
                    .filter(e -> e.getValue().isSelected())
                    .map(Map.Entry::getKey)
                    .collect(Collectors.toSet());
            ForwardPropagationWorkflow.ClassScan scan =
                    ForwardPropagationWorkflow.collectClasses(dir, checked, selectedSubs);
            if (scan.hasUnclassified) {
                unclassifiedCheck.setSelected(true);
                classBox.getChildren().add(unclassifiedCheck);
            }
            for (PathClass pc : scan.classes) {
                CheckBox cb = new CheckBox(pc.toString());
                cb.setSelected(true);
                classChecks.put(pc, cb);
                classBox.getChildren().add(cb);
            }
            if (classBox.getChildren().isEmpty()) {
                classBox.getChildren().add(new Label("(no objects found in source)"));
            }
        };
        refreshSubAndClassRefs[0] = rebuildSubList;
        refreshSubAndClassRefs[1] = refreshClasses;

        // Whenever a group's checkbox toggles (mouse click in the table),
        // refresh the sub-image and class lists to reflect the new union.
        for (PropagationGroupItem g : groups) {
            g.selectedProperty().addListener((o, a, b) -> {
                rebuildSubList.run();
                refreshClasses.run();
            });
        }
        dirGroup.selectedToggleProperty().addListener((o, a, b) -> refreshClasses.run());
        rebuildSubList.run();

        Label classLabel = new Label("Object classes to propagate:");
        classLabel.setStyle("-fx-font-weight: bold; -fx-font-size: 11px;");
        ScrollPane classScroll = new ScrollPane(classBox);
        classScroll.setFitToWidth(true);
        classScroll.setPrefHeight(110);

        // -- Progress + results -------------------------------------------
        ProgressBar progress = new ProgressBar(0);
        progress.setMaxWidth(Double.MAX_VALUE);
        progress.setVisible(false);
        TextArea results = new TextArea();
        results.setEditable(false);
        results.setPrefRowCount(8);
        results.setStyle("-fx-font-family: monospace; -fx-font-size: 11px;");

        // -- Buttons -------------------------------------------------------
        Button refreshBtn = new Button("Refresh classes");
        refreshBtn.setOnAction(e -> refreshClasses.run());

        // Records the selected annotation's bounds on the open base as the source rectangle
        // of every sub-acquisition in the checked groups of that base, for data whose tile
        // detections are gone and whose alignment no longer applies.
        Button stampRoiBtn = new Button("Record source ROI");
        stampRoiBtn.setTooltip(new Tooltip("Open the unflipped base image, select the annotation that marks "
                + "where these sub-acquisitions came from, then click here. "
                + "Each checked group whose base matches the open image gets the rectangle "
                + "recorded on its sub-acquisitions, and propagation in either direction "
                + "then places objects from it instead of from the slide alignment."));
        stampRoiBtn.setOnAction(e -> stampSourceRoi(qupath, project, groups, results));

        Button propagateBtn = new Button("Propagate");
        propagateBtn.setStyle("-fx-font-weight: bold;");
        propagateBtn.setOnAction(e -> runPropagation(
                qupath,
                project,
                groups,
                groupTable,
                subChecks,
                classChecks,
                unclassifiedCheck,
                forwardBtn,
                backBtn,
                replaceExistingCheck,
                excludePartialCheck,
                siftRefineCheck,
                refKeyCombo,
                refValueCombo,
                progress,
                results,
                propagateBtn));

        Button closeBtn = new Button("Close");
        closeBtn.setOnAction(e -> dialog.close());

        HBox buttonBar = new HBox(8, propagateBtn, refreshBtn, stampRoiBtn, closeBtn);
        buttonBar.setAlignment(Pos.CENTER_RIGHT);

        // -- Compose -------------------------------------------------------
        // Direction sits at the very top: it determines what every other
        // section means (forward = base->sub source, back = sub->base source),
        // so conceptually it's the basis for everything below.
        VBox content = new VBox(
                8,
                header,
                dirBox,
                countLabel,
                new Separator(),
                selectBar,
                groupTable,
                subListLabel,
                subScroll,
                new Separator(),
                replaceExistingCheck,
                excludePartialCheck,
                siftRow,
                refSelectorRow,
                classLabel,
                classScroll,
                new Separator(),
                new Label("Progress:"),
                progress,
                results,
                buttonBar);
        VBox.setVgrow(results, Priority.ALWAYS);
        content.setPadding(new Insets(10));

        dialog.setScene(new Scene(content, 720, 780));
        dialog.setMinWidth(560);
        dialog.setMinHeight(620);
        dialog.show();

        // initial class refresh after layout settles
        Platform.runLater(refreshClasses);
    }

    /** Run the propagation on a worker thread so the FX UI stays responsive. */
    private void runPropagation(
            QuPathGUI qupath,
            Project<BufferedImage> project,
            List<PropagationGroupItem> groups,
            TableView<PropagationGroupItem> groupTable,
            Map<ProjectImageEntry<BufferedImage>, CheckBox> subChecks,
            Map<PathClass, CheckBox> classChecks,
            CheckBox unclassifiedCheck,
            RadioButton forwardBtn,
            RadioButton backBtn,
            CheckBox replaceExistingCheck,
            CheckBox excludePartialCheck,
            CheckBox siftRefineCheck,
            ComboBox<String> refKeyCombo,
            ComboBox<String> refValueCombo,
            ProgressBar progress,
            TextArea results,
            Button propagateBtn) {

        Direction dir = forwardBtn.isSelected() ? Direction.FORWARD : Direction.BACK;
        Set<PathClass> selectedClasses = classChecks.entrySet().stream()
                .filter(e -> e.getValue().isSelected())
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
        boolean includeUnclassified = unclassifiedCheck.isSelected();
        if (selectedClasses.isEmpty() && !includeUnclassified) {
            DialogOwner.own(new Alert(Alert.AlertType.WARNING, "No object classes selected."))
                    .showAndWait();
            return;
        }

        List<PropagationGroupItem> checkedGroups =
                groups.stream().filter(PropagationGroupItem::isSelected).collect(Collectors.toList());
        if (checkedGroups.isEmpty()) {
            DialogOwner.own(new Alert(
                            Alert.AlertType.WARNING, "No groups checked. Tick one or more rows in the Groups table."))
                    .showAndWait();
            return;
        }

        Set<ProjectImageEntry<BufferedImage>> selectedSubs = subChecks.entrySet().stream()
                .filter(e -> e.getValue().isSelected())
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
        boolean replaceExisting = replaceExistingCheck.isSelected();
        boolean excludePartial = excludePartialCheck.isSelected();
        boolean siftRefine = siftRefineCheck.isSelected();
        String refKey = refKeyCombo.getValue();
        String refValue = refValueCombo.getValue();
        if (siftRefine && (refKey == null || refValue == null || refKey.isBlank() || refValue.isBlank())) {
            DialogOwner.own(new Alert(
                            Alert.AlertType.WARNING,
                            "SIFT refinement is enabled but the reference image selection is incomplete. "
                                    + "Pick a metadata key and a value, or uncheck the option."))
                    .showAndWait();
            return;
        }

        results.appendText(
                "=== Propagation started: direction=" + dir + ", " + checkedGroups.size() + " group(s) ===\n");
        progress.setVisible(true);
        progress.setProgress(-1);
        propagateBtn.setDisable(true);

        // Save the currently-open image's hierarchy BEFORE the worker starts.
        // The worker will write directly to entry .qpdata files via
        // entry.saveImageData(...), bypassing the FX viewer. Without this save,
        // any in-memory edits the user has made on the open image would be
        // overwritten silently if its entry is touched by propagation. Done on
        // the FX thread so the project sync sees the user's pending edits.
        ProjectImageEntry<BufferedImage> openEntry = null;
        try {
            if (qupath.getImageData() != null) {
                openEntry = project.getEntry(qupath.getImageData());
                if (openEntry != null) {
                    openEntry.saveImageData(qupath.getImageData());
                    project.syncChanges();
                    appendStatus(
                            results, "  (saved current image '" + openEntry.getImageName() + "' before propagation)\n");
                }
            }
        } catch (Exception ex) {
            logger.warn("Could not save current image before propagation: {}", ex.getMessage());
        }
        final ProjectImageEntry<BufferedImage> openEntryAtStart = openEntry;

        // Track every entry the worker writes to so we can reload the viewer
        // afterwards if the currently-open entry is among them.
        Set<ProjectImageEntry<BufferedImage>> touchedEntries = new LinkedHashSet<>();

        // Accumulate missing source-scope configs across all subs so we can show
        // ONE actionable warning at the end naming every file the user needs.
        Map<String, String> missingConfigs = new LinkedHashMap<>(); // scope -> filename
        Map<String, Set<String>> missingConfigSubs = new LinkedHashMap<>(); // scope -> subs

        // Collect SIFT refinement outcomes across every group so the summary
        // block at the end of the run reports them in one place rather than
        // burying them in the per-group log spam.
        List<String> siftFailures = new ArrayList<>();
        int[] siftRefinedCount = {0};
        int[] siftAttemptedCount = {0};

        Thread worker = new Thread(
                () -> {
                    int grandTotal = 0;
                    int grandErrors = 0;
                    try {
                        for (PropagationGroupItem grp : checkedGroups) {
                            int groupTotal = 0;
                            int groupErrors = 0;
                            String baseName = grp.getBaseName();
                            appendStatus(results, "[" + baseName + "]\n");

                            ProjectImageEntry<BufferedImage> base = pickBase(grp);
                            if (base == null) {
                                appendStatus(results, "  no base image found\n");
                                Platform.runLater(() -> grp.setStatus("no base"));
                                continue;
                            }
                            PropagationMapping.Context ctx;
                            try {
                                ctx = new PropagationMapping.Context(
                                        project, baseName, PropagationMapping.ImageFacts.read(base), grp.getSiblings());
                            } catch (Exception ex) {
                                appendStatus(results, "  read error: " + ex.getMessage() + "\n");
                                logger.error("Could not read base image '{}'", base.getImageName(), ex);
                                Platform.runLater(() -> grp.setStatus("read error"));
                                continue;
                            }
                            Map<ProjectImageEntry<BufferedImage>, PropagationMapping> mappings = new LinkedHashMap<>();

                            if (dir == Direction.FORWARD) {
                                List<PathObject> sourceObjects;
                                try {
                                    sourceObjects = ForwardPropagationWorkflow.loadFilteredObjects(
                                            base, selectedClasses, includeUnclassified);
                                } catch (Exception ex) {
                                    appendStatus(results, "  read error: " + ex.getMessage() + "\n");
                                    logger.error("Could not read base hierarchy", ex);
                                    groupErrors++;
                                    continue;
                                }
                                if (sourceObjects.isEmpty()) {
                                    appendStatus(results, "  base has no matching objects\n");
                                    Platform.runLater(() -> grp.setStatus("0 obj"));
                                    continue;
                                }
                                appendStatus(
                                        results,
                                        "  source: " + base.getImageName() + " (" + sourceObjects.size()
                                                + " objects)\n");
                                Map<ProjectImageEntry<BufferedImage>, List<PathObject>> propagatedPerSub =
                                        new LinkedHashMap<>();
                                for (ProjectImageEntry<BufferedImage> sub : grp.getSubAcquisitions()) {
                                    if (!selectedSubs.contains(sub)) continue;
                                    try {
                                        PropagationMapping mapping = PropagationMapping.resolve(ctx, sub);
                                        mappings.put(sub, mapping);
                                        if (replaceExisting) {
                                            int removed =
                                                    removeMatchingObjects(sub, selectedClasses, includeUnclassified);
                                            if (removed > 0) {
                                                appendStatus(
                                                        results,
                                                        String.format(
                                                                "    (removed %d existing object(s) on %s)%n",
                                                                removed, sub.getImageName()));
                                                touchedEntries.add(sub);
                                            }
                                        }
                                        List<PathObject> newObjs = ForwardPropagationWorkflow.propagateForward(
                                                mapping, sourceObjects, sub, excludePartial);
                                        int count = newObjs.size();
                                        groupTotal += count;
                                        if (count > 0) {
                                            touchedEntries.add(sub);
                                            propagatedPerSub.put(sub, newObjs);
                                        }
                                        appendStatus(
                                                results,
                                                String.format(
                                                        "    -> %s: %d objects (placed from %s)%n",
                                                        sub.getImageName(),
                                                        count,
                                                        mapping.source().label()));
                                    } catch (MissingSourceConfigException mce) {
                                        groupErrors++;
                                        missingConfigs.put(mce.sourceScope, mce.expectedConfigFilename);
                                        missingConfigSubs
                                                .computeIfAbsent(mce.sourceScope, k -> new LinkedHashSet<>())
                                                .add(mce.subName);
                                        appendStatus(
                                                results,
                                                String.format(
                                                        "    -> %s: SKIPPED (missing source-scope config '%s')%n",
                                                        sub.getImageName(), mce.expectedConfigFilename));
                                    } catch (Exception ex) {
                                        groupErrors++;
                                        appendStatus(
                                                results,
                                                String.format(
                                                        "    -> %s: FAILED (%s)%n",
                                                        sub.getImageName(), ex.getMessage()));
                                        logger.error("Forward propagation failed", ex);
                                    }
                                }

                                if (siftRefine && !propagatedPerSub.isEmpty()) {
                                    try {
                                        runSiftRefinementForward(
                                                base,
                                                mappings,
                                                propagatedPerSub,
                                                refKey,
                                                refValue,
                                                results,
                                                siftFailures,
                                                siftRefinedCount,
                                                siftAttemptedCount,
                                                touchedEntries);
                                    } catch (Exception siftEx) {
                                        logger.error("SIFT refinement worker failed", siftEx);
                                        appendStatus(
                                                results, "  SIFT refinement aborted: " + siftEx.getMessage() + "\n");
                                    }
                                }
                            } else {
                                // Clear the base and its companions once per group, not per sub, so
                                // several subs writing to the same base do not delete each other's copies.
                                if (replaceExisting) {
                                    for (ProjectImageEntry<BufferedImage> sib : grp.getSiblings()) {
                                        try {
                                            int removed =
                                                    removeMatchingObjects(sib, selectedClasses, includeUnclassified);
                                            if (removed > 0) {
                                                appendStatus(
                                                        results,
                                                        String.format(
                                                                "  (removed %d existing object(s) on %s)%n",
                                                                removed, sib.getImageName()));
                                                touchedEntries.add(sib);
                                            }
                                        } catch (Exception ex) {
                                            logger.warn(
                                                    "Replace-existing: could not clear {}: {}",
                                                    sib.getImageName(),
                                                    ex.getMessage());
                                        }
                                    }
                                }
                                Map<
                                                ProjectImageEntry<BufferedImage>,
                                                Map<ProjectImageEntry<BufferedImage>, List<PathObject>>>
                                        writtenPerSub = new LinkedHashMap<>();
                                for (ProjectImageEntry<BufferedImage> sub : grp.getSubAcquisitions()) {
                                    if (!selectedSubs.contains(sub)) continue;
                                    try {
                                        List<PathObject> subObjects = ForwardPropagationWorkflow.loadFilteredObjects(
                                                sub, selectedClasses, includeUnclassified);
                                        if (subObjects.isEmpty()) {
                                            appendStatus(
                                                    results, "    " + sub.getImageName() + ": no matching objects\n");
                                            continue;
                                        }
                                        PropagationMapping mapping = PropagationMapping.resolve(ctx, sub);
                                        mappings.put(sub, mapping);
                                        FanOutResult fo = ForwardPropagationWorkflow.propagateBackFanOut(
                                                project, base, grp.getSiblings(), ctx.base(), mapping, subObjects, sub);
                                        groupTotal += fo.totalObjects;
                                        if (fo.totalObjects > 0) {
                                            touchedEntries.addAll(fo.writtenByEntry.keySet());
                                            writtenPerSub.put(sub, fo.writtenByEntry);
                                        }
                                        appendStatus(
                                                results,
                                                "  source: " + sub.getImageName() + " (" + subObjects.size()
                                                        + " objects)\n");
                                        for (String line : fo.perSiblingLog) {
                                            appendStatus(results, line + "\n");
                                        }
                                    } catch (MissingSourceConfigException mce) {
                                        groupErrors++;
                                        missingConfigs.put(mce.sourceScope, mce.expectedConfigFilename);
                                        missingConfigSubs
                                                .computeIfAbsent(mce.sourceScope, k -> new LinkedHashSet<>())
                                                .add(mce.subName);
                                        appendStatus(
                                                results,
                                                "    " + sub.getImageName()
                                                        + ": SKIPPED (missing source-scope config '"
                                                        + mce.expectedConfigFilename + "')\n");
                                    } catch (Exception ex) {
                                        groupErrors++;
                                        appendStatus(
                                                results,
                                                "    " + sub.getImageName() + ": FAILED (" + ex.getMessage() + ")\n");
                                        logger.error("Back propagation failed", ex);
                                    }
                                }

                                if (siftRefine && !writtenPerSub.isEmpty()) {
                                    try {
                                        runSiftRefinementBack(
                                                base,
                                                ctx.base(),
                                                mappings,
                                                writtenPerSub,
                                                refKey,
                                                refValue,
                                                results,
                                                siftFailures,
                                                siftRefinedCount,
                                                siftAttemptedCount,
                                                touchedEntries);
                                    } catch (Exception siftEx) {
                                        logger.error("SIFT back-refinement worker failed", siftEx);
                                        appendStatus(
                                                results, "  SIFT refinement aborted: " + siftEx.getMessage() + "\n");
                                    }
                                }
                            }
                            // Keep the source rectangles recorded while resolving the mappings.
                            try {
                                project.syncChanges();
                            } catch (Exception syncEx) {
                                logger.debug("syncChanges after group '{}': {}", baseName, syncEx.getMessage());
                            }

                            final int gt = groupTotal;
                            final int ge = groupErrors;
                            Platform.runLater(
                                    () -> grp.setStatus(gt + " obj" + (ge > 0 ? " (" + ge + " errors)" : "")));
                            grandTotal += groupTotal;
                            grandErrors += groupErrors;
                        }

                        final int finalTotal = grandTotal;
                        final int finalErrors = grandErrors;
                        Platform.runLater(() -> appendStatus(
                                results,
                                "=== Done: " + finalTotal + " object(s) propagated across "
                                        + checkedGroups.size() + " group(s)"
                                        + (finalErrors > 0 ? ", " + finalErrors + " error(s)" : "") + " ===\n"));

                        if (siftRefine && siftAttemptedCount[0] > 0) {
                            Platform.runLater(() -> {
                                StringBuilder summary = new StringBuilder();
                                summary.append("=== SIFT refinement summary ===\n");
                                summary.append(String.format(
                                        "Refined: %d/%d position(s)%n", siftRefinedCount[0], siftAttemptedCount[0]));
                                if (!siftFailures.isEmpty()) {
                                    summary.append("Failed:\n");
                                    for (String f : siftFailures) {
                                        summary.append("  - ").append(f).append("\n");
                                    }
                                }
                                summary.append("===============================\n");
                                appendStatus(results, summary.toString());
                            });
                        }

                        if (!missingConfigs.isEmpty()) {
                            Platform.runLater(() -> {
                                StringBuilder body = new StringBuilder();
                                body.append("Some sub-acquisitions could not be propagated because the "
                                        + "config file for the microscope that captured them is not "
                                        + "available to this QuPath instance.\n\n");
                                body.append("To fix this, copy the listed file(s) into the same directory "
                                        + "as your active microscope config "
                                        + "(Edit > Preferences > QuPath SCope > Microscope Config File), "
                                        + "then run propagation again.\n\n");
                                for (Map.Entry<String, String> e : missingConfigs.entrySet()) {
                                    body.append("Missing: ")
                                            .append(e.getValue())
                                            .append("  (scope '")
                                            .append(e.getKey())
                                            .append("')\n");
                                    Set<String> subs = missingConfigSubs.get(e.getKey());
                                    if (subs != null) {
                                        int n = 0;
                                        for (String s : subs) {
                                            if (n++ >= 5) {
                                                body.append("    ... and ")
                                                        .append(subs.size() - 5)
                                                        .append(" more\n");
                                                break;
                                            }
                                            body.append("    - ").append(s).append('\n');
                                        }
                                    }
                                }
                                Alert alert = new Alert(Alert.AlertType.WARNING);
                                alert.setTitle("Propagation Manager - missing config file(s)");
                                alert.setHeaderText("Cross-scope propagation needs source microscope config");
                                TextArea ta = new TextArea(body.toString());
                                ta.setEditable(false);
                                ta.setWrapText(true);
                                ta.setPrefRowCount(Math.min(
                                        20,
                                        6
                                                + missingConfigSubs.values().stream()
                                                        .mapToInt(Set::size)
                                                        .sum()));
                                alert.getDialogPane().setContent(ta);
                                alert.getDialogPane().setPrefWidth(620);
                                DialogOwner.own(alert);
                                alert.showAndWait();
                            });
                        }

                        // If the currently-open image's entry was written to during
                        // propagation, reload it in the viewer so the user sees the
                        // newly-deposited annotations without having to switch images.
                        if (openEntryAtStart != null && touchedEntries.contains(openEntryAtStart)) {
                            Platform.runLater(() -> {
                                try {
                                    qupath.openImageEntry(openEntryAtStart);
                                    appendStatus(
                                            results,
                                            "  (reloaded current image '" + openEntryAtStart.getImageName()
                                                    + "' to show new objects)\n");
                                } catch (Exception ex) {
                                    logger.warn("Could not reload image after propagation: {}", ex.getMessage());
                                    appendStatus(
                                            results,
                                            "  (note: switch off and back to '" + openEntryAtStart.getImageName()
                                                    + "' to see the new objects)\n");
                                }
                            });
                        }
                    } finally {
                        Platform.runLater(() -> {
                            progress.setVisible(false);
                            propagateBtn.setDisable(false);
                        });
                    }
                },
                "PropagationManager-Worker");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * Stamp the bounds of the currently-selected annotation on the open base
     * entry as ground-truth source rectangle on every sub-acquisition in
     * every checked group whose base matches the open entry. Saves and
     * syncs the project so the stamps survive reload.
     */
    private static void stampSourceRoi(
            QuPathGUI qupath, Project<BufferedImage> project, List<PropagationGroupItem> groups, TextArea results) {
        if (qupath.getImageData() == null) {
            DialogOwner.own(new Alert(
                            Alert.AlertType.WARNING, "No image is open. Open the unflipped base image first."))
                    .showAndWait();
            return;
        }
        ProjectImageEntry<BufferedImage> openEntry = project.getEntry(qupath.getImageData());
        if (openEntry == null) {
            DialogOwner.own(new Alert(Alert.AlertType.WARNING, "The open image is not a project entry."))
                    .showAndWait();
            return;
        }
        var selected = qupath.getImageData().getHierarchy().getSelectionModel().getSelectedObjects();
        if (selected == null || selected.size() != 1) {
            DialogOwner.own(new Alert(
                            Alert.AlertType.WARNING,
                            "Select exactly ONE annotation on the base image to use as the source rectangle, "
                                    + "then click again."))
                    .showAndWait();
            return;
        }
        ROI roi = selected.iterator().next().getROI();
        if (roi == null) {
            DialogOwner.own(new Alert(Alert.AlertType.WARNING, "Selected object has no ROI."))
                    .showAndWait();
            return;
        }
        double rx = roi.getBoundsX();
        double ry = roi.getBoundsY();
        double rw = roi.getBoundsWidth();
        double rh = roi.getBoundsHeight();
        if (rw <= 0 || rh <= 0) {
            DialogOwner.own(new Alert(Alert.AlertType.WARNING, "Selected ROI has zero area."))
                    .showAndWait();
            return;
        }
        String openBase = ImageMetadataManager.getBaseImage(openEntry);
        if (openBase == null || openBase.isEmpty()) {
            openBase = GeneralTools.stripExtension(openEntry.getImageName());
        }
        int stampedSubs = 0;
        int matchedGroups = 0;
        for (PropagationGroupItem grp : groups) {
            if (!grp.isSelected()) continue;
            if (!grp.getBaseName().equals(openBase)) continue;
            matchedGroups++;
            for (ProjectImageEntry<BufferedImage> sub : grp.getSubAcquisitions()) {
                // The sub-image has the orientation of the image it was acquired from.
                int rotation = 0;
                boolean[] parity = {false, false};
                String parentId = ImageMetadataManager.getOriginalImageId(sub);
                if (parentId != null) {
                    for (ProjectImageEntry<BufferedImage> sibling : grp.getSiblings()) {
                        if (parentId.equals(sibling.getID())) {
                            rotation = ImageMetadataManager.getRotationDeg(sibling);
                            parity = ImageMetadataManager.bakedParity(sibling);
                            break;
                        }
                    }
                }
                ImageMetadataManager.setSourceRoiPx(sub, rx, ry, rw, rh, parity[0], parity[1], rotation);
                stampedSubs++;
            }
        }
        try {
            project.syncChanges();
        } catch (Exception ex) {
            logger.warn("syncChanges after stamp failed: {}", ex.getMessage());
        }
        String msg;
        if (stampedSubs == 0) {
            msg = "No sub-acquisitions matched the open base '" + openBase
                    + "'. Check at least one group whose base matches the open image, then retry.";
        } else {
            msg = String.format(
                    "Stamped source ROI (%.0f, %.0f, %.0f x %.0f) onto %d sub(s) "
                            + "across %d group(s). Propagation in either direction now uses it.",
                    rx, ry, rw, rh, stampedSubs, matchedGroups);
        }
        results.appendText(msg + "\n");
        DialogOwner.own(new Alert(Alert.AlertType.INFORMATION, msg)).showAndWait();
    }

    private static void appendStatus(TextArea results, String s) {
        Platform.runLater(() -> results.appendText(s));
    }

    /**
     * The unflipped, unrotated base of a group: the entry annotations live on. Falls back to
     * the first entry that is not a Camera View companion, then to the first entry.
     */
    private static ProjectImageEntry<BufferedImage> pickBase(PropagationGroupItem grp) {
        List<ProjectImageEntry<BufferedImage>> siblings = grp.getSiblings();
        if (siblings.isEmpty()) return null;
        for (ProjectImageEntry<BufferedImage> s : siblings) {
            boolean[] parity = ImageMetadataManager.bakedParity(s);
            if (!ImageMetadataManager.isCameraView(s)
                    && ImageMetadataManager.getRotationDeg(s) == 0
                    && !parity[0]
                    && !parity[1]) {
                return s;
            }
        }
        for (ProjectImageEntry<BufferedImage> s : siblings) {
            if (!ImageMetadataManager.isCameraView(s)) return s;
        }
        return siblings.get(0);
    }

    /**
     * Remove every annotation/detection from {@code entry} whose class is in
     * {@code selectedClasses} (or whose class is null when {@code includeUnclassified}
     * is true). Saves the entry's image data after removal. Returns the number of
     * objects removed.
     *
     * <p>Used by the "Remove existing objects of copied classes" toggle to clear
     * stale propagation results before a re-propagation lands new copies.
     */
    private static int removeMatchingObjects(
            ProjectImageEntry<BufferedImage> entry, Set<PathClass> selectedClasses, boolean includeUnclassified)
            throws Exception {
        var data = entry.readImageData();
        try {
            var hierarchy = data.getHierarchy();
            List<PathObject> toRemove = new ArrayList<>();
            for (PathObject obj : hierarchy.getAllObjects(false)) {
                if (obj.isRootObject()) continue;
                PathClass pc = obj.getPathClass();
                boolean matches = (pc == null) ? includeUnclassified : selectedClasses.contains(pc);
                if (matches) toRemove.add(obj);
            }
            if (toRemove.isEmpty()) return 0;
            hierarchy.removeObjects(toRemove, true);
            entry.saveImageData(data);
            return toRemove.size();
        } finally {
            PropagationMapping.close(data);
        }
    }

    /** The measured displacement of a sub-image's content relative to where the mapping put it. */
    private record SiftShift(double dxUm, double dyUm, int inliers, double confidence) {}

    /** Thrown when a position cannot be refined; the message is shown to the user. */
    private static final class SiftSkip extends Exception {
        private static final long serialVersionUID = 1L;

        SiftSkip(String message) {
            super(message);
        }
    }

    /**
     * Match one region of a sub-image against the base region the mapping pairs it with.
     *
     * <p>The base region is re-oriented to the sub-image's axes first, because a mirrored
     * pair cannot be matched and a rotated pair gives an offset in the wrong axes.
     *
     * @param subRect [x, y, w, h] in sub-image pixels; clipped to the image here
     * @return how far the sub-image's content sits from the base content, in microns along
     *         the sub-image's axes (positive = right / down)
     */
    private static SiftShift measureSiftShift(
            qupath.lib.images.servers.ImageServer<BufferedImage> baseServer,
            double basePixelSize,
            ProjectImageEntry<BufferedImage> refSub,
            PropagationMapping mapping,
            double[] subRect)
            throws Exception {
        var mc = qupath.ext.qpsc.service.microscope.MicroscopeController.getInstance();
        var client = mc.getSocketClient();

        var refServer = refSub.readImageData().getServer();
        java.io.File baseTmp = null;
        java.io.File subTmp = null;
        try {
            double refPixelSize = refServer.getPixelCalibration().getAveragedPixelSizeMicrons();
            int subX = (int) Math.max(0, Math.floor(subRect[0]));
            int subY = (int) Math.max(0, Math.floor(subRect[1]));
            int subW = (int) Math.min(refServer.getWidth() - subX, Math.ceil(subRect[0] + subRect[2]) - subX);
            int subH = (int) Math.min(refServer.getHeight() - subY, Math.ceil(subRect[1] + subRect[3]) - subY);
            if (subW <= 0 || subH <= 0) throw new SiftSkip("sub-image region is empty after clipping");

            double[] onBase = PropagationMapping.boundsOf(mapping.subToBase(), new double[] {subX, subY, subW, subH});
            int baseX = (int) Math.max(0, Math.floor(onBase[0]));
            int baseY = (int) Math.max(0, Math.floor(onBase[1]));
            int baseW = (int) Math.min(baseServer.getWidth() - baseX, Math.ceil(onBase[0] + onBase[2]) - baseX);
            int baseH = (int) Math.min(baseServer.getHeight() - baseY, Math.ceil(onBase[1] + onBase[3]) - baseY);
            if (baseW <= 0 || baseH <= 0) throw new SiftSkip("base region is empty after clipping");

            baseTmp = java.io.File.createTempFile("sift_prop_base_", ".png");
            subTmp = java.io.File.createTempFile("sift_prop_sub_", ".png");
            BufferedImage baseImg = baseServer.readRegion(qupath.lib.regions.RegionRequest.createInstance(
                    baseServer.getPath(), 1.0, baseX, baseY, baseW, baseH));
            baseImg = PropagationMapping.orient(baseImg, mapping.baseToSub());
            javax.imageio.ImageIO.write(baseImg, "PNG", baseTmp);
            BufferedImage subImg = refServer.readRegion(
                    qupath.lib.regions.RegionRequest.createInstance(refServer.getPath(), 1.0, subX, subY, subW, subH));
            javax.imageio.ImageIO.write(subImg, "PNG", subTmp);

            String response = client.siftMatchTwoImages(
                    baseTmp.getAbsolutePath(),
                    subTmp.getAbsolutePath(),
                    basePixelSize,
                    refPixelSize,
                    false,
                    false,
                    PersistentPreferences.getPropSiftMinPixelSize(),
                    PersistentPreferences.getPropSiftRatioThreshold(),
                    PersistentPreferences.getPropSiftMinMatchCount(),
                    PersistentPreferences.getPropSiftContrastThreshold(),
                    PersistentPreferences.getPropSiftNFeatures(),
                    PersistentPreferences.getPropSiftMonoNormalization(),
                    PersistentPreferences.getPropSiftPercentileLow(),
                    PersistentPreferences.getPropSiftPercentileHigh(),
                    PersistentPreferences.isPropSiftClaheEnabled(),
                    PersistentPreferences.getPropSiftClaheClipLimit());
            if (!response.startsWith("SUCCESS:")) {
                throw new SiftSkip(response.startsWith("FAILED:") ? response.substring(7) : response);
            }
            String[] parts = response.substring(8).split("\\|");
            String[] offsets = parts[0].split(",");
            int inliers = 0;
            double confidence = 0;
            for (String part : parts) {
                if (part.startsWith("inliers:")) inliers = Integer.parseInt(part.substring(8));
                if (part.startsWith("confidence:")) confidence = Double.parseDouble(part.substring(11));
            }
            // The server reports the move that brings the second image onto the first, which
            // is the opposite of where the second image's content sits.
            return new SiftShift(-Double.parseDouble(offsets[0]), -Double.parseDouble(offsets[1]), inliers, confidence);
        } finally {
            if (baseTmp != null && !baseTmp.delete()) baseTmp.deleteOnExit();
            if (subTmp != null && !subTmp.delete()) subTmp.deleteOnExit();
            qupath.ext.qpsc.project.QPProjectFunctions.closeServerChain(refServer);
        }
    }

    /** Bounds of a set of objects, as [x, y, w, h], or null when none has a ROI. */
    private static double[] boundsOfObjects(List<PathObject> objects) {
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        for (PathObject o : objects) {
            ROI roi = o.getROI();
            if (roi == null) continue;
            minX = Math.min(minX, roi.getBoundsX());
            minY = Math.min(minY, roi.getBoundsY());
            maxX = Math.max(maxX, roi.getBoundsX() + roi.getBoundsWidth());
            maxY = Math.max(maxY, roi.getBoundsY() + roi.getBoundsHeight());
        }
        if (!Double.isFinite(minX)) return null;
        return new double[] {minX, minY, maxX - minX, maxY - minY};
    }

    /** The sub-acquisition at a position whose metadata {@code refKey} equals {@code refValue}. */
    private static ProjectImageEntry<BufferedImage> referenceSub(
            List<ProjectImageEntry<BufferedImage>> positionSubs, String refKey, String refValue) {
        for (ProjectImageEntry<BufferedImage> s : positionSubs) {
            String mv = s.getMetadata().get(refKey);
            if (mv != null && mv.equals(refValue)) return s;
        }
        return null;
    }

    private static boolean ensureSiftServer(TextArea results) {
        var mc = qupath.ext.qpsc.service.microscope.MicroscopeController.getInstance();
        if (mc.isConnected()) return true;
        try {
            mc.userTriggeredConnect();
            return true;
        } catch (Exception connectEx) {
            appendStatus(results, "  SIFT skipped: server not connected (" + connectEx.getMessage() + ")\n");
            return false;
        }
    }

    /**
     * Replace the objects named in {@code written} on an entry with copies moved by
     * {@code shift}, and save the entry.
     *
     * @return number of objects moved
     */
    private static int shiftWrittenObjects(
            ProjectImageEntry<BufferedImage> entry, List<PathObject> written, AffineTransform shift) throws Exception {
        Set<String> targetNames = new HashSet<>();
        for (PathObject p : written) targetNames.add(p.getName() == null ? "" : p.getName());
        var data = entry.readImageData();
        try {
            var hierarchy = data.getHierarchy();
            // The captured objects belong to an ImageData that has been saved and dropped, so the
            // freshly read copies are matched by name.
            List<PathObject> candidates = new ArrayList<>();
            for (PathObject existing : hierarchy.getAllObjects(false)) {
                if (existing.isRootObject() || existing.getROI() == null) continue;
                if (targetNames.contains(existing.getName() == null ? "" : existing.getName()))
                    candidates.add(existing);
            }
            List<PathObject> replacements = new ArrayList<>();
            for (PathObject existing : candidates) {
                try {
                    PathObject shifted =
                            qupath.lib.objects.PathObjectTools.transformObject(existing, shift, true, true);
                    if (shifted != null) replacements.add(shifted);
                } catch (Exception transEx) {
                    logger.debug("SIFT shift failed on object: {}", transEx.getMessage());
                }
            }
            if (replacements.isEmpty()) return 0;
            hierarchy.removeObjects(candidates, true);
            hierarchy.addObjects(replacements);
            entry.saveImageData(data);
            return replacements.size();
        } finally {
            PropagationMapping.close(data);
        }
    }

    /**
     * SIFT refinement after forward propagation.
     *
     * <p>Sub-acquisitions are grouped by {@code annotation_name}. For each position the
     * reference sub-image (metadata {@code refKey} = {@code refValue}) is matched against
     * the base region its mapping pairs it with, and the measured displacement is applied to
     * the objects just written on every sub-image at that position.
     */
    private static void runSiftRefinementForward(
            ProjectImageEntry<BufferedImage> base,
            Map<ProjectImageEntry<BufferedImage>, PropagationMapping> mappings,
            Map<ProjectImageEntry<BufferedImage>, List<PathObject>> propagatedPerSub,
            String refKey,
            String refValue,
            TextArea results,
            List<String> siftFailures,
            int[] refinedCountOut,
            int[] attemptedCountOut,
            Set<ProjectImageEntry<BufferedImage>> touchedEntries)
            throws Exception {
        Map<String, List<ProjectImageEntry<BufferedImage>>> byPosition = new LinkedHashMap<>();
        for (ProjectImageEntry<BufferedImage> sub : propagatedPerSub.keySet()) {
            String pos = sub.getMetadata().get(ImageMetadataManager.ANNOTATION_NAME);
            if (pos == null) pos = "(no annotation_name)";
            byPosition.computeIfAbsent(pos, k -> new ArrayList<>()).add(sub);
        }
        appendStatus(results, "  --- SIFT refinement (forward) ---\n");
        if (!ensureSiftServer(results)) {
            for (String position : byPosition.keySet()) siftFailures.add(position + ": server not connected");
            attemptedCountOut[0] += byPosition.size();
            return;
        }

        var baseServer = base.readImageData().getServer();
        try {
            double basePixelSize = baseServer.getPixelCalibration().getAveragedPixelSizeMicrons();
            if (Double.isNaN(basePixelSize) || basePixelSize <= 0) {
                appendStatus(results, "  SIFT refinement skipped: base has no pixel size\n");
                return;
            }
            double searchMarginUm = PersistentPreferences.getPropSiftSearchMarginUm();

            for (Map.Entry<String, List<ProjectImageEntry<BufferedImage>>> posEntry : byPosition.entrySet()) {
                String position = posEntry.getKey();
                List<ProjectImageEntry<BufferedImage>> positionSubs = posEntry.getValue();
                attemptedCountOut[0]++;
                try {
                    ProjectImageEntry<BufferedImage> refSub = referenceSub(positionSubs, refKey, refValue);
                    if (refSub == null) {
                        throw new SiftSkip(String.format("no sub matches %s=%s", refKey, refValue));
                    }
                    List<PathObject> refObjs = propagatedPerSub.get(refSub);
                    double[] rect = refObjs == null ? null : boundsOfObjects(refObjs);
                    if (rect == null) throw new SiftSkip("reference sub had no propagated objects");
                    PropagationMapping mapping = mappings.get(refSub);
                    double refPixelSize =
                            PropagationMapping.ImageFacts.read(refSub).pixelSizeUm();
                    double margin = searchMarginUm / refPixelSize;
                    double[] subRect = {rect[0] - margin, rect[1] - margin, rect[2] + 2 * margin, rect[3] + 2 * margin};

                    SiftShift shift = measureSiftShift(baseServer, basePixelSize, refSub, mapping, subRect);

                    int objsTranslated = 0;
                    for (ProjectImageEntry<BufferedImage> sib : positionSubs) {
                        List<PathObject> sibObjs = propagatedPerSub.get(sib);
                        if (sibObjs == null || sibObjs.isEmpty()) continue;
                        double sibPixelSize =
                                PropagationMapping.ImageFacts.read(sib).pixelSizeUm();
                        if (Double.isNaN(sibPixelSize) || sibPixelSize <= 0) continue;
                        int moved = shiftWrittenObjects(
                                sib,
                                sibObjs,
                                AffineTransform.getTranslateInstance(
                                        shift.dxUm() / sibPixelSize, shift.dyUm() / sibPixelSize));
                        if (moved > 0) touchedEntries.add(sib);
                        objsTranslated += moved;
                    }
                    refinedCountOut[0]++;
                    appendStatus(
                            results,
                            String.format(
                                    "    %s: moved (%.2f, %.2f) um, inliers=%d, conf=%.2f, "
                                            + "applied to %d object(s) across %d sub(s)%n",
                                    position,
                                    shift.dxUm(),
                                    shift.dyUm(),
                                    shift.inliers(),
                                    shift.confidence(),
                                    objsTranslated,
                                    positionSubs.size()));
                } catch (SiftSkip skip) {
                    siftFailures.add(position + ": " + skip.getMessage());
                    appendStatus(results, "    " + position + ": SKIP (" + skip.getMessage() + ")\n");
                } catch (Exception ex) {
                    String reason = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                    siftFailures.add(position + ": " + reason);
                    appendStatus(results, "    " + position + ": SIFT FAILED (" + reason + ")\n");
                    logger.warn("SIFT refinement failed for position {}: {}", position, reason, ex);
                }
            }
        } finally {
            qupath.ext.qpsc.project.QPProjectFunctions.closeServerChain(baseServer);
        }
    }

    /**
     * SIFT refinement after back propagation.
     *
     * <p>For each position the reference sub-image is matched against the base around the
     * objects just written there. The measured displacement is carried into base pixels
     * through the sub-image's mapping, and into each companion's pixels through that
     * companion's rotation and mirror.
     */
    private static void runSiftRefinementBack(
            ProjectImageEntry<BufferedImage> base,
            PropagationMapping.ImageFacts baseFacts,
            Map<ProjectImageEntry<BufferedImage>, PropagationMapping> mappings,
            Map<ProjectImageEntry<BufferedImage>, Map<ProjectImageEntry<BufferedImage>, List<PathObject>>>
                    writtenPerSub,
            String refKey,
            String refValue,
            TextArea results,
            List<String> siftFailures,
            int[] refinedCountOut,
            int[] attemptedCountOut,
            Set<ProjectImageEntry<BufferedImage>> touchedEntries)
            throws Exception {
        Map<String, List<ProjectImageEntry<BufferedImage>>> subsByPosition = new LinkedHashMap<>();
        for (ProjectImageEntry<BufferedImage> sub : writtenPerSub.keySet()) {
            String pos = sub.getMetadata().get(ImageMetadataManager.ANNOTATION_NAME);
            if (pos == null) pos = "(no annotation_name)";
            subsByPosition.computeIfAbsent(pos, k -> new ArrayList<>()).add(sub);
        }
        appendStatus(results, "  --- SIFT refinement (back) ---\n");
        if (!ensureSiftServer(results)) {
            for (String position : subsByPosition.keySet()) siftFailures.add(position + ": server not connected");
            attemptedCountOut[0] += subsByPosition.size();
            return;
        }
        double basePixelSize = baseFacts.pixelSizeUm();
        if (Double.isNaN(basePixelSize) || basePixelSize <= 0) {
            appendStatus(results, "  SIFT refinement skipped: base has no pixel size\n");
            return;
        }
        double marginBasePx = PersistentPreferences.getPropSiftSearchMarginUm() / basePixelSize;

        var baseServer = base.readImageData().getServer();
        try {
            for (Map.Entry<String, List<ProjectImageEntry<BufferedImage>>> posEntry : subsByPosition.entrySet()) {
                String position = posEntry.getKey();
                List<ProjectImageEntry<BufferedImage>> positionSubs = posEntry.getValue();
                attemptedCountOut[0]++;
                try {
                    ProjectImageEntry<BufferedImage> refSub = referenceSub(positionSubs, refKey, refValue);
                    if (refSub == null) {
                        throw new SiftSkip(String.format("no sub matches %s=%s", refKey, refValue));
                    }
                    // Everything written at this position, by target entry.
                    Map<ProjectImageEntry<BufferedImage>, List<PathObject>> writtenAtPos = new LinkedHashMap<>();
                    for (ProjectImageEntry<BufferedImage> s : positionSubs) {
                        Map<ProjectImageEntry<BufferedImage>, List<PathObject>> perEntry = writtenPerSub.get(s);
                        if (perEntry == null) continue;
                        perEntry.forEach((entry, objs) -> writtenAtPos
                                .computeIfAbsent(entry, k -> new ArrayList<>())
                                .addAll(objs));
                    }
                    List<PathObject> onBase = writtenAtPos.get(base);
                    double[] rect = onBase == null ? null : boundsOfObjects(onBase);
                    if (rect == null) throw new SiftSkip("no base objects from this position");

                    PropagationMapping mapping = mappings.get(refSub);
                    double[] baseRect = {
                        rect[0] - marginBasePx,
                        rect[1] - marginBasePx,
                        rect[2] + 2 * marginBasePx,
                        rect[3] + 2 * marginBasePx
                    };
                    double[] subRect = PropagationMapping.boundsOf(mapping.baseToSub(), baseRect);
                    SiftShift shift = measureSiftShift(baseServer, basePixelSize, refSub, mapping, subRect);

                    // The sub-image's content sits (dx, dy) from where the mapping put it, so
                    // objects drawn on it belong that much the other way on the base.
                    double refPixelSize =
                            PropagationMapping.ImageFacts.read(refSub).pixelSizeUm();
                    double[] baseShift = {-shift.dxUm() / refPixelSize, -shift.dyUm() / refPixelSize};
                    PropagationMapping.linearPart(mapping.subToBase()).transform(baseShift, 0, baseShift, 0, 1);

                    int objsTranslated = 0;
                    for (Map.Entry<ProjectImageEntry<BufferedImage>, List<PathObject>> target :
                            writtenAtPos.entrySet()) {
                        ProjectImageEntry<BufferedImage> targetEntry = target.getKey();
                        double[] v = baseShift.clone();
                        if (!targetEntry.getID().equals(base.getID())) {
                            boolean[] parity = ImageMetadataManager.bakedParity(targetEntry);
                            AffineTransform toCompanion = PropagationMapping.baseToWorking(
                                    ImageMetadataManager.getRotationDeg(targetEntry),
                                    parity[0],
                                    parity[1],
                                    baseFacts.width(),
                                    baseFacts.height());
                            PropagationMapping.linearPart(toCompanion).transform(v, 0, v, 0, 1);
                        }
                        int moved = shiftWrittenObjects(
                                targetEntry, target.getValue(), AffineTransform.getTranslateInstance(v[0], v[1]));
                        if (moved > 0) touchedEntries.add(targetEntry);
                        objsTranslated += moved;
                    }
                    refinedCountOut[0]++;
                    appendStatus(
                            results,
                            String.format(
                                    "    %s: moved (%.1f, %.1f) base px, inliers=%d, conf=%.2f, "
                                            + "applied to %d object(s) across %d entry(ies)%n",
                                    position,
                                    baseShift[0],
                                    baseShift[1],
                                    shift.inliers(),
                                    shift.confidence(),
                                    objsTranslated,
                                    writtenAtPos.size()));
                } catch (SiftSkip skip) {
                    siftFailures.add(position + ": " + skip.getMessage());
                    appendStatus(results, "    " + position + ": SKIP (" + skip.getMessage() + ")\n");
                } catch (Exception ex) {
                    String reason = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                    siftFailures.add(position + ": " + reason);
                    appendStatus(results, "    " + position + ": SIFT FAILED (" + reason + ")\n");
                    logger.warn("SIFT back-refinement failed for position {}: {}", position, reason, ex);
                }
            }
        } finally {
            qupath.ext.qpsc.project.QPProjectFunctions.closeServerChain(baseServer);
        }
    }
}
