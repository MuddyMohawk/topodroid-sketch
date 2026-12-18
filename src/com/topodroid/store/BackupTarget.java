package com.topodroid.store;

import java.io.IOException;
import java.io.InputStream;

/** Paths are relative to a single backup root. Publication never overwrites an existing file. */
public interface BackupTarget {
  /** Stable location identifier for restore history. */
  String location();
  /** Return direct child names. A directory that has not been created yet is empty. */
  String[] list(String directory) throws IOException;
  /** Size in bytes, or -1 for a missing file. */
  long size(String path) throws IOException;
  long available() throws IOException;
  InputStream open(String path) throws IOException;
  /** The caller owns the input stream. Return only after a successful flush and close. */
  void writeNew(String path, InputStream source) throws IOException;
}
