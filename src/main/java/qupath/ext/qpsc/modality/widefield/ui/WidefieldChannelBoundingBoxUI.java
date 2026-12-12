package qupath.ext.qpsc.modality.widefield.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.beans.Observable;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.BooleanBinding;
import javafx.beans.value.ObservableBooleanValue;
import javafx.geometry.HPos;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.control.Spinner;
import javafx.scene.control.SpinnerValueFactory;
import javafx.scene.control.TextInputDialog;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.modality.ModalityHandler;
import qupath.ext.qpsc.modality.ModalityRegistry;
import qupath.ext.qpsc.modality.widefield.IntensityLimits;
import qupath.ext.qpsc.modality.widefield.WidefieldChannelPresetStore;
import qupath.ext.qpsc.modality.widefield.WidefieldChannelPresetStore.ChannelState;
import qupath.ext.qpsc.modality.widefield.WidefieldChannelPresetStore.DecodedPreset;
import qupath.ext.qpsc.model.Channel;
import qupath.ext.qpsc.model.PropertyRef;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.service.mda.MdaExportAction;
import qupath.ext.qpsc.service.mda.MdaExportContext;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.ui.DialogOwner;
import qupath.ext.qpsc.ui.UIFunctions;
import qupath.ext.qpsc.ui.UserErrors;
import qupath.ext.qpsc.ui.liveviewer.LiveViewerWindow;
import qupath.ext.qpsc.utilities.MinorFunctions;

/**
 * Generic channel selection UI for multi-channel widefield modalities
 * (e.g. widefield immunofluorescence).
 *
 * <p>Shows one row per channel from the first widefield modality declared
 * with a channel library in the microscope YAML, letting the user toggle
 * each channel and override its exposure per-acquisition. All UI content is
 * driven by the config file -- there is nothing vendor-specific in this
 * class.
 *
 * <p>The UI has a master "Customize channel selection" checkbox. When
 * unchecked (default), the workflow uses all channels from the library
 * with their config-declared exposures -- persisted per-channel edits are
 * ignored. When checked, the user's selection map is honored and empty
 * selections are treated as an error (refuses to start the acquisition).
 *
 * <p>Reuses {@link ModalityHandler.BoundingBoxUI#getAngleOverrides()} to
 * return selections. Return semantics:
 * <ul>
 *   <li>{@code null} -- no library loaded, OR master override is unchecked;
 *       caller should use library defaults.</li>
 *   <li>non-empty map -- user has selected channels; keys are channel ids,
 *       values are per-channel exposures in milliseconds.</li>
 *   <li>empty map -- master override is checked but user selected zero
 *       channels; caller must refuse to start the acquisition.</li>
 * </ul>
 */
public class WidefieldChannelBoundingBoxUI
        implements ModalityHandler.BoundingBoxUI, qupath.ext.qpsc.service.mda.MdaExportable {

    private static final Logger logger = LoggerFactory.getLogger(WidefieldChannelBoundingBoxUI.class);

    private static final String PREF_KEY_PREFIX = "widefield.channel.";
    private static final String PREF_KEY_MASTER = PREF_KEY_PREFIX + "master_override_enabled";
    private static final String PREF_KEY_FOCUS_CHANNEL = PREF_KEY_PREFIX + "focus_channel";
    private static final String ALIGN_TOOLTIP =
            "Channels to line the tiles up on when stitching (content-based tile registration).\n"
                    + "None ticked: the focus channel; with no focus channel, a merge of all channels.\n"
                    + "One ticked: that channel only.\n"
                    + "Several ticked: a merge of them, each scaled once for the whole dataset\n"
                    + "so a dim channel counts as much as a bright one. A merge reads every ticked\n"
                    + "channel at every seam, so it takes longer than a single channel.\n"
                    + "Every channel is placed using the same result.";
    // Dedicated focus channel (opt-in): autofocus runs on this channel at its own,
    // usually shorter, exposure. Persisted so the setup survives a dialog reopen.
    private static final String AF_ENABLED = "enabled";
    private static final String AF_ID = "id";
    private static final String AF_EXPOSURE = "exposure_ms";
    private static final String AF_INTENSITY = "intensity";

    /**
     * True for the LC-PolScope state picker ({@link #useEqualExposureStates}): every state is
     * acquired at one exposure, so the dialog is always "customized" and the focus controls must
     * not wait for the hidden master override.
     */
    private final javafx.beans.property.BooleanProperty equalExposureMode =
            new javafx.beans.property.SimpleBooleanProperty(false);

    private Node afIntensityLabel;

    private CheckBox afChannelEnabled;
    private ComboBox<String> afChannelCombo;
    private Spinner<Double> afChannelExposure;
    private Spinner<Double> afChannelIntensity;
    // Named-preset persistence lives in WidefieldChannelPresetStore so the
    // Live Viewer's Camera tab can share the same store.

    private final VBox root;
    private final CheckBox masterOverride;
    // Kept so equal-exposure mode can retitle the panel and hide columns.
    private Label titleLabel;
    private GridPane channelGrid;
    private HBox presetBarNode;
    // Equal-exposure mode (LC-PolScope): every state is acquired, at ONE exposure from
    // sharedExposure. Null in the ordinary channel picker.
    private Spinner<Double> sharedExposure;
    private final LinkedHashMap<String, CheckBox> channelCheckboxes = new LinkedHashMap<>();
    private final LinkedHashMap<String, Spinner<Double>> channelExposures = new LinkedHashMap<>();
    // Seeded only for channels whose library entry declares an intensity_property.
    // Channels without intensity control have no spinner here.
    private final LinkedHashMap<String, Spinner<Double>> channelIntensities = new LinkedHashMap<>();
    private final LinkedHashMap<String, Double> defaultIntensities = new LinkedHashMap<>();
    // Focus-channel radio buttons (one per row, mutually exclusive via ToggleGroup).
    // Only enabled when 2+ channels are selected -- with one channel there's no
    // choice to make. The selected channel is collected first per tile so its
    // hardware state is the same one autofocus runs against.
    private final LinkedHashMap<String, javafx.scene.control.RadioButton> channelFocusRadios = new LinkedHashMap<>();
    private final javafx.scene.control.ToggleGroup focusToggleGroup = new javafx.scene.control.ToggleGroup();
    // Per-channel "split out" checkboxes. Checked => that channel is written as
    // its own stitched file instead of being merged into one multichannel file.
    private final LinkedHashMap<String, CheckBox> channelSplitCheckboxes = new LinkedHashMap<>();
    // Per-channel "Align" checkboxes: which channel(s) tile registration measures seams on.
    // None ticked => the focus channel; one => that channel; several => a normalized merge.
    private final LinkedHashMap<String, CheckBox> channelAlignCheckboxes = new LinkedHashMap<>();
    // Channel definitions retained so the Test button can look up
    // intensity_property and the preset save/load can capture per-channel state.
    private final LinkedHashMap<String, Channel> channelDefs = new LinkedHashMap<>();
    // Modality the channel library was sourced from -- needed to resolve the
    // APPLYCH acquisition_profiles key when the Test button fires.
    private String loadedModality;
    private ComboBox<String> presetCombo;
    private Label statusLabel;
    private boolean suppressPresetComboListener = false;
    // Updated when the per-row checkboxes flip; consumers bind their disable
    // state to this so the loop-order toggle vanishes for single-channel runs.
    private BooleanBinding multipleChannelsSelectedBinding;
    // "Save as MicroManager MDA..." button. Always built but hidden until the
    // parent dialog installs an MdaExportContext supplier so the button has
    // access to the current sample / region / cmdBuilder state.
    private Button saveMdaButton;
    private Supplier<MdaExportContext> mdaContextSupplier;

    public WidefieldChannelBoundingBoxUI() {
        this((String) null);
    }

    /**
     * The picker over one modality's channel library.
     *
     * @param modality the modality key in the YAML (matched ignoring case); null takes the
     *     first modality that declares channels, which is only right on a config with one
     */
    public WidefieldChannelBoundingBoxUI(String modality) {
        this(null, null, modality);
    }

    /**
     * Builds the picker over a given channel library instead of the active microscope's. For
     * tests: the public constructor reads the microscope config from a persistent preference,
     * which a test must not write.
     *
     * @param injectedLibrary the channels to show, or null to load the active config's
     * @param injectedModality the modality they belong to (for the focus default), or null
     */
    WidefieldChannelBoundingBoxUI(List<Channel> injectedLibrary, String injectedModality) {
        this(injectedLibrary, injectedModality, null);
    }

    private WidefieldChannelBoundingBoxUI(List<Channel> injectedLibrary, String injectedModality, String modality) {
        root = new VBox(5);

        Label title = new Label("Fluorescence Channels");
        title.getStyleClass().add("acq-strong");
        titleLabel = title;

        List<Channel> library;
        if (injectedLibrary != null) {
            library = injectedLibrary;
            loadedModality = injectedModality;
        } else {
            library = loadChannelLibrary(modality);
        }
        if (library.isEmpty()) {
            Label empty = new Label("No fluorescence channels configured for this microscope.\n"
                    + "Contact facility staff to add a 'channels' list under\n"
                    + "modalities.<widefield-modality>.channels in the YAML.");
            empty.getStyleClass().add("q-note");
            root.getChildren().addAll(new Separator(), title, empty);
            masterOverride = null;
            return;
        }

        boolean masterEnabled =
                Boolean.parseBoolean(PersistentPreferences.getStringPreference(PREF_KEY_MASTER, "false"));
        masterOverride = new CheckBox("Customize channel selection for this acquisition");
        masterOverride.setSelected(masterEnabled);
        masterOverride.setTooltip(
                new Tooltip("Unchecked: acquire every channel in the library with default exposures.\n"
                        + "Checked: pick which channels to acquire and override exposures.\n"
                        + "When checked, deselecting all channels blocks the acquisition."));
        masterOverride
                .selectedProperty()
                .addListener((obs, oldVal, newVal) ->
                        PersistentPreferences.setStringPreference(PREF_KEY_MASTER, String.valueOf(newVal)));

        GridPane grid = new GridPane();
        // Tight columns only when the panel is narrow (an 80 % wide acquisition dialog).
        grid.hgapProperty()
                .bind(javafx.beans.binding.Bindings.when(grid.widthProperty().greaterThan(460))
                        .then(10.0)
                        .otherwise(4.0));
        grid.setVgap(5);
        channelGrid = grid;

        // Columns: checkbox | name (grow) | exposure | intensity | focus radio
        ColumnConstraints col0 = new ColumnConstraints();
        col0.setHalignment(HPos.CENTER);
        ColumnConstraints col1 = new ColumnConstraints();
        col1.setHgrow(Priority.ALWAYS);
        col1.setFillWidth(true);
        ColumnConstraints col2 = new ColumnConstraints();
        col2.setHalignment(HPos.RIGHT);
        ColumnConstraints col3 = new ColumnConstraints();
        col3.setHalignment(HPos.RIGHT);
        ColumnConstraints col4 = new ColumnConstraints();
        col4.setHalignment(HPos.CENTER);
        ColumnConstraints col5 = new ColumnConstraints();
        col5.setHalignment(HPos.CENTER);
        ColumnConstraints col6 = new ColumnConstraints();
        col6.setHalignment(HPos.CENTER);
        grid.getColumnConstraints().addAll(col0, col1, col2, col3, col4, col5, col6);

        grid.add(boldLabel("Use"), 0, 0);
        grid.add(boldLabel("Channel"), 1, 0);
        // Two lines: on one, the header is wider than the spinners under it.
        grid.add(boldLabel("Exposure\n(ms)"), 2, 0);
        grid.add(boldLabel("Intensity"), 3, 0);
        grid.add(boldLabel("Focus"), 4, 0);
        Label splitHeader = boldLabel("Split");
        splitHeader.setTooltip(new Tooltip("Write this channel as its own separate stitched file.\n"
                + "Unchecked channels are merged into one multichannel file."));
        grid.add(splitHeader, 5, 0);
        Label alignHeader = boldLabel("Align");
        alignHeader.setTooltip(new Tooltip(ALIGN_TOOLTIP));
        grid.add(alignHeader, 6, 0);

        // Persisted last focus-channel selection from a previous run.
        String savedFocusChannel = PersistentPreferences.getStringPreference(PREF_KEY_FOCUS_CHANNEL, "");

        int row = 1;
        for (Channel channel : library) {
            String id = channel.id();
            String selectedPrefKey = PREF_KEY_PREFIX + id + ".selected";
            String exposurePrefKey = PREF_KEY_PREFIX + id + ".exposure_ms";
            String intensityPrefKey = PREF_KEY_PREFIX + id + ".intensity";

            boolean selected =
                    Boolean.parseBoolean(PersistentPreferences.getStringPreference(selectedPrefKey, "false"));
            double exposure;
            try {
                exposure = Double.parseDouble(PersistentPreferences.getStringPreference(
                        exposurePrefKey, String.valueOf(channel.defaultExposureMs())));
            } catch (NumberFormatException e) {
                exposure = channel.defaultExposureMs();
            }

            CheckBox cb = new CheckBox();
            cb.setSelected(selected);
            cb.setTooltip(new Tooltip("Include " + channel.displayName() + " in this acquisition"));

            Label nameLabel = new Label(channel.displayName());
            nameLabel.setMaxWidth(Double.MAX_VALUE);
            // The name column gives way first in a narrow window: long names wrap.
            nameLabel.setWrapText(true);
            nameLabel.setMinWidth(60);

            Spinner<Double> expSpinner = new Spinner<>();
            expSpinner.setValueFactory(new SpinnerValueFactory.DoubleSpinnerValueFactory(0.1, 60000.0, exposure, 10.0));
            expSpinner.setEditable(true);
            expSpinner.setPrefWidth(88);
            // A squeezed spinner hides digits; the name column gives way instead.
            expSpinner.setMinWidth(Region.USE_PREF_SIZE);
            expSpinner.setTooltip(new Tooltip("Camera exposure for this channel.\n"
                    + "Default from YAML (with profile overrides): " + channel.defaultExposureMs() + " ms"));
            commitOnFocusLost(expSpinner);

            // Spinner enabled only when master override is on AND the channel row is selected.
            expSpinner
                    .disableProperty()
                    .bind(masterOverride
                            .selectedProperty()
                            .not()
                            .or(cb.selectedProperty().not()));
            cb.disableProperty().bind(masterOverride.selectedProperty().not());

            cb.selectedProperty()
                    .addListener((obs, oldVal, newVal) ->
                            PersistentPreferences.setStringPreference(selectedPrefKey, String.valueOf(newVal)));
            expSpinner.valueProperty().addListener((obs, oldVal, newVal) -> {
                if (newVal != null) {
                    PersistentPreferences.setStringPreference(exposurePrefKey, String.valueOf(newVal));
                }
            });

            grid.add(cb, 0, row);
            grid.add(nameLabel, 1, row);
            grid.add(expSpinner, 2, row);

            // Intensity spinner: only created for channels that declared an
            // intensity_property in YAML. For channels without one (e.g. legacy
            // modalities), insert a placeholder label so column alignment is
            // preserved without leaking null spinners into the override map.
            double defaultIntensity = channel.currentIntensityValue();
            if (channel.intensityProperty() != null && !Double.isNaN(defaultIntensity)) {
                double intensity;
                try {
                    intensity = Double.parseDouble(PersistentPreferences.getStringPreference(
                            intensityPrefKey, String.valueOf(defaultIntensity)));
                } catch (NumberFormatException e) {
                    intensity = defaultIntensity;
                }

                Spinner<Double> intensitySpinner = new Spinner<>();
                // LED / lamp intensities vary wildly across vendors -- span 0..65535
                // to cover 8-bit DACs, 16-bit DACs, and normalized-float controllers
                // at 1% granularity. UI clamping is soft; real validation lives in
                // the hardware layer.
                intensitySpinner.setValueFactory(
                        new SpinnerValueFactory.DoubleSpinnerValueFactory(0.0, 65535.0, intensity, 1.0));
                intensitySpinner.setEditable(true);
                intensitySpinner.setPrefWidth(76);
                intensitySpinner.setMinWidth(Region.USE_PREF_SIZE);
                intensitySpinner.setTooltip(new Tooltip(
                        String.format("Override for %s (default: %s)", channel.intensityProperty(), defaultIntensity)));
                commitOnFocusLost(intensitySpinner);

                intensitySpinner
                        .disableProperty()
                        .bind(masterOverride
                                .selectedProperty()
                                .not()
                                .or(cb.selectedProperty().not()));

                intensitySpinner.valueProperty().addListener((obs, oldVal, newVal) -> {
                    if (newVal != null) {
                        PersistentPreferences.setStringPreference(intensityPrefKey, String.valueOf(newVal));
                    }
                });

                grid.add(intensitySpinner, 3, row);
                channelIntensities.put(id, intensitySpinner);
                defaultIntensities.put(id, defaultIntensity);
            } else {
                Label placeholder = new Label("-");
                placeholder.getStyleClass().add("q-note");
                placeholder.setTooltip(new Tooltip("This channel has no intensity_property declared in the YAML, "
                        + "so there is no runtime intensity knob for it."));
                grid.add(placeholder, 3, row);
            }

            // Focus-channel radio button. Disabled until 2+ channels are
            // selected (with 1 channel there's no choice). Restored from
            // last-run preference if present, otherwise the first channel
            // wins by default after the loop ends.
            javafx.scene.control.RadioButton focusRadio = new javafx.scene.control.RadioButton();
            focusRadio.setToggleGroup(focusToggleGroup);
            focusRadio.setTooltip(new Tooltip("Use " + channel.displayName() + " as the autofocus reference channel.\n"
                    + "The focus channel is collected first per tile so its hardware state\n"
                    + "matches the autofocus snap, avoiding a second hardware switch."));
            // Focus radio is enabled only when this channel row is selected
            // AND at least one OTHER channel is also selected (so there's
            // an actual choice to make). Single-channel runs hide the
            // focus selection entirely.
            focusRadio
                    .disableProperty()
                    .bind(masterOverride
                            .selectedProperty()
                            .not()
                            .or(cb.selectedProperty().not()));
            if (savedFocusChannel != null && savedFocusChannel.equals(id) && isFocusCandidate(id)) {
                focusRadio.setSelected(true);
            }
            focusRadio.selectedProperty().addListener((obs, oldVal, newVal) -> {
                if (Boolean.TRUE.equals(newVal)) {
                    PersistentPreferences.setStringPreference(PREF_KEY_FOCUS_CHANNEL, id);
                }
            });
            grid.add(focusRadio, 4, row);
            channelFocusRadios.put(id, focusRadio);

            // "Split out" checkbox: when checked, this channel is stitched into
            // its own file rather than merged. Enabled only when the row is
            // selected and the master override is on. Persisted per-channel.
            String splitPrefKey = PREF_KEY_PREFIX + id + ".split";
            CheckBox splitCb = new CheckBox();
            splitCb.setSelected(Boolean.parseBoolean(PersistentPreferences.getStringPreference(splitPrefKey, "false")));
            splitCb.setTooltip(new Tooltip("Write " + channel.displayName() + " as its own separate stitched file.\n"
                    + "Leave unchecked to merge it into one multichannel file with the other channels."));
            splitCb.disableProperty()
                    .bind(masterOverride
                            .selectedProperty()
                            .not()
                            .or(cb.selectedProperty().not()));
            splitCb.selectedProperty()
                    .addListener((obs, oldVal, newVal) ->
                            PersistentPreferences.setStringPreference(splitPrefKey, String.valueOf(newVal)));
            grid.add(splitCb, 5, row);
            channelSplitCheckboxes.put(id, splitCb);

            // "Align" checkbox: tile registration measures seams on the ticked channel(s).
            // Same enable rule and per-channel persistence as Split.
            String alignPrefKey = PREF_KEY_PREFIX + id + ".align";
            CheckBox alignCb = new CheckBox();
            alignCb.setSelected(Boolean.parseBoolean(PersistentPreferences.getStringPreference(alignPrefKey, "false")));
            alignCb.setTooltip(
                    new Tooltip("Measure tile overlaps on " + channel.displayName() + ".\n\n" + ALIGN_TOOLTIP));
            alignCb.disableProperty()
                    .bind(masterOverride
                            .selectedProperty()
                            .not()
                            .or(cb.selectedProperty().not()));
            alignCb.selectedProperty()
                    .addListener((obs, oldVal, newVal) ->
                            PersistentPreferences.setStringPreference(alignPrefKey, String.valueOf(newVal)));
            grid.add(alignCb, 6, row);
            channelAlignCheckboxes.put(id, alignCb);

            channelCheckboxes.put(id, cb);
            channelExposures.put(id, expSpinner);
            channelDefs.put(id, channel);
            row++;
        }

        // Narrow the intensity spinners to what Micro-Manager will actually accept for each
        // channel's intensity_property. Runs off the FX thread and leaves the built-in range
        // alone when the scope is not connected or the property has no limits.
        IntensityLimits.applyAsync(channelDefs, channelIntensities, msg -> setStatus(msg, false));

        // After all rows are built, ensure exactly one focus radio is selected. The
        // modality handler decides the default rather than this dialog: library order is
        // right for fluorescence, where any channel with signal is a usable focus target,
        // but wrong for modalities whose first channel is unsuitable -- LC-PolScope's
        // State0 is the extinction state and is near-black by construction. Falls back to
        // library order if the handler expresses no preference.
        if (focusToggleGroup.getSelectedToggle() == null && !channelFocusRadios.isEmpty()) {
            String preferred = null;
            if (loadedModality != null) {
                try {
                    preferred = ModalityRegistry.getHandler(loadedModality).defaultFocusChannelId(library);
                } catch (Exception e) {
                    logger.debug("Focus-channel default lookup failed for '{}': {}", loadedModality, e.getMessage());
                }
            }
            javafx.scene.control.RadioButton preferredRadio =
                    preferred == null ? null : channelFocusRadios.get(preferred);
            if (preferredRadio != null) {
                preferredRadio.setSelected(true);
            } else {
                channelFocusRadios.values().iterator().next().setSelected(true);
            }
        }

        // Wire the "2+ channels selected" binding now that all checkboxes exist.
        // Re-evaluates whenever any per-row checkbox flips. Consumers (e.g. the
        // loop-order toggle in the parent dialog) bind their disable state to
        // this so the toggle disappears for single-channel runs.
        Observable[] cbDeps = channelCheckboxes.values().stream()
                .map(CheckBox::selectedProperty)
                .toArray(Observable[]::new);
        multipleChannelsSelectedBinding = Bindings.createBooleanBinding(
                () -> {
                    int count = 0;
                    for (CheckBox cb : channelCheckboxes.values()) {
                        if (cb.isSelected()) {
                            count++;
                            if (count >= 2) {
                                return true;
                            }
                        }
                    }
                    return false;
                },
                cbDeps);

        Label hint = new Label(String.format(
                "Library has %d channels. Default mode uses all of them at YAML exposures.", library.size()));
        hint.getStyleClass().add("q-note");

        Node focusChannelBar = buildFocusChannelBar();
        HBox presetBar = buildPresetBar();
        presetBarNode = presetBar;
        HBox testBar = buildTestBar();
        HBox mdaBar = buildMdaBar();
        statusLabel = new Label();
        statusLabel.getStyleClass().add("acq-small");
        statusLabel.setWrapText(true);

        root.getChildren()
                .addAll(
                        new Separator(),
                        title,
                        masterOverride,
                        grid,
                        focusChannelBar,
                        presetBar,
                        testBar,
                        mdaBar,
                        statusLabel,
                        hint);
    }

    /**
     * Turns the picker into one for states that must all be acquired at one exposure
     * (LC-PolScope): every state is always included, a single exposure applies to all of them,
     * and the per-channel Use, Exposure, Intensity and Split columns and the preset bar are
     * hidden. Focus and Align stay, because which state to focus and register on is a real
     * choice (never the extinction state).
     *
     * <p>Exists because the ordinary picker let each LC state take its own exposure, and an
     * unequal set rescales one row of the reconstruction's instrument matrix and biases every
     * retardance and orientation with nothing to see in the images. The exposure starts from the
     * YAML each time rather than from a saved preference, so the configuration -- which the
     * calibration's Apply and the background collection both read -- stays the source of truth.
     *
     * @param title the panel title, e.g. "LC-PolScope states"
     */
    public void useEqualExposureStates(String title) {
        if (channelGrid == null || channelDefs.isEmpty()) {
            return;
        }
        titleLabel.setText(title);
        if (masterOverride != null) {
            masterOverride.setVisible(false);
            masterOverride.setManaged(false);
        }
        if (presetBarNode != null) {
            presetBarNode.setVisible(false);
            presetBarNode.setManaged(false);
        }
        double yamlExposure = channelDefs.values().stream()
                .mapToDouble(Channel::defaultExposureMs)
                .max()
                .orElse(50.0);
        for (Node node : channelGrid.getChildren()) {
            Integer column = GridPane.getColumnIndex(node);
            int col = column == null ? 0 : column;
            if (col == 0 || col == 2 || col == 3 || col == 5) {
                node.setVisible(false);
                node.setManaged(false);
            }
        }
        for (CheckBox cb : channelCheckboxes.values()) {
            cb.disableProperty().unbind();
            cb.setSelected(true);
        }
        for (javafx.scene.control.RadioButton radio : channelFocusRadios.values()) {
            radio.disableProperty().unbind();
            radio.setDisable(false);
        }
        for (CheckBox align : channelAlignCheckboxes.values()) {
            align.disableProperty().unbind();
            align.setDisable(false);
        }

        sharedExposure = new Spinner<>();
        sharedExposure.setValueFactory(
                new SpinnerValueFactory.DoubleSpinnerValueFactory(0.1, 60000.0, yamlExposure, 1.0));
        sharedExposure.setEditable(true);
        sharedExposure.setPrefWidth(110);
        sharedExposure.setTooltip(new Tooltip("One exposure for all states. From the microscope YAML: "
                + formatMs(yamlExposure) + " ms. The calibration result gives the usable range at the current "
                + "illumination; a background collected at a different exposure is still used but warned about."));
        commitOnFocusLost(sharedExposure);
        Label caption = new Label("Exposure, all states (ms):");
        Label yamlNote = new Label("YAML: " + formatMs(yamlExposure) + " ms");
        yamlNote.getStyleClass().add("q-note");
        HBox exposureRow = new HBox(8, caption, sharedExposure, yamlNote);
        exposureRow.setAlignment(Pos.CENTER_LEFT);
        int gridIndex = root.getChildren().indexOf(channelGrid);
        root.getChildren().add(Math.max(0, gridIndex), exposureRow);

        // Autofocus at its own exposure. A focus frame needs contrast, not image quality, and
        // a slow camera at the acquisition exposure (300 ms on the LC-PolScope Hamamatsu) makes
        // every focus step that long. The crystals have no intensity knob, so that field goes.
        equalExposureMode.set(true);
        if (afIntensityLabel != null) {
            afIntensityLabel.setVisible(false);
            afIntensityLabel.setManaged(false);
            // and the pair it sits in, so the focus row leaves no gap
            if (afIntensityLabel.getParent() instanceof HBox pair) {
                pair.setVisible(false);
                pair.setManaged(false);
            }
        }
        if (afChannelIntensity != null) {
            afChannelIntensity.setVisible(false);
            afChannelIntensity.setManaged(false);
        }
    }

    /**
     * A focus-channel preference key, per modality: the LC-PolScope focus exposure must not
     * become the starting value for fluorescence autofocus, nor the other way round.
     */
    private String afKey(String suffix) {
        String modality = loadedModality == null ? "" : loadedModality.toLowerCase(java.util.Locale.ROOT) + ".";
        return PREF_KEY_PREFIX + "af_channel." + modality + suffix;
    }

    private static String formatMs(double ms) {
        return ms == Math.rint(ms) ? String.valueOf((long) ms) : String.valueOf(ms);
    }

    /**
     * Adds a modality-specific advisory to the top of this dialog.
     *
     * <p>The channel picker is shared by every channel modality, so anything
     * true only of one of them belongs here rather than in the shared layout.
     * Inserted at index 0 so it is read before the operator starts choosing
     * channels, not after.
     *
     * @param heading short bold line naming the concern
     * @param body    the explanation; wrapped, so write prose not fragments
     */
    public void addModalityNotice(String heading, String body) {
        Label headingLabel = boldLabel(heading);
        Label bodyLabel = new Label(body);
        bodyLabel.setWrapText(true);
        bodyLabel.setMaxWidth(520);
        bodyLabel.getStyleClass().add("acq-small");
        VBox notice = new VBox(2, headingLabel, bodyLabel);
        notice.getStyleClass().addAll("acq-banner", "acq-info");
        root.getChildren().add(0, notice);
    }

    /**
     * Adds a modality-specific panel (e.g. the LC-PolScope readiness summary) to the top of this
     * dialog, above any notices, so it is the first thing read.
     */
    public void addModalityPanel(Node panel) {
        root.getChildren().add(0, panel);
    }

    private static Label boldLabel(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("acq-strong");
        return l;
    }

    // ====================================================================
    // Preset bar -- named save/load/delete of channel + exposure + intensity sets
    // ====================================================================

    /**
     * Dedicated focus-channel controls.
     *
     * <p>Autofocus otherwise runs under whichever channel the previous tile last applied,
     * so which channel focuses the run depends on acquisition order. Here the operator
     * names the channel to focus on -- ideally bright with complete coverage -- and gives
     * it its own exposure and intensity. A focus frame only needs contrast, so a much
     * shorter exposure than the imaging one keeps every focus attempt cheap; nothing from
     * the focus channel reaches an acquired image, because the acquisition loop re-applies
     * each channel before it snaps.
     *
     * <p>The channel need not be one of the acquired channels.
     */
    private Node buildFocusChannelBar() {
        afChannelEnabled = new CheckBox("Focus on a dedicated channel");
        afChannelEnabled.setSelected(
                Boolean.parseBoolean(PersistentPreferences.getStringPreference(afKey(AF_ENABLED), "false")));
        afChannelEnabled.setTooltip(
                new Tooltip("Run autofocus on one chosen channel, at its own exposure and intensity, for every "
                        + "focus attempt in this acquisition.\n\n"
                        + "Without this, autofocus uses whichever channel the previous tile happened to "
                        + "leave applied. Pick a bright channel with good coverage and give it a short "
                        + "exposure: focus frames need contrast, not image quality.\n\n"
                        + "The focus channel does not have to be one of the acquired channels."));
        // Customizing: the master override ticked, or the LC-PolScope state picker, which is
        // always customized and hides the override.
        javafx.beans.binding.BooleanBinding customizing =
                masterOverride.selectedProperty().or(equalExposureMode);
        afChannelEnabled.disableProperty().bind(customizing.not());

        afChannelCombo = new ComboBox<>();
        afChannelCombo.getItems().addAll(channelDefs.keySet());
        afChannelCombo.setTooltip(new Tooltip("Channel autofocus will use."));
        String savedId = PersistentPreferences.getStringPreference(afKey(AF_ID), "");
        if (!savedId.isEmpty() && afChannelCombo.getItems().contains(savedId)) {
            afChannelCombo.setValue(savedId);
        } else if (!afChannelCombo.getItems().isEmpty()) {
            String focusId = getFocusChannelId();
            afChannelCombo.setValue(
                    focusId != null && afChannelCombo.getItems().contains(focusId)
                            ? focusId
                            : afChannelCombo.getItems().get(0));
        }

        afChannelExposure = new Spinner<>();
        afChannelExposure.setValueFactory(new SpinnerValueFactory.DoubleSpinnerValueFactory(
                0.1, 60000.0, readSavedDouble(afKey(AF_EXPOSURE), defaultFocusExposure()), 10.0));
        afChannelExposure.setEditable(true);
        afChannelExposure.setPrefWidth(110);
        afChannelExposure.setTooltip(new Tooltip("Exposure used for focus frames only, in ms."));
        commitOnFocusLost(afChannelExposure);

        afChannelIntensity = new Spinner<>();
        afChannelIntensity.setValueFactory(new SpinnerValueFactory.DoubleSpinnerValueFactory(
                0.0, 65535.0, readSavedDouble(afKey(AF_INTENSITY), defaultFocusIntensity()), 1.0));
        afChannelIntensity.setEditable(true);
        afChannelIntensity.setPrefWidth(100);
        afChannelIntensity.setTooltip(
                new Tooltip("Illumination intensity used for focus frames only. Leave at the channel's own value "
                        + "if you do not want to change it."));
        commitOnFocusLost(afChannelIntensity);

        Button testBtn = new Button("Test Focus Settings");
        testBtn.setTooltip(
                new Tooltip("Apply exactly what autofocus will use -- this channel, this exposure, this intensity -- "
                        + "and open the Live Viewer, so you can see the frame autofocus will score and "
                        + "focus on it with the Z controls."));
        testBtn.setOnAction(e -> onTestFocusChannel());

        // Everything but the checkbox is meaningless until it is ticked.
        javafx.beans.binding.BooleanBinding off =
                afChannelEnabled.selectedProperty().not().or(customizing.not());
        afChannelCombo.disableProperty().bind(off);
        afChannelExposure.disableProperty().bind(off);
        afChannelIntensity.disableProperty().bind(off);
        testBtn.disableProperty().bind(off);

        // Persist as the operator edits, so the setup survives a dialog reopen.
        afChannelEnabled
                .selectedProperty()
                .addListener((o, was, is) ->
                        PersistentPreferences.setStringPreference(afKey(AF_ENABLED), String.valueOf(is)));
        afChannelCombo.valueProperty().addListener((o, was, is) -> {
            if (is != null) {
                PersistentPreferences.setStringPreference(afKey(AF_ID), is);
                seedFocusSpinnersFor(is);
            }
        });
        afChannelExposure.valueProperty().addListener((o, was, is) -> {
            if (is != null) {
                PersistentPreferences.setStringPreference(afKey(AF_EXPOSURE), String.valueOf(is));
            }
        });
        afChannelIntensity.valueProperty().addListener((o, was, is) -> {
            if (is != null) {
                PersistentPreferences.setStringPreference(afKey(AF_INTENSITY), String.valueOf(is));
            }
        });

        // A flow of label-and-field pairs: it wraps in a narrow window instead of cutting them.
        HBox channelPair = new HBox(8, afChannelEnabled, afChannelCombo);
        HBox exposurePair = new HBox(8, new Label("Focus exposure (ms):"), afChannelExposure);
        afIntensityLabel = new Label("Intensity:");
        HBox intensityPair = new HBox(8, afIntensityLabel, afChannelIntensity);
        javafx.scene.layout.FlowPane row =
                new javafx.scene.layout.FlowPane(12, 6, channelPair, exposurePair, intensityPair, testBtn);
        for (HBox pair : List.of(channelPair, exposurePair, intensityPair)) {
            pair.setAlignment(Pos.CENTER_LEFT);
        }
        row.setRowValignment(javafx.geometry.VPos.CENTER);

        Label caption = new Label("Autofocus only. Acquired images keep their own exposures above.");
        caption.getStyleClass().add("q-note");
        return new VBox(2, row, caption);
    }

    /** Exposure to start the focus spinner at: the chosen channel's own acquisition exposure. */
    private double defaultFocusExposure() {
        String id = afChannelCombo == null ? null : afChannelCombo.getValue();
        Spinner<Double> exp = id == null ? null : channelExposures.get(id);
        if (exp != null && exp.getValue() != null) return exp.getValue();
        Channel ch = id == null ? null : channelDefs.get(id);
        return ch != null ? ch.defaultExposureMs() : 100.0;
    }

    /** Intensity to start the focus spinner at: the chosen channel's own intensity. */
    private double defaultFocusIntensity() {
        String id = afChannelCombo == null ? null : afChannelCombo.getValue();
        Spinner<Double> intensity = id == null ? null : channelIntensities.get(id);
        return (intensity != null && intensity.getValue() != null) ? intensity.getValue() : 0.0;
    }

    /** Re-seed the focus spinners from a newly-picked channel's own settings. */
    private void seedFocusSpinnersFor(String channelId) {
        Spinner<Double> exp = channelExposures.get(channelId);
        if (exp != null && exp.getValue() != null && afChannelExposure != null) {
            afChannelExposure.getValueFactory().setValue(exp.getValue());
        }
        Spinner<Double> intensity = channelIntensities.get(channelId);
        if (afChannelIntensity != null) {
            afChannelIntensity
                    .getValueFactory()
                    .setValue(intensity != null && intensity.getValue() != null ? intensity.getValue() : 0.0);
        }
    }

    private double readSavedDouble(String key, double fallback) {
        try {
            String raw = PersistentPreferences.getStringPreference(key, "");
            return raw.isEmpty() ? fallback : Double.parseDouble(raw);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * Apply the focus channel exactly as autofocus will and open the Live Viewer, so the
     * operator can see the frame autofocus is going to score before committing a run to it.
     */
    private void onTestFocusChannel() {
        String channelId = afChannelCombo == null ? null : afChannelCombo.getValue();
        if (channelId == null) {
            setStatus("Pick a focus channel first.", true);
            return;
        }
        Channel channel = channelDefs.get(channelId);
        if (channel == null) {
            setStatus("Channel definition missing for '" + channelId + "'.", true);
            return;
        }
        MicroscopeController mc = MicroscopeController.getInstance();
        if (mc == null || !mc.isConnected()) {
            setStatus("Not connected to microscope server.", true);
            return;
        }
        String profile = findFirstMatchingProfile();
        if (profile == null) {
            setStatus("No acquisition profile found for modality '" + loadedModality + "'.", true);
            return;
        }
        Double exposureMs = afChannelExposure.getValue();
        Double intensity = afChannelIntensity.getValue();
        PropertyRef intensityProp = channel.intensityProperty();

        LiveViewerWindow.show();
        setStatus("Applying focus channel " + channelId + " (exp " + exposureMs + " ms)...", false);

        Thread worker = new Thread(
                () -> {
                    try {
                        mc.withLiveModeHandling(() -> {
                            mc.getSocketClient().applyChannel(profile, channelId);
                            if (exposureMs != null && exposureMs > 0) {
                                mc.getSocketClient().setExposures(new float[] {exposureMs.floatValue()});
                            }
                            if (intensityProp != null && intensity != null) {
                                mc.getSocketClient()
                                        .setProperty(
                                                intensityProp.device(),
                                                intensityProp.property(),
                                                MinorFunctions.formatTrimmed(intensity));
                            }
                        });
                        mc.setChannelHardwareState(
                                qupath.ext.qpsc.service.microscope.MicroscopeController.ChannelHardwareState.active(
                                        channelId));
                        setStatus(
                                "Live Viewer is showing what autofocus will see on " + channelId
                                        + ". Focus with the Z controls, then adjust the spinners and test again.",
                                false);
                    } catch (Exception ex) {
                        logger.error("Test Focus Settings failed: {}", ex.getMessage(), ex);
                        setStatus("Test failed: " + ex.getMessage(), true);
                    }
                },
                "Widefield-TestFocusChannel");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * {@inheritDoc}
     *
     * <p>Returns null unless the operator ticked "Focus on a dedicated channel", so the
     * default remains the server's existing autofocus behavior.
     */
    @Override
    public qupath.ext.qpsc.modality.ModalityHandler.BoundingBoxUI.FocusChannelOverride getDedicatedFocusChannel() {
        if (afChannelEnabled == null
                || !afChannelEnabled.isSelected()
                || !(masterOverride.isSelected() || equalExposureMode.get())
                || afChannelCombo == null
                || afChannelCombo.getValue() == null) {
            return null;
        }
        String id = afChannelCombo.getValue();
        Double exposure = afChannelExposure != null ? afChannelExposure.getValue() : null;
        Channel ch = channelDefs.get(id);
        // Only send an intensity for a channel that actually has an intensity knob.
        Double intensity = (ch != null && ch.intensityProperty() != null && afChannelIntensity != null)
                ? afChannelIntensity.getValue()
                : null;
        return new qupath.ext.qpsc.modality.ModalityHandler.BoundingBoxUI.FocusChannelOverride(id, exposure, intensity);
    }

    private HBox buildPresetBar() {
        presetCombo = new ComboBox<>();
        presetCombo.setPromptText("(no preset)");
        presetCombo.setPrefWidth(180);
        presetCombo.setTooltip(
                new Tooltip("Select a saved channel preset to apply its checkbox / exposure / intensity values.\n"
                        + "The list refreshes when you open it, so presets saved in the Live Viewer appear here."));
        presetCombo.disableProperty().bind(masterOverride.selectedProperty().not());

        // Start empty rather than pre-selecting the last-used preset: the spinners below are
        // seeded from each channel's own persisted values, NOT from a preset, so showing a
        // preset name here without applying it claimed values the panel was not using.
        refreshPresetCombo(null);
        // Presets can be saved from the Live Viewer while this dialog is open.
        presetCombo.setOnShowing(e -> refreshPresetCombo(presetCombo.getValue()));

        presetCombo.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (suppressPresetComboListener || newVal == null || newVal.isEmpty()) return;
            applyPreset(newVal);
        });

        Button saveBtn = new Button("Save...");
        saveBtn.setTooltip(
                new Tooltip("Save the current channel selection / exposure / intensity state as a named preset."));
        saveBtn.disableProperty().bind(masterOverride.selectedProperty().not());
        saveBtn.setOnAction(e -> onSavePreset());

        Button deleteBtn = new Button("Delete");
        deleteBtn.setTooltip(new Tooltip("Delete the currently-selected preset."));
        deleteBtn
                .disableProperty()
                .bind(masterOverride
                        .selectedProperty()
                        .not()
                        .or(presetCombo.valueProperty().isNull()));
        deleteBtn.setOnAction(e -> onDeletePreset());

        Label label = new Label("Preset:");
        label.getStyleClass().add("acq-strong");
        HBox bar = new HBox(8, label, presetCombo, saveBtn, deleteBtn);
        bar.setAlignment(Pos.CENTER_LEFT);
        return bar;
    }

    private HBox buildTestBar() {
        Button testBtn = new Button("Test Current Channel");
        testBtn.setTooltip(
                new Tooltip("Apply the selected channel's hardware (cube / illumination / intensity / exposure)\n"
                        + "and open the Live Viewer so you can verify the result without leaving this dialog.\n"
                        + "Exactly one channel must be selected; enable 'Customize channel selection' to use."));
        testBtn.disableProperty().bind(masterOverride.selectedProperty().not());
        testBtn.setOnAction(e -> onTestCurrentChannel());
        HBox bar = new HBox(8, testBtn);
        bar.setAlignment(Pos.CENTER_LEFT);
        return bar;
    }

    private HBox buildMdaBar() {
        saveMdaButton = new Button("Save as MicroManager MDA...");
        saveMdaButton.setTooltip(
                new Tooltip("Write Micro-Manager-compatible files (MDA_<region>.txt, .pos, NOTES) for each\n"
                        + "selected region. Use this to set up an MM run that mirrors the planned\n"
                        + "QPSC acquisition without actually starting acquisition."));
        // Hidden until the parent dialog calls installMdaExportContext so we don't
        // expose a button that has no parent state to act on.
        saveMdaButton.setVisible(false);
        saveMdaButton.setManaged(false);
        saveMdaButton.setOnAction(e -> onSaveMda());
        HBox bar = new HBox(8, saveMdaButton);
        bar.setAlignment(Pos.CENTER_LEFT);
        return bar;
    }

    /**
     * Installs the parent dialog's MDA-export context supplier and reveals the
     * "Save as MicroManager MDA..." button. The supplier is invoked on the FX
     * thread when the button is clicked, so it can read the parent dialog's
     * live state (sample/objective/detector spinners, selected annotations).
     * Pass {@code null} to hide the button again.
     */
    @Override
    public void installMdaExportContext(Supplier<MdaExportContext> supplier) {
        this.mdaContextSupplier = supplier;
        if (saveMdaButton != null) {
            boolean show = supplier != null;
            saveMdaButton.setVisible(show);
            saveMdaButton.setManaged(show);
        }
    }

    private void onSaveMda() {
        if (mdaContextSupplier == null) {
            return; // Button shouldn't be visible without a supplier; guard anyway.
        }
        MdaExportContext ctx;
        try {
            ctx = mdaContextSupplier.get();
        } catch (RuntimeException ex) {
            logger.error("MDA export context build failed: {}", ex.getMessage(), ex);
            javafx.scene.Scene scene = root.getScene();
            javafx.stage.Window win = scene != null ? scene.getWindow() : null;
            javafx.scene.control.Alert err = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.ERROR);
            err.setTitle("MicroManager MDA Export");
            err.setHeaderText("Failed to build export context");
            err.setContentText(ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
            UserErrors.logAlert(logger, err);
            UIFunctions.showAlertOverParent(err, win);
            return;
        }
        if (ctx != null && ctx.isCancelled()) {
            return; // user dismissed the tile-FoV prompt -- abort silently
        }
        if (ctx == null || ctx.hasError()) {
            javafx.scene.Scene scene = root.getScene();
            javafx.stage.Window win = scene != null ? scene.getWindow() : null;
            javafx.scene.control.Alert info =
                    new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.INFORMATION);
            info.setTitle("MicroManager MDA Export");
            info.setHeaderText("Not ready to export");
            info.setContentText(
                    ctx != null
                                    && ctx.errorMessage() != null
                                    && !ctx.errorMessage().isBlank()
                            ? ctx.errorMessage()
                            : "Select at least one region and confirm channel/Z settings before exporting MDA.");
            UIFunctions.showAlertOverParent(info, win);
            return;
        }
        // Capture window now; the export runs on a background thread but alerts
        // must re-parent to whatever Stage owns this panel right now.
        javafx.scene.Scene scene = root.getScene();
        final javafx.stage.Window parentWindow = scene != null ? scene.getWindow() : null;
        saveMdaButton.setDisable(true);
        setStatus("Writing MicroManager MDA files...", false);
        CompletableFuture.runAsync(() -> {
                    try {
                        MdaExportAction.exportAndConfirm(
                                parentWindow,
                                ctx.sample(),
                                ctx.cmdBuilder(),
                                ctx.regions(),
                                ctx.configManager(),
                                ctx.channelLibrary());
                    } finally {
                        Platform.runLater(() -> {
                            saveMdaButton.setDisable(false);
                            setStatus("", false);
                        });
                    }
                })
                .exceptionally(t -> {
                    logger.error("MDA export task failed unexpectedly: {}", t.getMessage(), t);
                    return null;
                });
    }

    private void refreshPresetCombo(String selectAfter) {
        suppressPresetComboListener = true;
        try {
            presetCombo.getItems().setAll(WidefieldChannelPresetStore.loadNames());
            if (selectAfter != null
                    && !selectAfter.isEmpty()
                    && presetCombo.getItems().contains(selectAfter)) {
                presetCombo.setValue(selectAfter);
            } else {
                presetCombo.setValue(null);
            }
        } finally {
            suppressPresetComboListener = false;
        }
    }

    private void onSavePreset() {
        TextInputDialog dialog = new TextInputDialog();
        dialog.setTitle("Save Channel Preset");
        dialog.setHeaderText("Save current channel selection + exposures + intensities");
        dialog.setContentText("Preset name:");
        DialogOwner.own(dialog);
        dialog.showAndWait().ifPresent(rawName -> {
            String name = rawName == null ? "" : rawName.trim();
            String error = WidefieldChannelPresetStore.validateName(name);
            if (error != null) {
                setStatus(error, true);
                return;
            }
            boolean overwrite = WidefieldChannelPresetStore.loadNames().contains(name);
            Map<String, ChannelState> states = snapshotState();
            WidefieldChannelPresetStore.savePreset(name, getFocusChannelId(), states);
            refreshPresetCombo(name);
            setStatus((overwrite ? "Updated preset: " : "Saved preset: ") + name, false);
        });
    }

    private void onDeletePreset() {
        String name = presetCombo.getValue();
        if (name == null || name.isEmpty()) return;
        WidefieldChannelPresetStore.deletePreset(name);
        refreshPresetCombo(null);
        setStatus("Deleted preset: " + name, false);
    }

    private void applyPreset(String name) {
        DecodedPreset preset = WidefieldChannelPresetStore.loadPreset(name);
        if (preset == null) {
            setStatus("Preset '" + name + "' has no stored data.", true);
            return;
        }
        for (Map.Entry<String, CheckBox> entry : channelCheckboxes.entrySet()) {
            String id = entry.getKey();
            ChannelState state = preset.states().get(id);
            if (state == null) {
                // Channel not in preset -- leave its current state alone.
                continue;
            }
            try {
                entry.getValue().setSelected(state.selected());
                if (state.exposureMs() != null) {
                    Spinner<Double> exp = channelExposures.get(id);
                    if (exp != null) exp.getValueFactory().setValue(state.exposureMs());
                }
                if (state.intensity() != null) {
                    Spinner<Double> intensity = channelIntensities.get(id);
                    if (intensity != null) intensity.getValueFactory().setValue(state.intensity());
                }
            } catch (Exception ex) {
                logger.warn("Failed to apply preset field for channel '{}': {}", id, ex.getMessage());
            }
        }
        String focusId = preset.focusId();
        if (focusId != null && channelFocusRadios.containsKey(focusId)) {
            channelFocusRadios.get(focusId).setSelected(true);
        }
        WidefieldChannelPresetStore.setLastPresetName(name);
        setStatus("Applied preset: " + name, false);
    }

    private Map<String, ChannelState> snapshotState() {
        Map<String, ChannelState> states = new LinkedHashMap<>();
        for (Map.Entry<String, CheckBox> entry : channelCheckboxes.entrySet()) {
            String id = entry.getKey();
            Spinner<Double> exp = channelExposures.get(id);
            Spinner<Double> intensity = channelIntensities.get(id);
            states.put(
                    id,
                    new ChannelState(
                            entry.getValue().isSelected(),
                            exp != null ? exp.getValue() : null,
                            intensity != null ? intensity.getValue() : null));
        }
        return states;
    }

    private void setStatus(String message, boolean isError) {
        if (statusLabel == null) return;
        Platform.runLater(() -> {
            statusLabel.setText(message);
            statusLabel.getStyleClass().removeAll("acq-err-text", "acq-ok-text");
            statusLabel.getStyleClass().add(isError ? "acq-err-text" : "acq-ok-text");
        });
    }

    // ====================================================================
    // Test Current Channel -- apply the one selected channel to hardware
    // and open the Live Viewer so the user can verify settings without
    // closing this (APPLICATION_MODAL) dialog.
    // ====================================================================

    private void onTestCurrentChannel() {
        if (masterOverride == null || !masterOverride.isSelected()) {
            setStatus("Enable 'Customize channel selection' first, then select exactly one channel.", true);
            return;
        }
        List<String> selectedIds = new ArrayList<>();
        for (Map.Entry<String, CheckBox> entry : channelCheckboxes.entrySet()) {
            if (entry.getValue().isSelected()) selectedIds.add(entry.getKey());
        }
        if (selectedIds.isEmpty()) {
            setStatus("Select exactly one channel to test (none selected).", true);
            return;
        }
        if (selectedIds.size() > 1) {
            setStatus(
                    "Test Current Channel requires exactly one channel. " + selectedIds.size()
                            + " are selected -- uncheck the others first.",
                    true);
            return;
        }
        String channelId = selectedIds.get(0);
        Channel channel = channelDefs.get(channelId);
        if (channel == null) {
            setStatus("Channel definition missing for '" + channelId + "'.", true);
            return;
        }
        MicroscopeController mc = MicroscopeController.getInstance();
        if (mc == null || !mc.isConnected()) {
            setStatus("Not connected to microscope server.", true);
            return;
        }
        String profile = findFirstMatchingProfile();
        if (profile == null) {
            setStatus("No acquisition profile found for modality '" + loadedModality + "'.", true);
            return;
        }

        Spinner<Double> expSpinner = channelExposures.get(channelId);
        Double exposureMs = expSpinner != null ? expSpinner.getValue() : null;
        Spinner<Double> intensitySpinner = channelIntensities.get(channelId);
        Double intensity = intensitySpinner != null ? intensitySpinner.getValue() : null;
        PropertyRef intensityProp = channel.intensityProperty();

        LiveViewerWindow.show();
        setStatus("Applying " + channelId + " (exp " + exposureMs + " ms)...", false);

        Thread worker = new Thread(
                () -> {
                    try {
                        mc.withLiveModeHandling(() -> {
                            mc.getSocketClient().applyChannel(profile, channelId);
                            if (exposureMs != null) {
                                mc.getSocketClient().setExposures(new float[] {exposureMs.floatValue()});
                            }
                            if (intensityProp != null && intensity != null) {
                                mc.getSocketClient()
                                        .setProperty(
                                                intensityProp.device(),
                                                intensityProp.property(),
                                                MinorFunctions.formatTrimmed(intensity));
                            }
                        });
                        // Report the applied channel so the Live Viewer's Camera tab shows
                        // the channel the hardware is actually on, not its own last click.
                        mc.setChannelHardwareState(
                                qupath.ext.qpsc.service.microscope.MicroscopeController.ChannelHardwareState.active(
                                        channelId));
                        setStatus(
                                "Live Viewer streaming " + channelId
                                        + " -- adjust spinners and click Test again to re-apply.",
                                false);
                    } catch (Exception ex) {
                        logger.error("Test Current Channel failed: {}", ex.getMessage(), ex);
                        setStatus("Test failed: " + ex.getMessage(), true);
                    }
                },
                "Widefield-TestChannel");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * Resolve the first acquisition_profiles entry whose modality matches the
     * channel library's source modality. Ported from
     * {@code StageControlPanel.findFirstMatchingProfile} -- prefix match on the
     * first two characters so "fluorescence" and "fl" both resolve.
     */
    @SuppressWarnings("unchecked")
    private String findFirstMatchingProfile() {
        if (loadedModality == null) return null;
        String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
        if (configPath == null || configPath.isBlank()) return null;
        MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstanceIfAvailable();
        if (mgr == null) mgr = MicroscopeConfigManager.getInstance(configPath);
        try {
            Object profiles = mgr.getConfigItem("acquisition_profiles");
            if (!(profiles instanceof Map<?, ?> profileMap) || profileMap.isEmpty()) return null;
            String modalityLower = loadedModality.toLowerCase(Locale.ROOT);
            for (Map.Entry<?, ?> entry : profileMap.entrySet()) {
                if (!(entry.getValue() instanceof Map<?, ?> profileCfg)) continue;
                Object profModality = profileCfg.get("modality");
                if (profModality == null) continue;
                String profModStr = profModality.toString().toLowerCase(Locale.ROOT);
                int prefix = Math.min(2, Math.min(modalityLower.length(), profModStr.length()));
                if (modalityLower.regionMatches(0, profModStr, 0, prefix)) {
                    return String.valueOf(entry.getKey());
                }
            }
        } catch (Exception e) {
            logger.debug("findFirstMatchingProfile({}) failed: {}", loadedModality, e.getMessage());
        }
        return null;
    }

    private static void commitOnFocusLost(Spinner<Double> spinner) {
        spinner.focusedProperty().addListener((obs, wasFocused, isFocused) -> {
            if (!isFocused) {
                try {
                    spinner.increment(0);
                } catch (Exception ignored) {
                    // If the editor contains an invalid value, leave it; validation is downstream.
                }
            }
        });
    }

    private List<Channel> loadChannelLibrary(String modality) {
        String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
        if (configPath == null || configPath.isBlank()) {
            return List.of();
        }
        MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstanceIfAvailable();
        if (mgr == null) {
            mgr = MicroscopeConfigManager.getInstance(configPath);
        }
        Map.Entry<String, List<Channel>> found = libraryFor(mgr, modality);
        if (found == null) {
            return List.of();
        }
        loadedModality = found.getKey();
        logger.debug("Loaded {} channels from modalities.{}", found.getValue().size(), found.getKey());
        return found.getValue();
    }

    /** Whether this modality's handler accepts {@code channelId} as a focus channel. */
    private boolean isFocusCandidate(String channelId) {
        if (loadedModality == null) {
            return true;
        }
        try {
            return ModalityRegistry.getHandler(loadedModality).isFocusChannelCandidate(channelId);
        } catch (Exception e) {
            logger.debug("Focus-candidate check failed for '{}': {}", loadedModality, e.getMessage());
            return true;
        }
    }

    /**
     * The channel library to show: {@code modality}'s own (matched ignoring case), or, with no
     * modality named, the first modality that declares channels. A named modality never
     * falls back to another's library -- that is how lcpolscope and BF_IF came to show the
     * fluorescence channels on a config that lists Fluorescence first.
     *
     * @return the modality key and its channels, or null when there are none
     */
    static Map.Entry<String, List<Channel>> libraryFor(MicroscopeConfigManager mgr, String modality) {
        Map<String, Object> modalities = mgr.getSection("modalities");
        if (modalities == null) {
            return null;
        }
        for (Map.Entry<String, Object> entry : modalities.entrySet()) {
            if (!(entry.getValue() instanceof Map<?, ?>)) {
                continue;
            }
            boolean named = modality != null && !modality.isBlank();
            if (named && !entry.getKey().equalsIgnoreCase(modality)) {
                continue;
            }
            List<Channel> channels = mgr.getModalityChannels(entry.getKey());
            if (named || !channels.isEmpty()) {
                return channels.isEmpty() ? null : Map.entry(entry.getKey(), channels);
            }
        }
        return null;
    }

    @Override
    public Node getNode() {
        return root;
    }

    /**
     * Returns the user's channel selection.
     *
     * <ul>
     *   <li>{@code null} -- no library loaded, or master override is unchecked.
     *       Caller should use library defaults (acquire every channel at its
     *       config-declared exposure).</li>
     *   <li>non-empty map -- user's selected channels keyed by channel id, with
     *       per-channel exposures in milliseconds as the values.</li>
     *   <li>empty map -- master override is checked but the user deselected
     *       every channel. Caller MUST refuse to start the acquisition.</li>
     * </ul>
     *
     * <p>Despite the interface method name (inherited from the angle-based PPM
     * UI), the map carries channel selection data, not angle overrides.
     */
    @Override
    public Map<String, Double> getAngleOverrides() {
        // Equal-exposure mode: every state, at the one shared exposure.
        if (sharedExposure != null) {
            Double shared = sharedExposure.getValue();
            Map<String, Double> all = new LinkedHashMap<>();
            for (String id : channelCheckboxes.keySet()) {
                all.put(id, shared);
            }
            return all;
        }
        // No library or master override disabled -> defer to defaults.
        if (masterOverride == null || !masterOverride.isSelected()) {
            return null;
        }
        Map<String, Double> result = new LinkedHashMap<>();
        for (Map.Entry<String, CheckBox> entry : channelCheckboxes.entrySet()) {
            if (!entry.getValue().isSelected()) {
                continue;
            }
            Spinner<Double> spinner = channelExposures.get(entry.getKey());
            Double exposure = spinner != null ? spinner.getValue() : null;
            if (exposure != null && exposure > 0) {
                result.put(entry.getKey(), exposure);
            }
        }
        // Empty result here means "user actively selected nothing" -- return it as-is so
        // the workflow can block the acquisition with a clear error. Do NOT fall through.
        return result;
    }

    /**
     * Returns the channel id the user picked as the autofocus reference, or
     * {@code null} if no library is loaded. The picked channel is always one
     * of the currently-selected channels (the radio button is disabled when
     * the row is unselected); when only one channel is selected, that channel
     * implicitly becomes the focus channel and the radios are effectively
     * a no-op. The downstream workflow moves this channel to position 0 in
     * the per-tile acquisition sequence so the autofocus snap and the first
     * acquired image share hardware state.
     */
    @Override
    public String getFocusChannelId() {
        if (channelFocusRadios.isEmpty()) {
            return null;
        }
        for (Map.Entry<String, javafx.scene.control.RadioButton> entry : channelFocusRadios.entrySet()) {
            if (entry.getValue().isSelected()) {
                return entry.getKey();
            }
        }
        // No radio selected (shouldn't happen because we set one in the
        // constructor): fall back to the first channel in library order.
        return channelFocusRadios.keySet().iterator().next();
    }

    /**
     * Returns the ids of currently-selected channels the user marked "Split".
     * Each becomes its own stitched file; the rest are merged. Only honored
     * when the master override is on -- otherwise the default (merge all) wins.
     */
    @Override
    public java.util.Set<String> getSplitChannelIds() {
        if (sharedExposure != null || masterOverride == null || !masterOverride.isSelected()) {
            return java.util.Set.of();
        }
        java.util.Set<String> split = new java.util.LinkedHashSet<>();
        for (Map.Entry<String, CheckBox> entry : channelSplitCheckboxes.entrySet()) {
            String id = entry.getKey();
            CheckBox selectCb = channelCheckboxes.get(id);
            if (selectCb != null && selectCb.isSelected() && entry.getValue().isSelected()) {
                split.add(id);
            }
        }
        return split;
    }

    /**
     * Returns the ids of currently-selected channels ticked "Align": what tile registration
     * measures the seams on. One id means that channel alone; several mean a normalized merge of
     * them. Empty -- nothing ticked, or the master override off -- leaves the choice to the
     * stitcher's default (the focus channel, else a merge of every acquired channel).
     */
    @Override
    public java.util.List<String> getAlignmentChannelIds() {
        if (sharedExposure == null && (masterOverride == null || !masterOverride.isSelected())) {
            return java.util.List.of();
        }
        java.util.List<String> align = new java.util.ArrayList<>();
        for (Map.Entry<String, CheckBox> entry : channelAlignCheckboxes.entrySet()) {
            String id = entry.getKey();
            CheckBox selectCb = channelCheckboxes.get(id);
            if (selectCb != null && selectCb.isSelected() && entry.getValue().isSelected()) {
                align.add(id);
            }
        }
        return align;
    }

    /**
     * Returns per-channel intensity overrides for the currently-selected
     * channels. Only channels whose YAML entry declared an
     * {@code intensity_property} appear here, and only if the user changed the
     * spinner away from its library default (to keep the command line compact
     * and make "no override" legible at a glance).
     */
    @Override
    public Map<String, Double> getChannelIntensityOverrides() {
        if (sharedExposure != null || masterOverride == null || !masterOverride.isSelected()) {
            return Map.of();
        }
        LinkedHashMap<String, Double> result = new LinkedHashMap<>();
        for (Map.Entry<String, CheckBox> entry : channelCheckboxes.entrySet()) {
            if (!entry.getValue().isSelected()) {
                continue;
            }
            String id = entry.getKey();
            Spinner<Double> spinner = channelIntensities.get(id);
            if (spinner == null) {
                continue; // Channel has no intensity_property -> no knob to override.
            }
            Double value = spinner.getValue();
            if (value == null) {
                continue;
            }
            // Emit the override only if it differs from the YAML default, so
            // unchanged values don't clutter the CLI flag. Epsilon = 1e-6.
            Double libraryDefault = defaultIntensities.get(id);
            if (libraryDefault == null || Math.abs(value - libraryDefault) > 1e-6) {
                result.put(id, value);
            }
        }
        return result;
    }

    /** Counts changes to the channel selection; built on first use. */
    private javafx.beans.property.IntegerProperty selectionChanges;

    @Override
    public javafx.beans.value.ObservableValue<?> selectionObservable() {
        if (selectionChanges == null) {
            selectionChanges = new javafx.beans.property.SimpleIntegerProperty();
            List<javafx.beans.value.ObservableValue<Boolean>> deps = new ArrayList<>();
            channelCheckboxes.values().forEach(cb -> deps.add(cb.selectedProperty()));
            if (masterOverride != null) {
                deps.add(masterOverride.selectedProperty());
            }
            deps.add(equalExposureMode);
            for (var dep : deps) {
                dep.addListener((obs, was, now) -> selectionChanges.set(selectionChanges.get() + 1));
            }
        }
        return selectionChanges;
    }

    /**
     * Returns true if the UI is actually rendering a channel picker
     * (a library was found in the config). When false, the UI is a
     * placeholder message and channel-based acquisition is not available.
     */
    public boolean hasChannels() {
        return !channelCheckboxes.isEmpty();
    }

    /**
     * Observable that is {@code true} when 2+ channels are checked in the
     * picker. Returns {@code null} when the UI is a placeholder (no library
     * loaded) -- callers should null-check and treat null as "always false".
     * Used by the loop-order toggle in the parent dialog to disable itself
     * when the channel count makes the choice meaningless.
     */
    @Override
    public ObservableBooleanValue hasMultipleChannelsSelectedProperty() {
        return multipleChannelsSelectedBinding;
    }
}
