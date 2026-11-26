package com.topodroid.store;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The single name field used by a user station, section point or section line in a TDR item. */
public final class DrawingItemName {
  // Keep the option token in place, including any quotes, while its name lives in a foreign key.
  private static final String EMPTY_SECTION = ".";
  private static final Pattern TOKEN = Pattern.compile("\"[^\"]*\"|\\S+");
  final boolean station;
  final String name;
  private final int offset, end;
  private final String prefix, suffix;

  private DrawingItemName(boolean station,String name,int offset,int end,String prefix,String suffix) {
    this.station=station; this.name=name; this.offset=offset; this.end=end;
    this.prefix=prefix; this.suffix=suffix;
  }

  static DrawingItemName read(int codec, byte[] data) throws IOException {
    if (data.length==0) throw new IOException("Empty drawing item");
    int kind=data[0];
    if (kind!='U' && kind!='P' && kind!='L') return null;
    ByteArrayInputStream bytes=new ByteArrayInputStream(data);
    DataInputStream in=new DataInputStream(bytes);
    in.readByte();
    if (kind=='U') {
      in.skipBytes(12+(codec>=401090 ? 4 : 0)+(codec>=401160 ? 4 : 0));
      int at=data.length-bytes.available();
      String label=in.readUTF();
      if (bytes.available()!=0) throw new IOException("Trailing bytes in user station");
      return new DrawingItemName(true,label,at,data.length,"","");
    }
    if (kind=='P') in.readLong();
    String symbol=in.readUTF();
    if (!"section".equals(symbol) && !symbol.endsWith(":section")) return null;
    if (codec>=401147) in.readUTF();
    in.skipBytes(kind=='P' ? 8 : 6+(codec>=602055 ? 4 : 0));
    if (codec>=401090) in.readInt();
    if (codec>=401160) in.readInt();
    if (kind=='P' && codec>=303066) in.readUTF();
    int at=data.length-bytes.available();
    String options=in.readUTF();
    String key=kind=='P' ? "-scrap" : "-id";
    Matcher token=optionToken(options,key);
    if (token==null) return null;
    int start=token.start(), stop=token.end();
    if (quoted(token.group())) { ++start; --stop; }
    return new DrawingItemName(false,options.substring(start,stop),at,data.length-bytes.available(),
        options.substring(0,start),options.substring(stop));
  }

  private static boolean quoted(String token) {
    return token.length()>=2 && token.charAt(0)=='"' && token.charAt(token.length()-1)=='"';
  }

  private static Matcher optionToken(String options,String key) {
    Matcher token=TOKEN.matcher(options);
    while (token.find()) {
      if (key.equals(token.group()) && token.find() && !token.group().startsWith("-")) return token;
    }
    return null;
  }

  /** Read section options with the same quoting rules used to capture and restore their values. */
  public static String sectionOption(String options,String key) {
    Matcher value=optionToken(options,key);
    if (value==null) return null;
    String token=value.group();
    return quoted(token) ? token.substring(1,token.length()-1) : token;
  }

  byte[] replace(byte[] data,String value) throws IOException {
    if (name.equals(value)) return data;
    ByteArrayOutputStream bytes=new ByteArrayOutputStream(data.length);
    bytes.write(data,0,offset);
    new DataOutputStream(bytes).writeUTF(prefix+value+suffix);
    bytes.write(data,end,data.length-end);
    return bytes.toByteArray();
  }

  byte[] geometry(byte[] data) throws IOException {
    return name.isEmpty() ? data : replace(data,station ? "" : EMPTY_SECTION);
  }
}
