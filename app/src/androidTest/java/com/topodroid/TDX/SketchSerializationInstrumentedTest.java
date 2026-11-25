package com.topodroid.TDX;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.RectF;
import androidx.test.platform.app.InstrumentationRegistry;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.TdrCodec;
import com.topodroid.types.PlotType;
import com.topodroid.util.TDVersion;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.FAST)
@TestFeatures({TestFeatures.Feature.DATA, TestFeatures.Feature.DRAWING})
public class SketchSerializationInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();

  private static SketchItemSource.Drawing serialize(DrawingCommandManager manager, PlotInfo plot, String name)
      throws IOException {
    ByteArrayOutputStream stream = new ByteArrayOutputStream();
    try (DataOutputStream out = new DataOutputStream(stream)) {
      manager.exportDataStream((int)plot.type, out, plot, name, (int)plot.azimuth, 0);
    }
    byte[] bytes = stream.toByteArray();
    List<SketchItemSource.Item> items = new ArrayList<>();
    int version = SketchDrawingRewrite.scan(bytes, (kind, scrap, start, end, media) -> {
      if ("PTYZLAJU".indexOf(kind) >= 0) {
        items.add(new SketchItemSource.Item(scrap, Arrays.copyOfRange(bytes, start, end), -1));
      }
    });
    return new SketchItemSource.Drawing(version, items);
  }

  private static void compare(String description, SketchItemSource.Drawing expected, SketchItemSource.Drawing actual,
      boolean compareBytes, List<String> differences) {
    if (expected.items.size() != actual.items.size()) {
      differences.add(description + " expected " + expected.items.size() + " items, found " + actual.items.size());
      return;
    }
    for (int i = 0; i < expected.items.size(); ++i) {
      SketchItemSource.Item old = expected.items.get(i);
      SketchItemSource.Item fresh = actual.items.get(i);
      if (old.scrap != fresh.scrap || old.bytes[0] != fresh.bytes[0]
          || (compareBytes && !Arrays.equals(old.bytes, fresh.bytes))) {
        int offset = 0;
        while (offset < Math.min(old.bytes.length, fresh.bytes.length) && old.bytes[offset] == fresh.bytes[offset]) ++offset;
        differences.add(description + " item " + i + " (" + (char)old.bytes[0] + ", scrap " + old.scrap
            + ") first differing byte " + offset + ", lengths " + old.bytes.length + " and " + fresh.bytes.length);
      }
    }
  }

  static void render(DrawingCommandManager manager) {
    Bitmap bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888);
    try {
      RectF bounds = manager.getBoundingBox();
      bounds.inset(-1, -1);
      Matrix transform = new Matrix();
      transform.setRectToRect(bounds, new RectF(0, 0, 512, 512), Matrix.ScaleToFit.CENTER);
      float zoom = Math.min(512f / bounds.width(), 512f / bounds.height());
      Canvas canvas = new Canvas(bitmap);
      int firstScrap = manager.scrapIndex();
      do {
        manager.executeAll(canvas, zoom, null, false, transform, 1 / zoom, bounds, false);
      } while (manager.toggleScrapIndex(false, 1) != firstScrap);
    } finally { bitmap.recycle(); }
  }

  @Test public void fixtureItemsKeepTheirBytesAcrossRenderAndReserialization() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    List<String> differences = new ArrayList<>();
    int tested = 0;
    for (String survey : Arrays.asList("Demo", "Kitchen")) {
      long sid = fixtures.importFileProject(survey);
      for (PlotInfo plot : TopoDroidApp.mData.selectAllPlots(sid)) {
        File file = SketchManagementService.drawingFile(survey, plot.name);
        if (!file.exists()) continue;
        String name = survey + "-" + plot.name;
        SketchItemSource.Drawing source = new TdrFileItemSource().read(survey, plot.name);
        DrawingSurface[] surface = new DrawingSurface[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
          DrawingSurface view = new DrawingSurface(fixtures.app, null);
          int mode = PlotType.isPlan(plot.type) ? DrawingSurface.DRAWING_PLAN :
              PlotType.isProfile(plot.type) ? DrawingSurface.DRAWING_PROFILE : DrawingSurface.DRAWING_SECTION;
          view.resetManager(mode, name, PlotType.isExtended(plot.type));
          view.setManager(mode, (int)plot.type);
          surface[0] = view;
        });
        assertTrue(name, DrawingIO.doLoadDataStream(surface[0], file.getPath(), 0, 0,
            new SymbolsPalette(), null, false, plot.name));
        DrawingCommandManager manager = surface[0].getManager(plot.type);
        SketchItemSource.Drawing before = serialize(manager, plot, name);
        compare(name + " load", source, before, source.version == TDVersion.compatCode(), differences);

        render(manager);
        compare(name + " render", before, serialize(manager, plot, name), true, differences);
        tested += source.items.size();
      }
    }
    assertEquals("Phase 01 fixture inventory", 434, tested);
    assertTrue(differences.toString(), differences.isEmpty());
  }

  @Test public void nativeArchiveKeepsEveryLiveItemInPlotOrderAcrossWorkFolders() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    for (String survey : Arrays.asList("Kitchen","Demo")) {
      fixtures.switchFolder("source-" + survey); fixtures.open();
      long sid = fixtures.importAsset(survey);
      java.util.Map<String,List<byte[]>> expected = new java.util.LinkedHashMap<>();
      try (com.topodroid.store.ProjectRegistry.Connection source = TopoDroidApp.mData.db(sid)) {
        for (PlotInfo plot : TopoDroidApp.mData.selectAllPlots(sid)) {
          SketchItemSource.Drawing stored = new RowItemSource(source.database).read(survey,plot.name);
          if (stored == null) continue;
          List<byte[]> bytes = new ArrayList<>();
          for (SketchItemSource.Item item : stored.items) {
            TdrCodec.Item original = new TdrCodec.Item(item.codec,item.scrap,item.bytes);
            bytes.add(original.codec == TDVersion.compatCode() ? original.data : DrawingIO.encodeCurrentItem(original));
          }
          expected.put(plot.name,bytes);
        }
      }
      File archive = new File(QaFixtureRule.root(),survey + "-roundtrip.zip");
      assertTrue(new Archiver().archiveSurvey(fixtures.app,android.net.Uri.fromFile(archive)));
      fixtures.switchFolder("destination-" + survey); fixtures.open();
      assertTrue(new Archiver().unArchive(fixtures.app,archive.getPath(),false) >= 0);
      sid = fixtures.activate(survey);
      try (com.topodroid.store.ProjectRegistry.Connection destination = TopoDroidApp.mData.db(sid)) {
        assertTrue(com.topodroid.store.SketchCutover.usesRows(destination.database));
        for (PlotInfo plot : TopoDroidApp.mData.selectAllPlots(sid)) {
          SketchItemSource.Drawing actual = new RowItemSource(destination.database).read(survey,plot.name);
          List<byte[]> bytes = expected.remove(plot.name);
          if (bytes == null) { assertNull(actual); continue; }
          assertNotNull(plot.name,actual);
          assertEquals(plot.name,bytes.size(),actual.items.size());
          for (int n=0; n<bytes.size(); n++) assertArrayEquals(plot.name + " item " + n,bytes.get(n),actual.items.get(n).bytes);
          assertFalse(SketchManagementService.drawingFile(survey,plot.name).exists());
        }
      }
      assertTrue(expected.isEmpty());
    }
  }

  @Test public void mixedCodecExportReencodesEveryItemWithItsOwnVersion() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    fixtures.importFileProject("Demo");
    TdrCodec.Drawing drawing = TdrCodec.split(LegacySketchJournalFixture.read(
        SketchManagementService.drawingFile("Demo", "Demop")));
    assertEquals(604027, drawing.version);
    int current = TDVersion.compatCode();
    TdrCodec.Item old = drawing.items.get(0);
    drawing.items.set(0, new TdrCodec.Item(current, old.scrap, DrawingIO.encodeCurrentItem(old)));
    List<byte[]> expected = new ArrayList<>();
    for (TdrCodec.Item item : drawing.items) expected.add(DrawingIO.encodeCurrentItem(item));
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    int[] conversions = {0};
    TdrCodec.write(bytes, drawing, current, item -> {
      conversions[0]++;
      return DrawingIO.encodeCurrentItem(item);
    });
    TdrCodec.Drawing exported = TdrCodec.split(bytes.toByteArray());
    assertEquals(current, exported.version);
    assertEquals(expected.size(), conversions[0]);
    assertEquals(expected.size(), exported.items.size());
    for (int i = 0; i < expected.size(); i++) assertArrayEquals(expected.get(i), exported.items.get(i).data);
  }

  @Test public void userStationKeepsItsSavedDrawingLevel() throws Exception {
    DrawingStationUser station = new DrawingStationUser("B", 30, 18, 0, 1);
    station.mLevel = DrawingLevel.LEVEL_CEIL;
    ByteArrayOutputStream original = new ByteArrayOutputStream();
    station.toDataStream(new DataOutputStream(original), -1);
    try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(original.toByteArray()))) {
      assertEquals('U', in.readUnsignedByte());
      DrawingStationUser restored = DrawingStationUser.loadDataStream(TDVersion.compatCode(), in);
      assertNotNull(restored);
      assertEquals(-1, in.read());
      ByteArrayOutputStream encoded = new ByteArrayOutputStream();
      restored.toDataStream(new DataOutputStream(encoded), -1);
      assertEquals("Saved station drawing level", station.mLevel, restored.mLevel);
      assertArrayEquals(original.toByteArray(), encoded.toByteArray());
    }
  }
}
