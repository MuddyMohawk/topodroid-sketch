package com.topodroid.store;

import com.topodroid.qa.TestFeatures;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.*;

@TestFeatures({TestFeatures.Feature.DATA,TestFeatures.Feature.DRAWING})
public class DrawingItemNameTest {
  private byte[] historicalLine(String symbol,String options) throws IOException {
    ByteArrayOutputStream bytes=new ByteArrayOutputStream();
    DataOutputStream out=new DataOutputStream(bytes);
    out.writeByte('L'); out.writeUTF(symbol);
    out.writeByte(0); out.writeByte(1); out.writeInt(7);
    out.writeUTF(options);
    out.writeInt(1); out.writeFloat(-1.25f); out.writeFloat(2.5f); out.writeByte(0);
    return bytes.toByteArray();
  }

  @Test public void historicalSectionKeepsQuotedWhitespaceAndUnrelatedOptionsByteForByte() throws Exception {
    int codec=303066;
    String options="-text \"look -id elsewhere\"  -id\t\"xs-Δ old\" -private keep";
    byte[] original=historicalLine("group:section",options);
    DrawingItemName link=DrawingItemName.read(codec,original);
    assertEquals("xs-Δ old",link.name);
    byte[] stored=link.geometry(original);
    assertArrayEquals(historicalLine("group:section",options.replace("xs-Δ old",".")),stored);
    assertArrayEquals(original,DrawingItemName.read(codec,stored).replace(stored,link.name));
    assertNull(DrawingItemName.read(codec,historicalLine("wall",options)));
    assertNull(DrawingItemName.read(codec,historicalLine("section","-direction both")));
    byte[] empty=historicalLine("section","-id \"\" -direction both");
    assertArrayEquals(empty,DrawingItemName.read(codec,empty).geometry(empty));
  }
}
