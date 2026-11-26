package com.topodroid.store;

import com.topodroid.qa.TestFeatures;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.regex.Pattern;
import org.junit.Test;
import static org.junit.Assert.*;

@TestFeatures(TestFeatures.Feature.DATA)
public class ShotOrderSourceTest {
  private static String dataHelperSource() throws Exception {
    Path file = Paths.get("src/com/topodroid/TDX/DataHelper.java");
    if (!Files.exists(file)) file = Paths.get("..").resolve(file);
    return new String(Files.readAllBytes(file), StandardCharsets.UTF_8)
        .replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
  }

  @Test public void projectQueriesCannotFilterByCatalogSurveyId() throws Exception {
    String source = dataHelperSource().replaceAll(
        "(?ms)^([ ]+)(?:synchronized )?(?:long loadFromFile|boolean dumpToFile)\\s*\\(.*?^\\1\\}", "");
    assertFalse("Project tables have no surveyId column",Pattern.compile("\\bsurveyId\\b").matcher(source).find());
  }

  @Test public void surveyQueriesCannotUseShotIdentityAsListPosition() throws Exception {
    String source = dataHelperSource();
    assertFalse(source.contains("shiftShotsId"));
    assertFalse(Pattern.compile("(?i)\\bfrom\\s+shots\\b[^\";]*?\\border\\s+by\\s+(?:shots\\.)?id\\b")
        .matcher(source).find());
    assertFalse(Pattern.compile("(?is)\\.query\\(\\s*(?:SHOT_TABLE|\"shots\")\\s*,[^;]*?,\\s*null\\s*,\\s*null\\s*,\\s*\"id(?:\\s+(?:asc|desc))?\"")
        .matcher(source).find());
  }
}
