# Compatibility

- The native ZIP stream importer accepts an archive cut off just after `survey.sql`, registering the survey without its drawings or attachments. Verify the ZIP central directory and entry contents before registering the project.
- Creating a new survey in an existing folder without `project.sqlite` can bring an unrelated note and media into its native ZIP. Limit loose-file discovery to confirmed legacy conversions.
- Native ZIPs contain committed attachments. After a capture save fails, reopen the survey to retry the retained file before exporting it.
- On native ZIP import, original measurements can precede their shots. Match them after reading the survey and report how many were skipped because their shot was absent.
- TDR user-station markers (`U`) now retain their stored drawing level when opened. Earlier Sketch builds could replace the original level with the default when re-saving. Recovering that layer requires a copy that still contains the original value.

- A Sketch work folder stores each survey in its own `project.sqlite`. In schema v3, check `meta.sketch_authority`. After conversion (`rows`), live strokes are in `sketch_item` and any old TDRs are frozen. Native survey ZIPs still contain ordinary TDR entries and v60 `survey.sql`. A converter reading live Sketch data must open the project folder, since the retained `distox14.sqlite` holds the pre-conversion survey state.

- During the first open of a renamed 0.44.x survey folder, Sketch checks the original and current survey names for each legacy TDR and note. Two distinct files matching the same drawing or note require the surveyor to resolve the filenames before conversion can finish.

- Every TDR present in a native ZIP must be readable and match a plot before Sketch accepts the import. A plot with no TDR entry is still valid. Native ZIPs retain the plot�s stored starting view. Each tablet remembers subsequent pan and zoom locally.

- With schema v4, live media bytes reside in UUID-named files under each project’s `assets/`, and the survey note lives in `surveys.note` (in `survey.note` from schema v6). Native ZIPs keep the v60 `surveys` record and survey ID. Native ZIPs emit the original media names and TDR media IDs. Section JPG and PNG entries follow the current section name, and unmatched attachments retain their filenames.

- From project schema v9, photos, audio and sensor readings store their owner separately from the v60 media role. Preserve the drawing and cross-section roles even when both refer to one plot. Audio ZIP filenames carry the role suffix. A station photo can have item number zero and still be linked by the station’s photo ID.

- From project schema v11, read survey rows through their `_live` views for interchange. Native ZIPs omit permanent deletion records and row version metadata. Reimport assigns fresh row identities. Recoverable items marked with a survey status still round-trip.

- From project schema v12, `shot_live` resolves shot endpoints to labels and `stations_live` resolves optional saved details to their station name. Native v60 ZIPs exchange those labels. Two distinct station identities sharing a label cannot be distinguished in that format.

- From project schema v13, native Sketch ZIPs can include `station_media.json` for station attachments that the v60 station-photo field cannot identify. Vanilla 6.4.77 re-exported the tested annotated station PNG's photo row but omitted the image bytes and the station map. Sketch-to-Sketch ZIPs preserve both.

- From project schema v14, TDR and native ZIP export restore station labels and cross-section names from project-local drawing links. A marker whose target is missing retains its original name. The TDR format represents both cases by name alone.

- From project schema v5, native ZIPs number shots from 1 in survey-list order. Shot attachments, original measurements, scan heads, multi-leg section definitions and fitted bedding sources use the corresponding archive numbers. Raw CSV retains the project shot IDs.

- Native Sketch ZIPs carry sketch ordering in optional `sketch_order.json`, keyed by plan plot names and including recoverable deleted pairs. From project schema v8, plot order is stored in `plot.ord`. Permanent removals retain drawing history in the project and are omitted from ZIP plot records. Import resolves the listed names to local IDs and falls back to plot ID order when the sidecar is missing or invalid. A future Vanilla conversion may omit this presentation metadata.

- Large PNG exports created before bounded raster rendering can omit area fills on older Android; regenerate affected PNGs from the original sketches before using them for interchange.

- Cross-section station, splay, and out-of-plane visibility selections are Sketch-specific metadata carried by the optional `section_references.json` entry in native survey ZIPs; a future Vanilla conversion path must translate or omit these choices while preserving the section geometry.

- Per-survey symbol style and drawing-preset memories reference local preset slots and are omitted from survey ZIP exports; imported surveys start without learned choices.

- TopoDroid Sketch now matches current Vanilla persisted leg-type IDs (`NORMAL = 0` for plain splays, `XSPLAY = 2`, and `BACK = 3`); earlier Sketch databases and archives using interim IDs `2`, `3`, and `11` are not migrated and can be misclassified when reopened or imported.
- Vanilla briefly used the same interim numbering after the upstream change on April 6, 2026, then reverted it on May 14, 2026 without migration; surveys created by affected Vanilla builds can likewise retain incompatible leg-type values.
- Repeated readings on a paired backsight, or active repeats left by a deleted shot, could change traverse lengths and angles in processed CSV and Compass DAT. Regenerate affected exports from the original survey using 0.44.15 on the stable branch or 0.45.51 on the experimental branch, or a later build containing the fix.
- Regenerate affected Compass DAT and processed CSV exports from the original survey with 0.44.16 or 0.45.69. Both versions pair marked reciprocal backsights in either order across splays. DAT retains both directional readings and excludes splays and terminal dimension records from traverse totals.
- Earlier Compass DAT exports using the optional minimum splay-leg angle could omit perpendicular wall measurements and understate passage dimensions. Re-export with the corrected three-dimensional angle calculation.
- Compass `.dat` import now uses the Android provider's display name, so valid files exposed through opaque URI IDs retain their `.dat` suffix.
- Released 0.44.x ZIP imports assigned every imported fixed point the placeholder ID -1. Schema v10 conversion and native ZIP import give each such point a fresh ID after reserving all genuine IDs. Native ZIPs retain the positional `fixeds` records.
- Native Sketch ZIP import preserves fixed-point horizontal and vertical accuracy even when the point has no converted coordinate system.
- Native Sketch survey ZIPs serialize shot distances to 0.001 m and bearings and inclinations to 0.01 degrees in `survey.sql`; ZIP round trips can round stored measurements and are not exact-value recovery snapshots.
- A literal line break in a database comment splits its record in native Sketch `survey.sql`. The current ZIP importer reads one line per record and cannot reconstruct that comment.
- GPX export filenames now resolve back to the GPX format through the shared extension registry.
- Sketch symbol files now carry private `sketch_picker_category`, `sketch_picker_section`, and `sketch_search_terms` directives; a future Vanilla symbol conversion path must strip or safely ignore these directives while preserving the standard symbol definition.

- Survey shot instrument addresses now come from the receiving connection. Earlier quick swaps could persist the selected device instead of the actual source in survey databases and native ZIPs; existing instrument attribution is not reconstructed.

## Unsupported import/export formats

- The Survex, Therion, cSurvey, Walls, WinKarst and VisualTopo exporters can write a named backsight as a second leg. The backshot flag alone gives the receiving application no duplicate-length indication in these records.

- Compass `.dat` import now combines backsights, applies per-survey corrections and declination, imports `#|S#` records as splays, preserves `L`/`P`/`X` exclusions and To-station LRUD, and omits invalid measurement placeholders. Earlier imports are not repaired and require comparison with the source before reimport. Compass's `C` flag (disable loop adjustment) still has no equivalent in Sketch.

- Opening a Compass DAT directly in the 3D viewer can add length-excluded legs and splays to cave length. Its separate reader also ignores the back angles when both forward angles are present.

- Cavewhere's Compass `.dat` exporter writes native metric distances and LRUD instead of standard decimal feet. Select the explicit **Cavewhere DAT units** import option for affected exports. Standard Compass interpretation remains the default, and the choice resets for each import. Existing saved surveys are not rescaled.

- Survex `.svx` import now preserves scoped units and column order, combines fore/back readings, and accepts explicit vertical shots. Earlier Sketch and current Vanilla imports can contain mis-scaled lengths and missing backsight-only or vertical shots; correcting the importer does not repair those saved surveys, which require comparison with the original source before reimport or repair.

- TopoDroid Sketch survey ZIP import intentionally ignores embedded `points.zip`, `lines.zip`, and `areas.zip`, and Sketch export does not create them. Native Sketch ZIPs therefore render against the receiving installation's symbol definitions and code: differing builds or symbol state can reverse the apparent side of directional lines or omit newer smart-point text such as passage height. A future dedicated Vanilla import path may need to translate Vanilla-only symbol references and definitions into Sketch-standard tools before opening drawings.
