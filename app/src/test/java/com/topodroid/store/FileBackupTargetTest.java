package com.topodroid.store;

import com.topodroid.qa.TestFeatures;
import java.io.*;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

@TestFeatures(TestFeatures.Feature.DATA)
public class FileBackupTargetTest {
  @Rule public final TemporaryFolder temp = new TemporaryFolder();

  private static InputStream input(int value) {
    return new ByteArrayInputStream(new byte[]{(byte)value});
  }

  @Test public void interruptedWritesAndNameCollisionsNeverChangeExistingData() throws Exception {
    FileBackupTarget target = new FileBackupTarget(temp.getRoot());
    target.writeNew("gen/a.sqlite",input(11));
    try { target.writeNew("gen/a.sqlite",input(12)); fail(); }
    catch (IOException e) { assertTrue(e.getMessage().contains("Already exists")); }
    try {
      target.writeNew("gen/b.sqlite",new InputStream() {
        int remaining = 1000;
        @Override public int read() throws IOException {
          if (remaining-- <= 0) throw new IOException("interrupted");
          return 1;
        }
      });
      fail();
    } catch (IOException e) { assertEquals("interrupted",e.getMessage()); }
    assertArrayEquals(new String[]{"a.sqlite"},target.list("gen"));
    assertEquals(-1,target.size("gen/b.sqlite"));
    try (InputStream saved = target.open("gen/a.sqlite")) {
      assertEquals(11,saved.read());
      assertEquals(-1,saved.read());
    }
  }

  @Test public void refusesPathsOutsideDestinationAndDisappearingRoots() throws Exception {
    File dir = temp.newFolder("destination");
    FileBackupTarget target = new FileBackupTarget(dir);
    for (String path : new String[]{"../project.sqlite","a/../b","a/./b","a//b","a\\b","/root","a/","a\0b"}) {
      try { target.writeNew(path,input(7)); fail(path); }
      catch (IOException expected) { assertTrue(expected.toString(),expected.getMessage().contains("path")); }
    }
    assertEquals(0,target.list("").length);
    Files.delete(dir.toPath());
    try { target.writeNew("nested/file",input(7)); fail(); }
    catch (IOException expected) { assertTrue(expected.getMessage().contains("unavailable")); }
    assertFalse(dir.exists());
  }
}
