package com.topodroid.TDX;

import java.io.IOException;
import java.util.List;

/** Byte representation of a plot, independent of the store that supplied its items. */
interface SketchItemSource {
  final class Item {
    final int scrap, codec;
    final byte[] bytes;
    final int mediaIdOffset;
    final long referenceAsset;

    Item(int scrap, byte[] bytes, int mediaIdOffset) {
      this(scrap,bytes,mediaIdOffset,0,0);
    }

    Item(int scrap, byte[] bytes, int mediaIdOffset, int codec, long referenceAsset) {
      this.referenceAsset = referenceAsset;
      this.codec = codec;
      this.scrap = scrap;
      this.bytes = bytes;
      this.mediaIdOffset = mediaIdOffset;
    }
  }

  final class Drawing {
    final int version;
    final List<Item> items;

    Drawing(int version, List<Item> items) {
      this.version = version;
      this.items = items;
    }
  }

  /** A plot row can exist before its first drawing file has been saved. */
  Drawing read(String survey, String plot) throws IOException;
}
