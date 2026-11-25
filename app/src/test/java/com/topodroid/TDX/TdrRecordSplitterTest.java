package com.topodroid.TDX;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.Collections;
import com.topodroid.store.TdrCodec;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.Test;
import static org.junit.Assert.*;

@com.topodroid.qa.TestFeatures({com.topodroid.qa.TestFeatures.Feature.DATA})
public class TdrRecordSplitterTest {
  @Test public void fixtureDrawingsRoundTripWithTheOriginalRecordBoundaries() throws Exception {
    int drawings = 0, items = 0;
    for (String name : Arrays.asList("Demo.zip", "Kitchen.zip", "legacy-workdir-v60.zip")) {
      try (ZipFile zip = new ZipFile(new File("src/androidTest/assets/fixtures", name))) {
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
          ZipEntry entry = entries.nextElement();
          if (!entry.getName().endsWith(".tdr")) continue;
          ByteArrayOutputStream raw = new ByteArrayOutputStream();
          try (InputStream in = zip.getInputStream(entry)) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) raw.write(buffer, 0, n);
          }
          byte[] bytes = raw.toByteArray();
          TdrCodec.Drawing original = TdrCodec.split(bytes);
          ByteArrayOutputStream output = new ByteArrayOutputStream();
          TdrCodec.write(output, original, original.version, null);
          TdrCodec.Drawing copy = TdrCodec.split(output.toByteArray());
          int[] index = {0};
          int codec = SketchDrawingRewrite.scan(bytes, (kind, scrap, start, end, media) -> {
            if ("PTYZLAJU".indexOf(kind) < 0) return;
            TdrCodec.Item item = copy.items.get(index[0]++);
            assertEquals(scrap, item.scrap);
            assertEquals(kind, item.kind);
            assertEquals(media < 0 ? -1 : media - start, item.mediaIdOffset);
            assertArrayEquals(Arrays.copyOfRange(bytes, start, end), item.data);
          });
          assertEquals(codec, copy.version);
          assertEquals(index[0], copy.items.size());
          assertEquals(original.scraps, copy.scraps);
          assertEquals(original.name, copy.name);
          assertEquals(original.type, copy.type);
          assertArrayEquals(original.bounds, copy.bounds);
          assertArrayEquals(original.plotInfo, copy.plotInfo);
          assertEquals(original.stations.size(), copy.stations.size());
          for (int i = 0; i < original.stations.size(); i++)
            assertArrayEquals(original.stations.get(i), copy.stations.get(i));
          drawings++;
          items += index[0];
        }
      }
    }
    assertEquals(10, drawings);
    assertEquals(868, items);
  }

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
