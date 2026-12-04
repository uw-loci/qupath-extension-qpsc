package qupath.ext.qpsc.controller.chain;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import qupath.ext.qpsc.config.VersionInfo;

/**
 * One fully set-up acquisition, saved so it can be sent again with no dialogs: the resolved
 * server command, the region's tile positions, and the hardware and background it was set up
 * for. Written as a one-node pipeline in the Flamingo_Control pipeline JSON format (format 1.1,
 * node type WORKFLOW); a chain of steps is the same format with the nodes connected
 * {@code completed -> trigger}. QPSC's own fields sit under {@code config.qpsc}.
 *
 * @param workflow          "existing_image" or "bounded"
 * @param name              shown in the chain window
 * @param command           the ACQUIRE message as sent, without the end marker
 * @param projectsFolder    the --projects folder
 * @param sample            the --sample folder name
 * @param scanType          the --scan-type folder it was set up in
 * @param region            the --region folder name
 * @param tileConfiguration the region's TileConfiguration.txt
 * @param acquisitionInfo   the scan type's acquisition_info.txt (for Re-stitch), or null
 * @param microscopeConfig  the microscope config file it was set up with
 * @param modality          the modality
 * @param objective         the objective id
 * @param detector          the detector id
 * @param pixelSizeUm       the camera pixel size at the sample, um
 * @param backgroundFolder  the background folder the command uses, or null
 * @param recordedAt        when it was saved (ISO-8601)
 */
public record WorkflowStep(
        String workflow,
        String name,
        String command,
        String projectsFolder,
        String sample,
        String scanType,
        String region,
        String tileConfiguration,
        String acquisitionInfo,
        String microscopeConfig,
        String modality,
        String objective,
        String detector,
        double pixelSizeUm,
        String backgroundFolder,
        String recordedAt) {

    /** The folder, inside the sample's folder, that saved steps are written to. */
    public static final String WORKFLOWS_FOLDER = "workflows";

    static final String FORMAT_VERSION = "1.1";
    static final String FORMAT_NAME = "qpsc_workflow_chain";
    static final int QPSC_FORMAT_VERSION = 1;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Pattern SCAN_TYPE_FLAG = Pattern.compile("(--scan-type\\s+)(\"[^\"]*\"|\\S+)");
    private static final Pattern INDEX_SUFFIX = Pattern.compile("^(.*)_(\\d+)$");

    // ---------------------------------------------------------------- saving one step

    /** File name of the scan type's metadata that Re-stitch reads. */
    static final String ACQUISITION_INFO_FILE = "acquisition_info.txt";

    /**
     * Builds the step for a region whose tiles are already laid out (its TileConfiguration.txt
     * exists) and writes it beside the region's command file.
     *
     * @return the file written
     * @throws IOException if the region has no TileConfiguration.txt or the file cannot be written
     */
    public static Path record(
            String workflow,
            String command,
            String projectsFolder,
            String sample,
            String scanType,
            String region,
            String microscopeConfig,
            String modality,
            String objective,
            String detector,
            double pixelSizeUm,
            String backgroundFolder)
            throws IOException {
        Path scanTypeDir = Path.of(projectsFolder, sample, scanType);
        Path tileConfig = scanTypeDir.resolve(region).resolve("TileConfiguration.txt");
        if (!Files.isRegularFile(tileConfig)) {
            throw new IOException("No TileConfiguration.txt for " + region + " at " + tileConfig);
        }
        Path info = scanTypeDir.resolve(ACQUISITION_INFO_FILE);
        WorkflowStep step = new WorkflowStep(
                workflow,
                sample + " - " + scanType + " - " + region,
                command,
                projectsFolder,
                sample,
                scanType,
                region,
                Files.readString(tileConfig, StandardCharsets.UTF_8),
                Files.isRegularFile(info) ? Files.readString(info, StandardCharsets.UTF_8) : null,
                microscopeConfig,
                modality,
                objective,
                detector,
                pixelSizeUm,
                backgroundFolder,
                OffsetDateTime.now().toString());
        return step.writeToWorkflowsFolder();
    }

    /**
     * Writes this step as a one-node pipeline to
     * {@code <projects folder>/<sample>/workflows/<scan type>_<region>.json}, so every step saved
     * for a sample is in one folder under a name that says which acquisition and region it is.
     *
     * @return the file written
     */
    public Path writeToWorkflowsFolder() throws IOException {
        Path folder = Path.of(projectsFolder, sample, WORKFLOWS_FOLDER);
        Files.createDirectories(folder);
        Path file = folder.resolve(fileName());
        writePipeline(file, name, List.of(this));
        return file;
    }

    /** {@code <scan type>_<region>.json}, with characters a file name cannot hold replaced. */
    String fileName() {
        return qupath.ext.qpsc.project.ImageNameGenerator.sanitizeForFilename(scanType + "_" + region) + ".json";
    }

    // ---------------------------------------------------------------- replay helpers

    /**
     * The command with its {@code --scan-type} value replaced, quoted the way the original was.
     *
     * @throws IllegalStateException if the command has no --scan-type
     */
    public String commandForScanType(String newScanType) {
        Matcher m = SCAN_TYPE_FLAG.matcher(command);
        if (!m.find()) {
            throw new IllegalStateException("The saved command has no --scan-type");
        }
        boolean quoted = m.group(2).startsWith("\"");
        String value = quoted ? "\"" + newScanType + "\"" : newScanType;
        return command.substring(0, m.start()) + m.group(1) + value + command.substring(m.end());
    }

    /**
     * The next unused scan-type folder for this step's sample: the saved name with its trailing
     * {@code _<n>} index replaced by one more than the highest index already on disk.
     */
    public String nextScanType() throws IOException {
        Matcher m = INDEX_SUFFIX.matcher(scanType);
        String base = m.matches() ? m.group(1) : scanType;
        int highest = m.matches() ? Integer.parseInt(m.group(2)) : 0;
        Path sampleDir = Path.of(projectsFolder, sample);
        if (Files.isDirectory(sampleDir)) {
            try (Stream<Path> dirs = Files.list(sampleDir)) {
                for (Path d : (Iterable<Path>) dirs::iterator) {
                    Matcher dm = INDEX_SUFFIX.matcher(d.getFileName().toString());
                    if (Files.isDirectory(d) && dm.matches() && dm.group(1).equals(base)) {
                        highest = Math.max(highest, Integer.parseInt(dm.group(2)));
                    }
                }
            }
        }
        return base + "_" + (highest + 1);
    }

    // ---------------------------------------------------------------- pipeline JSON

    /** Writes steps as a pipeline, each node's {@code completed} connected to the next {@code trigger}. */
    public static void writePipeline(Path file, String pipelineName, List<WorkflowStep> steps) throws IOException {
        JsonObject root = new JsonObject();
        root.addProperty("format_version", FORMAT_VERSION);
        root.addProperty("name", pipelineName);
        JsonObject writtenBy = new JsonObject();
        writtenBy.addProperty("app_version", "QPSC " + VersionInfo.getQpscVersion());
        writtenBy.addProperty("format_name", FORMAT_NAME);
        writtenBy.addProperty("format_version", QPSC_FORMAT_VERSION);
        writtenBy.addProperty("written_at", OffsetDateTime.now().toString());
        root.add("written_by", writtenBy);

        JsonArray nodes = new JsonArray();
        JsonArray connections = new JsonArray();
        String previousCompleted = null;
        String previousNode = null;
        for (int i = 0; i < steps.size(); i++) {
            WorkflowStep step = steps.get(i);
            String nodeId = UUID.randomUUID().toString();
            JsonObject node = new JsonObject();
            node.addProperty("id", nodeId);
            node.addProperty("node_type", "WORKFLOW");
            node.addProperty("name", step.name());
            JsonArray inputs = new JsonArray();
            String triggerId = UUID.randomUUID().toString();
            inputs.add(port(triggerId, "trigger", "TRIGGER", "INPUT"));
            inputs.add(port(UUID.randomUUID().toString(), "position", "POSITION", "INPUT"));
            inputs.add(port(UUID.randomUUID().toString(), "z_range", "OBJECT", "INPUT"));
            node.add("inputs", inputs);
            JsonArray outputs = new JsonArray();
            outputs.add(port(UUID.randomUUID().toString(), "volume", "VOLUME", "OUTPUT"));
            outputs.add(port(UUID.randomUUID().toString(), "file_path", "FILE_PATH", "OUTPUT"));
            String completedId = UUID.randomUUID().toString();
            outputs.add(port(completedId, "completed", "TRIGGER", "OUTPUT"));
            node.add("outputs", outputs);
            JsonObject config = new JsonObject();
            // Flamingo's own keys, written explicitly so its loader sees no missing defaults.
            config.addProperty("template_file", "");
            config.addProperty("use_input_position", false);
            config.addProperty("auto_z_range", false);
            config.addProperty("auto_tiling", false);
            config.addProperty("buffer_percent", 0.0);
            config.add("qpsc", GSON.toJsonTree(step));
            node.add("config", config);
            node.addProperty("x", 50.0 + 250.0 * i);
            node.addProperty("y", 100.0);
            nodes.add(node);

            if (previousCompleted != null) {
                JsonObject c = new JsonObject();
                c.addProperty("id", UUID.randomUUID().toString());
                c.addProperty("source_node_id", previousNode);
                c.addProperty("source_port_id", previousCompleted);
                c.addProperty("target_node_id", nodeId);
                c.addProperty("target_port_id", triggerId);
                connections.add(c);
            }
            previousCompleted = completedId;
            previousNode = nodeId;
        }
        root.add("nodes", nodes);
        root.add("connections", connections);
        Files.writeString(file, GSON.toJson(root), StandardCharsets.UTF_8);
    }

    /**
     * Reads the QPSC steps of a pipeline file, in chain order (following the
     * {@code completed -> trigger} connections; nodes in file order when there are none).
     *
     * @throws IOException if the file cannot be read, or holds no QPSC WORKFLOW node
     */
    public static List<WorkflowStep> readPipeline(Path file) throws IOException {
        JsonObject root;
        try {
            root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                    .getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("Not a pipeline JSON file: " + file + " (" + e.getMessage() + ")", e);
        }
        String version = root.has("format_version") ? root.get("format_version").getAsString() : "1.0";
        if (!version.startsWith("1.")) {
            throw new IOException("Unsupported pipeline format_version " + version + " in " + file);
        }
        JsonArray nodes = root.has("nodes") ? root.getAsJsonArray("nodes") : new JsonArray();
        List<JsonObject> ordered = orderByConnections(nodes, root.getAsJsonArray("connections"));
        List<WorkflowStep> steps = new ArrayList<>();
        for (JsonObject node : ordered) {
            JsonObject config = node.has("config") ? node.getAsJsonObject("config") : null;
            if (!"WORKFLOW".equals(text(node, "node_type")) || config == null || !config.has("qpsc")) {
                continue;
            }
            steps.add(GSON.fromJson(config.get("qpsc"), WorkflowStep.class));
        }
        if (steps.isEmpty()) {
            throw new IOException("No QPSC workflow step in " + file);
        }
        return steps;
    }

    private static List<JsonObject> orderByConnections(JsonArray nodes, JsonArray connections) {
        List<JsonObject> all = new ArrayList<>();
        for (JsonElement e : nodes) {
            all.add(e.getAsJsonObject());
        }
        if (connections == null || connections.isEmpty()) {
            return all;
        }
        java.util.Map<String, String> next = new java.util.HashMap<>();
        java.util.Set<String> hasPrevious = new java.util.HashSet<>();
        for (JsonElement e : connections) {
            JsonObject c = e.getAsJsonObject();
            next.put(text(c, "source_node_id"), text(c, "target_node_id"));
            hasPrevious.add(text(c, "target_node_id"));
        }
        java.util.Map<String, JsonObject> byId = new java.util.LinkedHashMap<>();
        for (JsonObject n : all) {
            byId.put(text(n, "id"), n);
        }
        List<JsonObject> ordered = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (JsonObject n : all) {
            String id = text(n, "id");
            if (hasPrevious.contains(id)) {
                continue;
            }
            for (String cur = id; cur != null && byId.containsKey(cur) && seen.add(cur); cur = next.get(cur)) {
                ordered.add(byId.get(cur));
            }
        }
        for (JsonObject n : all) {
            if (seen.add(text(n, "id"))) {
                ordered.add(n);
            }
        }
        return ordered;
    }

    private static JsonObject port(String id, String name, String type, String direction) {
        JsonObject p = new JsonObject();
        p.addProperty("id", id);
        p.addProperty("name", name);
        p.addProperty("port_type", type);
        p.addProperty("direction", direction);
        p.addProperty("required", false);
        return p;
    }

    private static String text(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : null;
    }

    /** A one-line description for lists and logs. */
    public String summary() {
        return String.format(Locale.ROOT, "%s / %s / %s | %s %s", sample, scanType, region, modality, objective);
    }
}
