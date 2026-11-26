package com.topodroid.store;

import com.topodroid.TDX.SketchDrawingRewrite;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** TDR framing and record boundaries. Item geometry is opaque to the writer. */
public final class TdrCodec {
  private TdrCodec() { }

  public static final class Item {
    public final int codec, scrap, mediaIdOffset;
    public final char kind;
    public final String symbol;
    public final byte[] data;
    public final boolean hasMediaLink;

    public int mediaId() {
      return mediaIdOffset < 0 ? 0 : java.nio.ByteBuffer.wrap(data).getInt(mediaIdOffset);
    }

    public byte[] mediaBytes(long id) throws IOException {
      if (id != (int)id) throw new IOException("Media ID exceeds the TDR format");
      if (mediaIdOffset < 0 || mediaId() == id) return data;
      byte[] copy = data.clone();
      java.nio.ByteBuffer.wrap(copy).putInt(mediaIdOffset,(int)id);
      return copy;
    }

    public Item withMediaLink(long id) throws IOException {
      if (mediaIdOffset < 0 || id == 0) return this;
      return new Item(codec,scrap,mediaBytes(id),mediaIdOffset,true);
    }

    public Item withReferenceLink() throws IOException {
      return new Item(codec,scrap,data,mediaIdOffset,true);
    }

    /** Image filename used by a reference-symbol point in this record's original codec. */
    public String referenceName() throws IOException {
      if (kind != 'P' || !("reference".equals(symbol) || symbol.endsWith(":reference"))) return null;
      DataInputStream in = payload(data);
      in.readLong();
      in.readUTF();
      if (codec >= 401147) in.readUTF();
      in.readFloat();
      in.readInt();
      if (codec >= 401090) in.readInt();
      if (codec >= 401160) in.readInt();
      if (codec >= 303066) in.readUTF();
      String[] options = in.readUTF().trim().split("\\s+");
      for (int i = 0; i + 1 < options.length; i++)
        if ("-refsrc".equals(options[i])) return options[i+1];
      return null;
    }

    public Item(int codec, int scrap, byte[] data) throws IOException {
      this(codec, scrap, data, SketchDrawingRewrite.scanItem(codec, data));
    }

    private Item(int codec, int scrap, byte[] data, int mediaIdOffset) throws IOException {
      this(codec,scrap,data,mediaIdOffset,false);
    }

    private Item(int codec, int scrap, byte[] data, int mediaIdOffset, boolean linked) throws IOException {
      hasMediaLink = linked;
      this.codec = codec;
      this.scrap = scrap;
      this.data = data;
      this.mediaIdOffset = mediaIdOffset;
      kind = (char)data[0];
      DataInputStream in = payload(data);
      switch (kind) {
        case 'P': in.readLong(); symbol = in.readUTF(); break;
        case 'L': case 'A': symbol = in.readUTF(); break;
        case 'T': symbol = "label"; break;
        case 'Y': symbol = "photo"; break;
        case 'Z': symbol = "audio"; break;
        default: symbol = null;
      }
    }
  }

  public static final class Drawing {
    public final int version;
    public String name;
    public int type, projection;
    public byte[] bounds, plotInfo;
    public final List<Integer> scraps = new ArrayList<>();
    public final List<Item> items = new ArrayList<>();
    public final List<byte[]> stations = new ArrayList<>();

    public Drawing(int version) { this.version = version; }
  }

  private static DataInputStream payload(byte[] record) {
    return new DataInputStream(new ByteArrayInputStream(record, 1, record.length - 1));
  }

  public static String userStationName(int codec,byte[] record) throws IOException {
    if (record.length==0 || record[0]!='U') throw new IOException("Expected a user-station record");
    int offset = stationLabelOffset(codec);
    if (record.length<offset+2) throw new IOException("Truncated station marker");
    DataInputStream in = new DataInputStream(new ByteArrayInputStream(record,offset,record.length-offset));
    String name = in.readUTF();
    if (in.available()!=0) throw new IOException("Trailing bytes in station marker");
    return name;
  }

  private static int stationLabelOffset(int codec) {
    // Record kind, two coordinates and scale, followed by level and scrap in later codecs.
    return 13 + (codec>=401090 ? 4 : 0) + (codec>=401160 ? 4 : 0);
  }

  /** Change the label without re-encoding a historical marker's coordinates or metadata. */
  public static byte[] renameUserStation(int codec,byte[] record,Map<String,String> names) throws IOException {
    String label = names.get(userStationName(codec,record));
    if (label==null) return record;
    java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(record.length);
    bytes.write(record,0,stationLabelOffset(codec));
    new DataOutputStream(bytes).writeUTF(label);
    return bytes.toByteArray();
  }

  public static Drawing split(byte[] bytes) throws IOException {
    DataInputStream prefix = new DataInputStream(new ByteArrayInputStream(bytes));
    if (prefix.readUnsignedByte() != 'V') throw new IOException("Missing drawing version");
    Drawing drawing = new Drawing(prefix.readInt());
    SketchDrawingRewrite.scan(bytes, (kind, scrap, start, end, media) -> {
      byte[] record = Arrays.copyOfRange(bytes, start, end);
      switch (kind) {
        case 'S':
          DataInputStream in = payload(record);
          drawing.name = in.readUTF();
          drawing.type = in.readInt();
          if (drawing.type == 8) drawing.projection = in.readInt();
          break;
        case 'I': drawing.bounds = record; break;
        case 'N': drawing.scraps.add(scrap); break;
        case 'D': drawing.plotInfo = record; break;
        case 'X': drawing.stations.add(record); break;
        case 'E': case 'F': break;
        default:
          drawing.items.add(new Item(drawing.version, scrap, record, media < 0 ? -1 : media - start));
      }
    });
    return drawing;
  }

  /** Supplies the app's current object decoder/encoder when a plot contains historical records. */
  public interface Reencoder { byte[] encode(Item item) throws IOException; }

  public static void write(OutputStream stream, Drawing drawing, int targetVersion, Reencoder reencoder)
      throws IOException {
    boolean convert = false, linked = false;
    for (Item item : drawing.items) {
      if (item.codec != targetVersion) convert = true;
      if (item.hasMediaLink) linked = true;
    }
    if (reencoder == null && (convert || linked)) throw new IOException("Drawing needs an item encoder for version " + targetVersion);
    Map<Integer,List<Item>> groups = new LinkedHashMap<>();
    for (int scrap : drawing.scraps) groups.put(scrap, new ArrayList<Item>());
    Set<String> points = new LinkedHashSet<>(), lines = new LinkedHashSet<>(), areas = new LinkedHashSet<>();
    for (Item stored : drawing.items) {
      Item item = (convert || stored.hasMediaLink) ? new Item(targetVersion, stored.scrap, reencoder.encode(stored)) : stored;
      if (item.kind != stored.kind) throw new IOException("Encoding changed drawing item kind");
      if (!groups.containsKey(item.scrap)) groups.put(item.scrap, new ArrayList<Item>());
      groups.get(item.scrap).add(item);
      if (item.symbol != null) {
        Set<String> palette = item.kind == 'L' ? lines : item.kind == 'A' ? areas : points;
        palette.add(item.symbol);
      }
    }
    DataOutputStream out = new DataOutputStream(stream);
    out.writeByte('V'); out.writeInt(targetVersion);
    out.writeByte('S'); out.writeUTF(drawing.name); out.writeInt(drawing.type);
    if (drawing.type == 8) out.writeInt(drawing.projection);
    out.writeUTF(palette(points)); out.writeUTF(palette(lines)); out.writeUTF(palette(areas));
    if (drawing.bounds != null) out.write(drawing.bounds);
    for (Map.Entry<Integer,List<Item>> group : groups.entrySet()) {
      out.writeByte('N'); out.writeInt(group.getKey());
      for (Item item : group.getValue()) out.write(item.data);
    }
    out.writeByte('F');
    if (drawing.plotInfo != null) out.write(drawing.plotInfo);
    for (byte[] record : drawing.stations) writeStation(out, record, drawing.version, targetVersion);
    out.writeByte('E');
    out.flush();
  }

  private static String palette(Set<String> symbols) {
    StringBuilder result = new StringBuilder();
    for (String symbol : symbols) result.append(symbol).append(',');
    return result.toString();
  }

  private static void writeStation(DataOutputStream out, byte[] record, int source, int target) throws IOException {
    if (source == target) { out.write(record); return; }
    DataInputStream in = payload(record);
    out.writeByte('X'); out.writeLong(in.readLong()); out.writeUTF(in.readUTF());
    int level = source >= 401090 ? in.readInt() : 1;
    int scrap = source >= 401160 ? in.readInt() : 0;
    if (target >= 401090) out.writeInt(level);
    if (target >= 401160) out.writeInt(scrap);
    int section = in.readInt();
    out.writeInt(section);
    if (section != -1) out.writeLong(in.readLong());
  }
}
