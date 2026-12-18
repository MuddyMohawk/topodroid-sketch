package com.topodroid.store;

import android.content.ContentValues;
import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/** Immutable project files. A published row always describes a fully written file. */
public final class AssetStore {
  public static final int PHOTO = 1, AUDIO = 2, REFERENCE_IMAGE = 3, OTHER = 4;
  private static final Pattern EXTENSION = Pattern.compile("[a-z0-9]+");
  private final ProjectStore project;
  private final File directory;

  public AssetStore(ProjectStore project) {
    this.project = project;
    directory = new File(new File(project.db().getPath()).getParentFile(), "assets");
  }

  public long put(File source, int kind, String ext) throws IOException {
    return put(source, kind, ext, null);
  }

  public long put(File source, int kind, String ext, String legacyName) throws IOException {
    return putFile(source,kind,ext,legacyName,UUID.randomUUID(),false);
  }

  /** A failed transaction can leave the immutable file behind. Retry that one job
   * with its original UUID. Independent captures never share an identity. */
  public long putCapture(File source,int kind,String ext,UUID identity) throws IOException {
    return putFile(source,kind,ext,null,identity,true);
  }

  private long putFile(File source,int kind,String ext,String legacyName,UUID identity,boolean capture) throws IOException {
    if (capture && EXTENSION.matcher(ext).matches()) {
      File prior = new File(directory,Uuids.hex(identity)+"."+ext);
      if (prior.exists()) {
        if (!prior.isFile() || !prior.equals(prior.getCanonicalFile()) || prior.length()!=source.length())
          throw new IOException("Invalid pending capture file");
        byte[] digest = hash(source);
        if (!Arrays.equals(digest,hash(prior))) throw new IOException("Pending capture checksum mismatch");
        return project.write(tx -> tx.insertAsset(identity,asset(kind,ext,null,prior.length(),digest)));
      }
    }
    long available = directory.getParentFile().getUsableSpace();
    if (available - 1024L * 1024 < source.length())
      throw new IOException("Insufficient free space to copy " + source.getName() + ". Free space and reopen the survey.");
    try (InputStream in = new FileInputStream(source)) {
      return put(in,kind,ext,legacyName,identity,null);
    }
  }

  public long put(InputStream source, int kind, String ext, String legacyName) throws IOException {
    return put(source,kind,ext,legacyName,UUID.randomUUID(),null);
  }

  private long put(InputStream source, int kind, String ext, String legacyName, UUID identity, byte[] expected)
      throws IOException {
    String extension = ext.toLowerCase(Locale.ROOT);
    if (!EXTENSION.matcher(extension).matches()) throw new IOException("Invalid asset extension");
    if (kind < PHOTO || kind > OTHER) throw new IOException("Unknown asset kind " + kind);
    if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory())
      throw new IOException("Cannot create asset directory " + directory);
    File staged = File.createTempFile(".tmp-", "", directory);
    File published = new File(directory, Uuids.hex(identity) + "." + extension);
    try {
      MessageDigest hash = sha256();
      long size = 0;
      try (FileOutputStream out = new FileOutputStream(staged)) {
        byte[] buffer = new byte[65536];
        int count;
        while ((count = source.read(buffer)) != -1) {
          out.write(buffer, 0, count);
          hash.update(buffer, 0, count);
          size += count;
        }
        out.getFD().sync();
      }
      byte[] digest = hash.digest();
      if (expected != null && !Arrays.equals(expected,digest)) throw new IOException("Source asset checksum changed");
      ContentValues row = asset(kind,extension,legacyName,size,digest);
      return project.write(tx -> {
        if (published.exists()) {
          // A transfer retry may reclaim a fully written orphan for the same source UUID.
          if (expected == null || !published.isFile() || !Arrays.equals(expected,hash(published)))
            throw new IOException("Asset filename is already occupied: " + published.getName());
        } else if (!staged.renameTo(published)) {
          throw new IOException("Cannot publish asset " + published.getName());
        }
        return tx.insertAsset(identity, row);
      });
    } finally {
      if (staged.exists() && !staged.delete()) com.topodroid.util.TDLog.e("Could not remove staged asset " + staged);
    }
  }

  private static ContentValues asset(int kind,String ext,String legacyName,long size,byte[] digest) {
    ContentValues row = new ContentValues();
    row.put("kind",kind);
    row.put("ext",ext);
    row.put("size",size);
    row.put("sha256",digest);
    row.put("legacy_name",legacyName);
    return row;
  }

  /** Null denotes a known asset whose bytes are pending. */
  public File file(long id) {
    return project.read(db -> {
      try (Cursor c = db.rawQuery("SELECT uuid,ext,size FROM asset WHERE id=? AND deleted=0",
          new String[]{Long.toString(id)})) {
        if (!c.moveToFirst()) throw new StoreException("Unknown asset " + id);
        File file = location(c);
        if (!file.exists()) return null;
        if (!file.isFile() || file.length() != c.getLong(2)) throw new StoreException("Damaged asset " + file.getName());
        return file;
      }
    });
  }

  public boolean verify(long id) throws IOException {
    return matches(id,null);
  }

  /** Compare the candidate (or the published file itself) to the recorded size and SHA-256. */
  public boolean matches(long id, File candidate) throws IOException {
    byte[] digest;
    File file;
    try (Cursor c = project.db().rawQuery("SELECT uuid,ext,size,sha256 FROM asset WHERE id=? AND deleted=0",
        new String[]{Long.toString(id)})) {
      if (!c.moveToFirst()) throw new StoreException("Unknown asset " + id);
      file = candidate == null ? location(c) : candidate;
      if (!file.isFile() || file.length() != c.getLong(2)) return false;
      digest = c.getBlob(3);
    }
    return Arrays.equals(digest,hash(file));
  }

  private static byte[] hash(File file) throws IOException {
    MessageDigest hash = sha256();
    try (InputStream in = new FileInputStream(file)) {
      byte[] buffer = new byte[65536];
      int count;
      while ((count = in.read(buffer)) != -1) hash.update(buffer, 0, count);
    }
    return hash.digest();
  }

  /** Preserve the asset identity when a survey transfer copies a reference into a second database. */
  public long copyFrom(AssetStore source, long id) throws IOException {
    try (Cursor c = source.project.db().rawQuery("SELECT uuid,ext,size,sha256,kind,legacy_name FROM asset WHERE id=? AND deleted=0",
        new String[]{Long.toString(id)})) {
      if (!c.moveToFirst()) throw new IOException("Source asset missing: " + id);
      UUID uuid = Uuids.fromBytes(c.getBlob(0));
      byte[] digest = c.getBlob(3);
      try (Cursor existing = project.db().rawQuery("SELECT id,ext,size,sha256,kind FROM asset WHERE lower(hex(uuid))=?",
          new String[]{Uuids.hex(uuid)})) {
        if (existing.moveToFirst()) {
          long found = existing.getLong(0);
          if (!c.getString(1).equals(existing.getString(1)) || c.getLong(2) != existing.getLong(2)
              || !Arrays.equals(digest,existing.getBlob(3)) || c.getInt(4) != existing.getInt(4) || !verify(found))
            throw new IOException("Destination asset differs from source: " + uuid);
          return found;
        }
      }
      File file = source.location(c);
      if (!file.isFile() || file.length() != c.getLong(2)) throw new IOException("Source asset missing or incomplete: " + uuid);
      try (InputStream in = new FileInputStream(file)) {
        return put(in,c.getInt(4),c.getString(1),c.getString(5),uuid,digest);
      }
    }
  }

  public static long namedAsset(SQLiteDatabase db, String name, int kind) {
    try (Cursor c = db.rawQuery("SELECT id FROM asset WHERE kind=? AND deleted=0"
        + " AND (legacy_name=? OR lower(hex(uuid))||'.'||ext=?) ORDER BY id DESC LIMIT 1",
        new String[]{Integer.toString(kind),name,name})) {
      return c.moveToFirst() ? c.getLong(0) : 0;
    }
  }

  private File location(Cursor c) {
    String ext = c.getString(1);
    if (!EXTENSION.matcher(ext).matches()) throw new StoreException("Invalid stored asset extension");
    return new File(directory, Uuids.hex(Uuids.fromBytes(c.getBlob(0))) + "." + ext);
  }

  private static MessageDigest sha256() {
    try { return MessageDigest.getInstance("SHA-256"); }
    catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
  }
}
