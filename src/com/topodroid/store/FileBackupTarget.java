package com.topodroid.store;

import java.io.*;

/** An explicitly selected directory on direct storage, including a writable SD card. */
public final class FileBackupTarget implements BackupTarget {
  private final File root;

  public FileBackupTarget(File directory) throws IOException {
    root = directory.getCanonicalFile();
    if (!root.isDirectory()) throw new IOException("Backup folder unavailable: " + directory);
  }

  @Override public String location() { return root.getPath(); }

  private File resolve(String path) throws IOException {
    if (!root.isDirectory()) throw new IOException("Backup folder unavailable: " + root);
    if (path.isEmpty()) return root;
    for (String part : path.split("/", -1)) {
      if (part.isEmpty() || part.equals(".") || part.equals("..") ||
          part.indexOf('\\') >= 0 || part.indexOf('\0') >= 0)
        throw new IOException("Invalid backup path: " + path);
    }
    File f = new File(root, path);
    if (!f.equals(f.getCanonicalFile())) throw new IOException("Unexpected link in backup path: " + path);
    return f;
  }

  @Override public String[] list(String path) throws IOException {
    File dir = resolve(path);
    if (!dir.exists()) return new String[0];
    String[] result = dir.list();
    if (result == null) throw new IOException("Cannot list backup folder: " + dir);
    return result;
  }

  @Override public long size(String path) throws IOException {
    File f = resolve(path);
    if (!f.exists()) return -1;
    if (!f.isFile()) throw new IOException("Not a backup file: " + path);
    return f.length();
  }

  @Override public long available() throws IOException { return resolve("").getUsableSpace(); }

  File protection(String folder) throws IOException { return resolve(folder+"/protection.state"); }

  /** The only removal primitive for retention. Never accept a directory or an arbitrary filename. */
  void removeNative(String folder,String path) throws IOException {
    if (!folder.matches("[^/]+ \\[[0-9a-f]{8}\\]") ||
        !path.matches("gen/[0-9]{8}-[0-9]{6}-[0-9]+\\.(sqlite|json)|assets/[0-9a-f]{32}\\.[a-z0-9]+|symbols/(point|line|area)/[0-9a-f]{64}"))
      throw new IOException("Not a native backup file: "+path);
    File file=resolve(folder+"/"+path);
    if (!file.isFile() || !file.delete()) throw new IOException("Cannot remove backup file: "+path);
  }

  @Override public InputStream open(String path) throws IOException {
    return new BufferedInputStream(new FileInputStream(resolve(path)));
  }

  @Override public void writeNew(String path, InputStream source) throws IOException {
    File file = resolve(path);
    File dir = file.getParentFile();
    if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory())
      throw new IOException("Cannot create backup directory: " + dir);
    // Stage in the same directory. Process death during the copy must not leave a truncated
    // shared asset that prevents all later generations from using its name.
    File staged = File.createTempFile(".pending-", ".tmp", dir);
    boolean reserved = false;
    try {
      copy(source,staged);
      // Reserve exclusively before rename: Android renameTo can replace an existing file.
      reserved = resolve(path).createNewFile();
      if (!reserved) throw new IOException("Already exists: " + path);
      if (!staged.renameTo(file)) {
        // Some filesystems cannot rename over our reservation.
        try (InputStream in = new FileInputStream(staged)) { copy(in,file); }
        if (!staged.delete()) throw new IOException("Cannot remove staged backup file: " + path);
      }
    } catch (IOException | RuntimeException error) {
      if (reserved && !file.delete()) error.addSuppressed(new IOException("Incomplete backup file: " + path));
      if (staged.exists() && !staged.delete()) error.addSuppressed(new IOException("Incomplete staging file: " + staged));
      throw error;
    }
  }

  private static void copy(InputStream source,File file) throws IOException {
    try (FileOutputStream out = new FileOutputStream(file)) {
      byte[] block = new byte[65536];
      for (int n; (n = source.read(block)) != -1;) out.write(block, 0, n);
      out.getFD().sync();
    }
  }
}
