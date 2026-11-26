package com.topodroid.store;

/** Legacy keys that carry a survey id need the same routing during conversion and use. */
public final class ProjectConfig {
  public static final String TOOLSET_SELECTION = "sketch_profile_survey_";
  private static final String SECTION = "section_refs:";

  private ProjectConfig() { }

  private static int start(String key) {
    if (key.startsWith(SECTION)) return SECTION.length();
    if (key.startsWith(TOOLSET_SELECTION)) return TOOLSET_SELECTION.length();
    return key.lastIndexOf(':') < 0 ? -1 : key.lastIndexOf(':') + 1;
  }

  public static long owner(String key) {
    if (key == null) return -1;
    if (key.startsWith("p_") || key.startsWith("l_") || key.startsWith("a_")) return -1;
    int start = start(key);
    if (start < 0) return -1;
    int end = key.startsWith(SECTION) ? key.indexOf(':', start) : key.length();
    if (end <= start) return -1;
    try {
      long sid = Long.parseLong(key.substring(start, end));
      return sid > 0 ? sid : -1;
    } catch (NumberFormatException e) { return -1; }
  }

  public static String localKey(String key) {
    if (owner(key)<=0 || key.startsWith(SECTION)) throw new IllegalArgumentException("Not a local setting: "+key);
    if (key.startsWith(TOOLSET_SELECTION)) return "sketch_profile_survey";
    return key.substring(0,key.lastIndexOf(':'));
  }

  public static Long sectionPlot(String key) {
    if (!key.startsWith(SECTION)) return null;
    try { return Long.valueOf(key.substring(key.lastIndexOf(':')+1)); }
    catch (NumberFormatException invalid) { throw new StoreException("Invalid section setting: "+key); }
  }
}
