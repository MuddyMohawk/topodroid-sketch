package com.topodroid.TDX;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.Collections;
import java.util.zip.ZipFile;
import org.junit.Test;
import static org.junit.Assert.*;

@com.topodroid.qa.TestFeatures({com.topodroid.qa.TestFeatures.Feature.DATA})
public class TdrRecordSplitterTest {
  @Test public void demoRecordsCoverExactlyTheBytesPreservedByRewrite() throws Exception {
    File archive = new File("src/androidTest/assets/fixtures/Demo.zip");
    try (ZipFile zip = new ZipFile(archive);
         InputStream input = zip.getInputStream(zip.getEntry("Demo-Demop.tdr"))) {
      ByteArrayOutputStream source = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      int count;
      while ((count = input.read(buffer)) != -1) source.write(buffer, 0, count);
      byte[] bytes = source.toByteArray();
      ByteArrayOutputStream records = new ByteArrayOutputStream();
      records.write(bytes, 0, 5); // V and its version
      StringBuilder kinds = new StringBuilder();
      int version = SketchDrawingRewrite.scan(bytes, (kind, scrap, start, end, mediaId) -> {
        assertEquals(records.size(), start);
        assertEquals(kind, bytes[start]);
        records.write(bytes, start, end-start);
        kinds.append(kind);
      });
      assertEquals(604027, version);
      assertTrue(kinds.toString(), kinds.toString().startsWith("SI"));
      assertTrue(kinds.indexOf("L") > 0 && kinds.indexOf("P") > 0);
      assertEquals(248, kinds.chars().filter(kind -> kind == 'L').count());
      assertEquals(169, kinds.chars().filter(kind -> kind == 'P').count());
      assertEquals('E', kinds.charAt(kinds.length()-1));
      assertArrayEquals(bytes, records.toByteArray());
      assertArrayEquals(SketchDrawingRewrite.rewrite(bytes, Collections.emptyMap(), 0, 0), records.toByteArray());
    }
  }
}
