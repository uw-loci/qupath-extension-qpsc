/*
 * fix_bounds_run_grouping.groovy
 *
 * QuPath 0.7 script: repair the grouping of images made by Bounded Acquisition (and workflow
 * chain steps) in a project written by QPSC before 2026-12-06.
 *
 * What it fixes:
 *   A stage-bounds run is not a sub-image of anything. Older QPSC versions recorded whatever
 *   image was open in the viewer as its parent, so the run's images took that image's
 *   'image_collection' and 'base_image' and got an 'original_image_id'. Images of different
 *   samples and objectives ended up in one collection, the Stage Map logged "source-trace
 *   failed" for them, and the Propagation Manager showed them as one family. A run made with
 *   nothing open instead put each of its outputs in a collection of its own.
 *
 * Which entries it touches:
 *   An entry is treated as the output of a stage-bounds run when all of these hold:
 *     - it has no annotation_name (a sub-image acquired from an annotation has one);
 *     - its xy offsets are absent or zero (a sub-image has a non-zero offset);
 *     - its modality and objective are recorded and its name ends in a run number
 *       (..._002.ome.tif), from which the run's own base image is rebuilt:
 *       bounds_<modality>_<objective>_<run number>, as current QPSC writes it;
 *     - AND it has an original_image_id, or its base_image already starts with "bounds_".
 *   Everything else (scanner images, sub-images of annotations, their flipped or rotated
 *   copies) is left alone.
 *
 * What it changes on those entries:
 *     - base_image is set to the run's own name;
 *     - original_image_id is removed;
 *     - every run gets one image_collection. A run whose entries already share a collection
 *       that no entry outside the run uses keeps it; any other run gets the next free number.
 *   Metadata copied from the wrong parent under the OCR prefix cannot be told apart from real
 *   values and is not touched.
 *
 * How to use:
 *   1. Open the project in QuPath. Close the Stage Map and any QPSC workflow first.
 *   2. Leave DRY_RUN = true and run (Automate > Script editor > paste > Run). Read the list.
 *   3. Set DRY_RUN = false and run again to write the changes and save the project.
 */

// ===================== USER SETTINGS =====================
boolean DRY_RUN = true
// =========================================================

def project = binding.hasVariable('qpscProject') ? binding.getVariable('qpscProject') : getProject()
if (project == null) {
    println "No project is open."
    return
}

def stripExtension = { String name ->
    String n = name
    for (String ext : ['.ome.tif', '.ome.tiff', '.ome.zarr', '.tif', '.tiff']) {
        if (n.toLowerCase(Locale.ROOT).endsWith(ext)) {
            return n.substring(0, n.length() - ext.length())
        }
    }
    return n
}
def isZeroOrAbsent = { String v ->
    if (v == null || v.trim().isEmpty()) return true
    try {
        return Math.abs(Double.parseDouble(v.trim())) < 1e-9
    } catch (NumberFormatException e) {
        return false
    }
}

// The run each stage-bounds entry belongs to.
def runOf = [:]   // entry -> "bounds_<modality>_<objective>_<n>"
for (entry in project.getImageList()) {
    def md = entry.getMetadata()
    String annotation = md.get('annotation_name')
    if (annotation != null && !annotation.trim().isEmpty()) continue
    if (!isZeroOrAbsent(md.get('xy_offset_x_microns')) || !isZeroOrAbsent(md.get('xy_offset_y_microns'))) continue
    String modality = md.get('modality')
    String objective = md.get('objective')
    if (!modality || !objective) continue
    def m = (stripExtension(entry.getImageName()) =~ /_(\d{1,4})$/)
    if (!m.find()) continue
    String base = md.get('base_image')
    boolean wronglyLinked = md.get('original_image_id') != null
    boolean boundsBase = base != null && base.startsWith('bounds_')
    if (!wronglyLinked && !boundsBase) continue
    runOf[entry] = "bounds_${modality}_${objective}_${Integer.parseInt(m.group(1))}".toString()
}

if (runOf.isEmpty()) {
    println "No stage-bounds run images found to repair."
    return
}

// One collection per run.
def runs = runOf.values().toSet().sort()
def usedOutside = project.getImageList().findAll { !runOf.containsKey(it) }
        .collect { it.getMetadata().get('image_collection') }.findAll { it != null }.toSet()
int next = (project.getImageList().collect {
    try { Integer.parseInt(it.getMetadata().get('image_collection') ?: '0') } catch (NumberFormatException e) { 0 }
}.max() ?: 0) + 1
def collectionOf = [:]
def taken = new HashSet(usedOutside)
for (run in runs) {
    def current = runOf.findAll { it.value == run }.keySet()
            .collect { it.getMetadata().get('image_collection') }.toSet()
    String keep = current.size() == 1 ? current.first() : null
    if (keep != null && !taken.contains(keep)) {
        collectionOf[run] = keep
    } else {
        collectionOf[run] = String.valueOf(next++)
    }
    taken.add(collectionOf[run])
}

int changed = 0
for (run in runs) {
    println "${run}  ->  image_collection ${collectionOf[run]}"
    for (entry in runOf.findAll { it.value == run }.keySet().sort { it.getImageName() }) {
        def md = entry.getMetadata()
        def notes = []
        if (md.get('base_image') != run) notes << "base_image '${md.get('base_image')}' -> '${run}'"
        if (md.get('image_collection') != collectionOf[run]) {
            notes << "image_collection ${md.get('image_collection')} -> ${collectionOf[run]}"
        }
        if (md.get('original_image_id') != null) notes << "original_image_id ${md.get('original_image_id')} removed"
        if (notes.isEmpty()) {
            println "    ${entry.getImageName()}: already correct"
            continue
        }
        changed++
        println "    ${entry.getImageName()}: ${notes.join('; ')}"
        if (!DRY_RUN) {
            md.put('base_image', run)
            md.put('image_collection', collectionOf[run])
            md.remove('original_image_id')
        }
    }
}

if (!DRY_RUN && changed > 0) {
    project.syncChanges()
}
println "${DRY_RUN ? 'Dry run' : 'Done'}: ${changed} entr${changed == 1 ? 'y' : 'ies'} " +
        "${DRY_RUN ? 'would be' : 'were'} changed in ${runs.size()} run(s)."
if (DRY_RUN && changed > 0) {
    println "Set DRY_RUN = false and run again to write the changes."
}
