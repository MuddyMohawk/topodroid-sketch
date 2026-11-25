# Compatibility

- TDR user-station markers (`U`) now retain their stored drawing level when opened. Earlier Sketch builds could replace the original level with the default when re-saving. Recovering that layer requires a copy that still contains the original value.

- A Sketch work folder stores each survey in its own `project.sqlite`. In schema v3, check `meta.sketch_authority`. After conversion (`rows`), live strokes are in `sketch_item` and any old TDRs are frozen. Native survey ZIPs still contain ordinary TDR entries and v60 `survey.sql`. A converter reading live Sketch data must open the project folder, since the retained `distox14.sqlite` holds the pre-conversion survey state.

- Native Sketch ZIPs carry sketch ordering in optional `sketch_order.json`, keyed by plan plot names and including deleted pairs. Import resolves names to local IDs; missing or invalid ordering falls back to ID order. A future Vanilla conversion may omit this presentation metadata.

- Large PNG exports created before bounded raster rendering can omit area fills on older Android; regenerate affected PNGs from the original sketches before using them for interchange.

- Cross-section station, splay, and out-of-plane visibility selections are Sketch-specific metadata carried by the optional `section_references.json` entry in native survey ZIPs; a future Vanilla conversion path must translate or omit these choices while preserving the section geometry.

- Per-survey symbol style and drawing-preset memories reference local preset slots and are omitted from survey ZIP exports; imported surveys start without learned choices.

- TopoDroid Sketch now matches current Vanilla persisted leg-type IDs (`NORMAL = 0` for plain splays, `XSPLAY = 2`, and `BACK = 3`); earlier Sketch databases and archives using interim IDs `2`, `3`, and `11` are not migrated and can be misclassified when reopened or imported.
- Vanilla briefly used the same interim numbering after the upstream change on April 6, 2026, then reverted it on May 14, 2026 without migration; surveys created by affected Vanilla builds can likewise retain incompatible leg-type values.
- Sketch combines a paired named backsight with its foresight in processed CSV and Compass DAT. Affected builds reverse only the first backsight reading and can include active repeats of deleted shots, shortening legs or changing their direction. Regenerate affected exports from the source survey after the fix.
- The optional minimum splay-leg angle in Compass DAT export can reject perpendicular wall splays and understate passage dimensions, including reporting zero width on a measured side.
- Compass `.dat` import now uses the Android provider's display name, so valid files exposed through opaque URI IDs retain their `.dat` suffix.
- Native Sketch ZIP import preserves fixed-point horizontal and vertical accuracy even when the point has no converted coordinate system.
- Native Sketch survey ZIPs serialize shot distances to 0.001 m and bearings and inclinations to 0.01 degrees in `survey.sql`; ZIP round trips can round stored measurements and are not exact-value recovery snapshots.
- A literal line break in a database comment splits its record in native Sketch `survey.sql`. The current ZIP importer reads one line per record and cannot reconstruct that comment.
- GPX export filenames now resolve back to the GPX format through the shared extension registry.
- Sketch symbol files now carry private `sketch_picker_category`, `sketch_picker_section`, and `sketch_search_terms` directives; a future Vanilla symbol conversion path must strip or safely ignore these directives while preserving the standard symbol definition.

- Survey shot instrument addresses now come from the receiving connection. Earlier quick swaps could persist the selected device instead of the actual source in survey databases and native ZIPs; existing instrument attribution is not reconstructed.

## Unsupported import/export formats

- Compass `.dat` import now combines backsights, applies per-survey corrections and declination, preserves `L`/`P`/`X` exclusions and To-station LRUD, and omits invalid measurement placeholders. Earlier imports are not repaired and require comparison with the source before reimport. Compass's `C` flag (disable loop adjustment) still has no equivalent in Sketch.
- Sketch writes Compass splays as `#|S#` records with a synthetic endpoint. The Sketch Compass importer treats each as an ordinary traverse leg, adding its length and endpoint to the imported centerline.

- Cavewhere's Compass `.dat` exporter writes native metric distances and LRUD instead of standard decimal feet. Select the explicit **Cavewhere DAT units** import option for affected exports such as `TB.dat`; standard Compass interpretation remains the default, and the choice resets for each import. Existing saved surveys are not rescaled.

- Survex `.svx` import now preserves scoped units and column order, combines fore/back readings, and accepts explicit vertical shots. Earlier Sketch and current Vanilla imports can contain mis-scaled lengths and missing backsight-only or vertical shots; correcting the importer does not repair those saved surveys, which require comparison with the original source before reimport or repair.

- TopoDroid Sketch survey ZIP import intentionally ignores embedded `points.zip`, `lines.zip`, and `areas.zip`, and Sketch export does not create them. Native Sketch ZIPs therefore render against the receiving installation's symbol definitions and code: differing builds or symbol state can reverse the apparent side of directional lines or omit newer smart-point text such as passage height. A future dedicated Vanilla import path may need to translate Vanilla-only symbol references and definitions into Sketch-standard tools before opening drawings.
