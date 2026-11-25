package com.topodroid.TDX;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class TdrFileItemSource implements SketchItemSource {
  public Drawing read(String survey, String plot) throws IOException {
    File file = SketchManagementService.drawingFile(survey, plot);
    if (!file.exists()) return null;
    byte[] bytes = LegacySketchJournalFixture.read(file);
    List<Item> items = new ArrayList<>();
    int version = SketchDrawingRewrite.scan(bytes, (kind, scrap, start, end, mediaId) -> {
      if ("PTYZLAJU".indexOf(kind) >= 0) {
        items.add(new Item(scrap, Arrays.copyOfRange(bytes, start, end), mediaId < 0 ? -1 : mediaId - start));
      }
    });
    return new Drawing(version, items);
  }
}
