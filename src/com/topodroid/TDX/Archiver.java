/* @file Archiver.java
 *
 * @author marco corvi
 * @date june 2012
 *
 * @brief TopoDroid survey archiver
 * --------------------------------------------------------
 *  Copyright This software is distributed under GPL-3.0 or later
 *  See the file COPYING.
 * --------------------------------------------------------
 */
package com.topodroid.TDX;

import com.topodroid.util.TDLog;
import com.topodroid.util.TDStatus;
import com.topodroid.util.TDString;
import com.topodroid.util.TDFile;
import com.topodroid.util.TDsafUri;
import com.topodroid.util.TDVersion;
import com.topodroid.prefs.TDSetting;
// import com.topodroid.types.PlotType;

import android.os.ParcelFileDescriptor;
import android.net.Uri;

import java.io.File;
import java.io.IOException;
import java.io.FileNotFoundException;
import java.io.ByteArrayOutputStream;
import java.io.BufferedReader;
import java.io.StringReader;

import java.io.InputStream;
import java.io.FileInputStream;
import java.io.BufferedInputStream;
import java.io.OutputStream;
import java.io.FileOutputStream;
import java.io.BufferedOutputStream;
import java.util.HashSet;
import java.util.Set;
// import java.util.zip.DataFormatException;
import java.util.zip.ZipOutputStream;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
// import java.util.zip.Inflater;
import java.util.zip.ZipFile;

// import java.nio.charsets.StandardCharsets; // API-19

import java.util.List;
import java.util.Locale;
// import java.util.ArrayList;

// import android.content.Context;
// import android.content.Intent;

public class Archiver
{
  private static final int BUF_SIZE = 4096;
  private byte[] data; // = new byte[ BUF_SIZE ];

  private static final class Manifest {
    int dbVersion;
    String survey;
  }
  private static final ThreadLocal<String> importDetail = new ThreadLocal<>();

  public static String takeImportDetail() {
    String message = importDetail.get();
    importDetail.remove();
    return message;
  }


  // private static String mManifestPath = null;

  private final static int ERR_OK_WITH_COLOR_RESET = 1;
  private final static int ERR_OK         =   0;
  private final static int ERR_IO         =  -1;
  private final static int ERR_TD_OLD     =  -2;
  private final static int ERR_DB_OLD     =  -3;
  private final static int ERR_DB_NEW     =  -4;
  private final static int ERR_NAME       =  -5;
  private final static int ERR_SURVEY     =  -6;
  private final static int ERR_NO_DB      =  -7;      
  private final static int ERR_SQL        =  -8;
  private final static int ERR_NUMBER     =  -9;
  private final static int ERR_FORMAT     = -10;
  private final static int ERR_FILE       = -11;
  private final static int ERR_MF_IO      = -12;
  private final static int ERR_MF_MISS    = -13;
  private final static int ERR_UNKNOWN    = -14;


  private final static String[] mManifestError = {
     "ok",
     "IO error",
     "survey archive version mismatch",
     "database version mismatch: manifest_DB_version < min_DB_version",
     "database version mismatch: manifest_DB_version > current DB_version",
     "survey name does not match filename",
     "survey already present",
     "no database", // 7
     "SQL error",
     "number format error",
     "mamifest format", // 10
     "manifest not found",
     "manifest IO error",
     "missing manifest",
     "unexpected error"
  };

  /** @return the manifest error string
   * @param k manifest error code (neg. = error)
   */
  static String getManifestError( int k )
  {
    if ( k >= 0 ) return mManifestError[0];
    if ( k <= ERR_UNKNOWN ) return mManifestError[ERR_UNKNOWN];
    return mManifestError[-k];
  }

  /** cstr
   */
  public Archiver( ) // TopoDroidApp app
  {
    data = new byte[ BUF_SIZE ];
  }

  /** add an entry to the ZIP archive
   * @param zos       zip output stream
   * @param name      zip-entry file
   * @param filepath  zip-entry pathname
   * @return true if successful
   */
  private boolean addEntry( ZipOutputStream zos, File name, String filepath )
  {
    if ( name == null || ! name.exists() ) return false;
    boolean ret = false;
    BufferedInputStream bis = null;
    try { 
      // TDLog.Log( TDLog.LOG_IO, "ZIP add file " + name.getPath() );
      bis = new BufferedInputStream( TDFile.getFileInputStream( filepath ), BUF_SIZE );
      ZipEntry entry = new ZipEntry( name.getName() );
      int cnt;
      zos.putNextEntry( entry );
      while ( (cnt = bis.read( data, 0, BUF_SIZE )) != -1 ) {
        zos.write( data, 0, cnt );
      }
      zos.closeEntry( );
      ret = true;
    } catch (FileNotFoundException e ) {
      TDLog.e( "ZIP 1 file not found " + e.getMessage() );
    } catch ( IOException e ) {
      TDLog.e( "ZIP 1 IO error " + e.getMessage() );
    } finally {
      if ( bis != null ) try { bis.close(); } catch (IOException e ) { /* ret = false; */ }
    }
    // TDLog.v( "ZIP add file " + name.getPath() + " return " + ret );
    return ret;
  }

  /** add an entry to the ZIP archive
   * @param zos       zip output stream
   * @param subdir    entry-file subdirectory 
   * @param filename  zip-entry filename
   * @return true if successful
   */
  private boolean addEntry( ZipOutputStream zos, String subdir, String filename )
  {
    // TDLog.v( "ZIP add entry. subdir: " + subdir + " filename: " + filename );
    boolean ret = false;
    BufferedInputStream bis = null;
    try { 
      // TDLog.Log( TDLog.LOG_IO, "ZIP add file " + file.getPath() );
      bis = new BufferedInputStream( TDFile.getMSinput( subdir, filename, "application/octet-stream" ), BUF_SIZE );
      ZipEntry entry = new ZipEntry( filename );
      int cnt;
      zos.putNextEntry( entry );
      while ( (cnt = bis.read( data, 0, BUF_SIZE )) != -1 ) {
        zos.write( data, 0, cnt );
      }
      zos.closeEntry( );
      ret = true;
    } catch (FileNotFoundException e ) {
      TDLog.e( "ZIP 2 file not found " + e.getMessage() );
    } catch ( IOException e ) {
      TDLog.e( "ZIP 2 IO error " + e.getMessage() );
    } finally {
      if ( bis != null ) try { bis.close(); } catch (IOException e ) { /* ret = false; */ }
    }
    return ret;
  }

  /** add an optional entry to the ZIP archive
   * @param zos       zip output stream
   * @param name      entry name
   * @param filepath  zip-entry pathname
   */
  private boolean addOptionalEntry( ZipOutputStream zos, File name, String filepath )
  {
    if ( name == null || ! name.exists() ) return true;
    // TDLog.v( "ZIP optional file " + name.getPath() );
    BufferedInputStream bis = null;
    try { 
      // TDLog.Log( TDLog.LOG_IO, "ZIP add file " + name.getPath() );
      bis = new BufferedInputStream( TDFile.getFileInputStream( filepath ), BUF_SIZE );
      ZipEntry entry = new ZipEntry( name.getName() );
      int cnt;
      zos.putNextEntry( entry );
      while ( (cnt = bis.read( data, 0, BUF_SIZE )) != -1 ) {
        zos.write( data, 0, cnt );
      }
      zos.closeEntry( );
    } catch (FileNotFoundException e ) {
      TDLog.e( "ZIP 3 file not found " + e.getMessage() );
      return false;
    } catch ( IOException e ) {
      TDLog.e( "ZIP 3 IO error " + e.getMessage() );
      return false;
    } finally {
      if ( bis != null ) try { bis.close(); } catch (IOException e ) { TDLog.v("ZIP IO " + e.getMessage() ); }
    }
    return true;
  }

  /** add a directory to the ZIP archive
   * @param zos       zip output stream
   * @param dir       directory
   * @param dirname   directory name
   */
  private boolean addDirectory( ZipOutputStream zos, File dir, String dirname )
  {
    if ( ! dir.exists() ) return true;
    boolean ret = true;
    // TDLog.v( "ZIP add dir " + dir.getPath() );
    File[] files = dir.listFiles();
    if ( files != null ) {
      for ( File file : files ) { // listFiles MAY NullPointerException
        // TDLog.v("ZIP dir file " + file.getPath() );
        if (file.isFile()) ret &= addOptionalEntry(zos, file, file.getPath() );
      }
    }
    return ret;
  }

  // /** used to compress shapefiles
  //  * @param zipdir    zip folder
  //  * @param zipname   zip-filename
  //  * @param subdir    files subdirectory
  //  * @param filenames file names
  //  * @return true if successful
  //  */
  // public boolean compressFiles( String zipdir, String zipname, String subdir, List< String > filenames )
  // {
  //   // here zipname is the full absolute zipfile path
  //   // TDLog.v( "ZIP-compress files to " + zipdir + " " + zipname );
  //   ZipOutputStream zos = null;
  //   boolean ret = true;
  //   try {
  //     zos = new ZipOutputStream( new BufferedOutputStream( TDFile.getMSoutput( zipdir, zipname, "application/octet-stream" ) ) );
  //     for ( String filename : filenames ) {
  //       // the file.getPath() is the full absolute file path
  //       // TDLog.v( "ZIP-compress add file " + file.getPath() );
  //       ret &= addEntry( zos, subdir, filename );
  //     }
  //     // for ( File file : files ) TDFile.deleteFile( file );
  //   } catch ( FileNotFoundException e ) {
  //     TDLog.e( "ZIP 4 file not found " + e.getMessage() );
  //   } catch ( IOException e ) {
  //     TDLog.e( "ZIP 4 IO error " + e.getMessage() );
  //     // FIXME
  //   } finally {
  //     if ( zos != null ) try { zos.close(); } catch ( IOException e ) { 
  //       ret = false;
  //       // TDLog.e("ZIP compress close error");
  //     }
  //   }
  //   return ret;
  // }

  /** compress a set of files from a subdirectory
   * @param os        output stream
   * @param subdir    subdirectory
   * @param filenames files to compress
   * @return true if successful
   */
  public boolean compressFiles( OutputStream os, String subdir, List< String > filenames )
  {
    // here zipname is the full absolute zipfile path
    // TDLog.v( "ZIP-compress files. subdir " + subdir );
    ZipOutputStream zos; //  = null;
    boolean ret = true;
    // try {
      zos = new ZipOutputStream( new BufferedOutputStream( os ) );
      for ( String filename : filenames ) {
        // the file.getPath() is the full absolute file path
        // TDLog.v( "ZIP-compress files: add file " + filename );
        ret &= addEntry( zos, subdir, filename );
      }
      // for ( File file : files ) TDFile.deleteFile( file );
    // } catch ( FileNotFoundException e ) {
    //   TDLog.e( "ZIP 5 file not found " + e.getMessage() );
    // } catch ( IOException e ) {
    //   TDLog.e( "ZIP 5 IO error " + e.getMessage() );
    //   FIXME
    // } finally {
      // if ( zos != null ) // always true
      try { zos.close(); } catch ( IOException e ) {
        ret = false;
        // TDLog.e("ZIP compress close error");
      }
    // }
    return ret;
  }

  /** @return whether an archive entry is a legacy embedded symbol bundle */
  static boolean isEmbeddedSymbolBundle( String name )
  {
    return "points.zip".equals( name ) || "lines.zip".equals( name ) || "areas.zip".equals( name );
  }

  /** archive the current survey - compress to the default zip file
   * @param app   application
   * @param uri   output URI (if null the default output zipfile is used)
   * @return true if successful
   */
  boolean archiveSurvey( TopoDroidApp app, Uri uri )
  {
    long sid = TDInstance.sid;
    String survey = TDInstance.survey;
    if (sid < 0 || survey == null) return false;
    File staged = null;
    try {
      File destination = uri == null ? new File(TDPath.getSurveyZipFile(survey))
          : "file".equals(uri.getScheme()) ? new File(uri.getPath()) : null;
      if (destination != null) TDPath.checkPath(destination.getPath());
      File directory = destination == null ? app.getNoBackupFilesDir() : destination.getParentFile();
      staged = File.createTempFile(".survey-archive-", ".tmp", directory);
      try (FileOutputStream file = new FileOutputStream(staged);
           ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(file))) {
        if (!writeSurveyArchive(app,sid,survey,zip)) return false;
        zip.finish();
        zip.flush();
        file.getFD().sync();
      }
      if (destination != null) {
        synchronized (Archiver.class) {
          if (uri == null && !TDSetting.mZipOverwrite) {
            int k = 0;
            do { destination = new File(TDPath.getSurveyZipFile(String.format(Locale.US,"%s.%d",survey,++k))); }
            while (destination.exists());
          }
          if (!staged.renameTo(destination)) throw new IOException("Cannot replace "+destination.getName());
        }
      } else {
        try (InputStream in = new FileInputStream(staged);
             OutputStream out = app.getContentResolver().openOutputStream(uri,"wt")) {
          if (out == null) throw new IOException("Cannot open ZIP destination");
          copyEntry(in,out);
        }
      }
      return true;
    } catch (IOException | RuntimeException e) {
      TDLog.e("ZIP export failed: "+e.getMessage());
      return false;
    } finally {
      if (staged!=null && staged.exists() && !staged.delete()) TDLog.e("Cannot remove temporary ZIP "+staged);
    }
  }

  boolean writeSurveyArchive(TopoDroidApp app,long sid,String survey,ZipOutputStream zos) throws IOException {
    DataHelper app_data = TopoDroidApp.mData;
    try (com.topodroid.store.ProjectRegistry.Connection project = app_data.db(sid)) {
      if (project.store == null) return false;
      app_data.prepareSketches(sid,survey,null);
      project.store.sketchSaves().flush();
      return project.store.read(db -> writeArchive(app,zos,app_data,sid,survey,db));
    }
  }

  private boolean writeArchive(TopoDroidApp app, ZipOutputStream zos, DataHelper app_data, long sid,
                               String survey, io.requery.android.database.sqlite.SQLiteDatabase db) {
    File sql = null;
    try {
      ShotIdMap shots = ShotIdMap.forArchive(db);
      zos.putNextEntry(new ZipEntry("manifest"));
      zos.write(TopoDroidApp.archiveManifest(survey).getBytes(java.nio.charset.StandardCharsets.UTF_8));
      zos.closeEntry();
      sql = File.createTempFile("archive-export-", ".sql", app.getNoBackupFilesDir());
      if (!app_data.dumpToFile(sql.getPath(),sid,shots)) throw new IOException("Cannot write survey.sql");
      zos.putNextEntry(new ZipEntry("survey.sql"));
      try (InputStream input = new FileInputStream(sql)) {
        copyEntry(input,zos);
      }
      zos.closeEntry();

      String section_choices = SectionReferenceRepository.exportArchive( app_data, sid );
      String stationMedia=StationMediaArchive.export(app_data,sid);
      if (stationMedia!=null) {
        zos.putNextEntry(new ZipEntry(StationMediaArchive.ENTRY));
        zos.write(stationMedia.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        zos.closeEntry();
      }
      if ( section_choices != null ) {
        zos.putNextEntry( new ZipEntry( SectionReferenceRepository.ARCHIVE_ENTRY ) );
        zos.write( section_choices.getBytes( java.nio.charset.StandardCharsets.UTF_8 ) );
        zos.closeEntry();
      }

      zos.putNextEntry(new ZipEntry(SketchManagementService.ARCHIVE_ENTRY));
      zos.write(SketchManagementService.exportArchive(app_data,sid).getBytes(java.nio.charset.StandardCharsets.UTF_8));
      zos.closeEntry();

      try (com.topodroid.store.ProjectRegistry.Connection project = app_data.db(sid)) {
        if (project.store == null) throw new IOException("Survey unavailable");
        String note = SurveyAssets.note(project.database);
        if (note != null) {
          zos.putNextEntry(new ZipEntry(survey+".txt"));
          zos.write(note.getBytes(java.nio.charset.StandardCharsets.UTF_8));
          zos.closeEntry();
        }
      }

/* FIXME_SKETCH_3D *
      List< Sketch3dInfo > sketches  = app_data.selectAllSketches( sid, TDStatus.NORMAL );
      for ( Sketch3dInfo skt : sketches ) {
        ret &= addEntry( zos, TDFile.getTopoDroidFile( TDPath.getSurveySketchOutFile( survey, skt.name ) ) );
      }
      sketches  = app_data.selectAllSketches( sid, TDStatus.DELETED );
      for ( Sketch3dInfo skt : sketches ) {
        ret &= addEntry( zos, TDFile.getTopoDroidFile( TDPath.getSurveySketchOutFile( survey, skt.name ) ) );
      }
/* END_SKETCH_3D */

      try (com.topodroid.store.ProjectRegistry.Connection project = app_data.db(sid)) {
        for (PlotInfo plot : app_data.selectAllPlots(sid)) {
          if (!ProjectDrawings.hasDrawing(project.store,plot.id)) continue;
          zos.putNextEntry(new ZipEntry(survey + "-" + plot.name + ".tdr"));
          ProjectDrawings.write(project.store,survey,plot,zos,true,shots);
          zos.closeEntry();
        }
      }

      try (com.topodroid.store.ProjectRegistry.Connection project = app_data.db(sid)) {
        for (java.util.Map.Entry<String,File> entry : SurveyAssets.archiveEntries(project.store).entrySet()) {
          zos.putNextEntry(new ZipEntry(entry.getKey()));
          try (InputStream in = new java.io.FileInputStream(entry.getValue())) {
            copyEntry(in,zos);
          }
          zos.closeEntry();
        }
      }

      return true;
    } catch (org.json.JSONException | IOException e) {
      TDLog.e("ZIP export failed: "+e.getMessage());
      return false;
    } finally {
      if (sql != null && !sql.delete()) TDLog.e("Cannot remove temporary survey SQL");
    }
  }

  private static long copyEntry(InputStream in, OutputStream out) throws IOException {
    byte[] buffer = new byte[16384];
    long size = 0;
    int count;
    while ((count = in.read(buffer)) != -1) {
      out.write(buffer,0,count);
      size += count;
    }
    return size;
  }

  private static int decompressEntry( InputStream zin, ZipEntry ze, ByteArrayOutputStream bout )
  {
    byte[] data = new byte[ 4096 ];
    int size = 0;
    try {
      int c;
      while ( ( c = zin.read( data ) ) != -1 ) {
        bout.write(data, 0, c);
        size += c;
      }
    } catch ( IOException e ) {
      TDLog.e("ZIP decompress entry to byte array: " + e.getMessage() );
      return ERR_IO;
    }
    return size;
  }

  /** check a  manifest file
   * @param manifest   content of manifest 
   * @return
   *  >=0 ok
   * -1 IO error
   * -2 TopoDroid version mismatch
   * -3 database version mismatch: manifest_DB_version < min_DB_version
   * -4 database version mismatch: manifest_DB_version > current DB_version
   * -5 survey name does not match filename
   * -6 survey already present
   * -7 no database
   * -8 number format error
   * -10 manifest format error
   * -11 manifest file not found
   * -12 ...
   * -13 unknown error
   */
  static private int checkManifestFile( String manifest, Manifest parsed )
  {
    String line;
    int version_code = 0;
    int ret = ERR_UNKNOWN;
    try {
      // FileReader fr = TDFile.getFileReader( filename );
      StringReader fr = new StringReader( manifest );
      BufferedReader br = new BufferedReader( fr );
      // first line is version
      line = br.readLine();
      if ( line == null ) return ERR_FORMAT;
      line = line.trim();
      ret = checkVersionLine( line );
      if ( ret < 0 ) {
        TDLog.e( "MANIFEST failed version line check" );
        return ret;
      }

      line = br.readLine();
      if ( line == null ) return ERR_FORMAT;
      line = line.trim();
      try {
        parsed.dbVersion = Integer.parseInt( line );
      } catch ( NumberFormatException e ) {
        TDLog.e( "MANIFEST DB version format error: " + line );
        return ERR_NUMBER;
      }
      
      if ( ! ( parsed.dbVersion >= TDVersion.DATABASE_VERSION_MIN ) ) {
        TDLog.e( "MANIFEST DB version mismatch: found " + parsed.dbVersion + " min " + TDVersion.DATABASE_VERSION_MIN );
        return ERR_DB_OLD;
      }
      if ( ! ( parsed.dbVersion <= TDVersion.DATABASE_VERSION ) ) {
        TDLog.e( "MANIFEST DB version mismatch: found " + parsed.dbVersion + " current " + TDVersion.DATABASE_VERSION );
        return ERR_DB_NEW;
      }

      line = br.readLine();
      if ( line == null || line.trim().length() == 0 ) return ERR_FORMAT;
      String surveyName = TDString.spacesToUnderscore(line.trim());
      if (!ArchiveEntryPolicy.isSafeName(surveyName) || surveyName.indexOf('/') >= 0) return ERR_FORMAT;
      parsed.survey = surveyName;
      // TDLog.v("MANIFEST read <" + parsed.survey + ">" );
      if ( TopoDroidApp.mData == null ) {
        TDLog.e( "MANIFEST app has no database");
        return ERR_NO_DB;
      }
      if ( TopoDroidApp.mData.hasSurveyName( parsed.survey ) ) {
        TDLog.e( "MANIFEST survey exists: <" + parsed.survey + ">" );
        return ERR_SURVEY;
      }
      // fr.close();
    } catch ( NumberFormatException e ) {
      TDLog.e( "MANIFEST error: " + e.getMessage() );
      return ERR_NUMBER;
    } catch ( FileNotFoundException e ) {
      TDLog.e( "MANIFEST file not found: " + e.getMessage() );
      return ERR_FILE;
    } catch ( IOException e ) {
      TDLog.e( "MANIFEST I/O error: " + e.getMessage() );
      return ERR_MF_IO;
    }
    return ret;
  }

  /** check the version line of a manifest file - called by checkManifestFile
   * @param version_line version line
   * @return
   *   -10 manifest format error
   *   -2  version is too old
   *   0   version is in acceptable range
   *   1   version is newer than this app
   */
  static private int checkVersionLine( String version_line )
  {
    int ret = 0;
    int version_code = 0;
    String[] vers = version_line.split(" ");
    for ( int k=1; k<vers.length; ++ k ) {
      if ( vers[k].length() > 0 ) {
        try {
          version_code = Integer.parseInt( vers[k] );
          break;
        } catch ( NumberFormatException e ) { 
          // this is OK
        }
      }
    }
    if ( version_code == 0 ) {
      String[] ver = vers[0].split("\\.");
      int major = 0;
      int minor = 0;
      int sub   = 0;
      char vch  = ' '; // char order: ' ' < A < B < ... < a < b < ... < '}' 
      if ( ver.length > 2 ) { // M.m.sv version code
        try {
          major = Integer.parseInt( ver[0] );
          minor = Integer.parseInt( ver[1] );
        } catch ( NumberFormatException e ) {
          TDLog.e( "parse error: major/minor " + ver[0] + " " + ver[1] );
          return ERR_FORMAT;
        }
        int k = 0;
        while ( k < ver[2].length() ) {
          char ch = ver[2].charAt(k);
          if ( ch < '0' || ch > '9' ) { vch = ch; break; }
          sub = 10 * sub + (int)(ch - '0');
          ++k;
        }
        // TDLog.v( "ZIP version " + major + " " + minor + " " + sub );
        if (    ( major <  TDVersion.MAJOR_MIN )
             || ( major == TDVersion.MAJOR_MIN && minor < TDVersion.MINOR_MIN )
             || ( major == TDVersion.MAJOR_MIN && minor == TDVersion.MINOR_MIN && sub < TDVersion.SUB_MIN ) 
          ) {
          TDLog.e( "survey archive version mismatch: " + version_line + " < " + TDVersion.MAJOR_MIN + "." + TDVersion.MINOR_MIN + "." + TDVersion.SUB_MIN );
          return ERR_TD_OLD;
        }
        version_code = major * 100000 + minor * 1000 + sub;
        if ( version_code > TDVersion.compatCode() ) {
          ret = 1; 
        } else if ( version_code == TDVersion.compatCode() && vch > ' ' ) {
          ret = 1;
        }

      } else { // version code
        try {
          version_code = Integer.parseInt( ver[0] );
          if ( version_code < TDVersion.CODE_MIN ) {
            TDLog.e( "survey archive version mismatch: " + version_line + " < " + TDVersion.CODE_MIN );
            return ERR_TD_OLD;
          }
        } catch ( NumberFormatException e ) {
          TDLog.e( "parse error: version code " + ver[0] + " " + e.getMessage() );
          return ERR_NUMBER;
        }
        if ( version_code > TDVersion.compatCode() ) ret = 1;
      }
    } else {
      if ( version_code > TDVersion.compatCode() ) ret = 1;
    }
    // TDLog.v("ZIP check version return " + ret );
    return ret;
  }

  public int unArchive( TopoDroidApp app, String filename, boolean force )
  {
    importDetail.remove();
    TDLog.v("ZIP 7 un-archive file " + filename );
    int manifest;
    Manifest parsed = new Manifest();
    try (ZipFile zip = new ZipFile(filename)) {
      ZipEntry entry = zip.getEntry("manifest");
      if (entry == null) return ERR_FILE;
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      try (InputStream in = zip.getInputStream(entry)) {
        if (decompressEntry(in,entry,bytes) <= 0) return ERR_FILE;
      }
      manifest = checkManifestFile(bytes.toString(),parsed);
      if (manifest < 0 && (!force || parsed.survey == null)) return manifest;
    } catch (ZipException e) {
      importDetail.set(app.getString(R.string.archive_incomplete));
      TDLog.e(e.getMessage());
      return ERR_IO;
    } catch (IOException e) { TDLog.e(e.getMessage()); return ERR_IO; }
    int result = importArchive(app,new File(filename),null);
    return result == ERR_OK && manifest > ERR_OK ? manifest : result;
  }

  private static String readSectionChoices( InputStream input ) throws IOException
  {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    byte[] buffer = new byte[4096];
    int count;
    boolean oversized = false;
    while ( ( count = input.read( buffer ) ) != -1 ) {
      if ( bytes.size() + count > 4 * 1024 * 1024 ) oversized = true;
      if ( ! oversized ) bytes.write( buffer, 0, count );
    }
    return oversized ? "invalid oversized section metadata" : new String( bytes.toByteArray(), java.nio.charset.StandardCharsets.UTF_8 );
  }

  private static void restoreSectionChoices( DataHelper data, long sid, String choices )
  {
    if ( ! SectionReferenceRepository.importArchive( data, sid, choices ) ) {
      TDLog.e( "Survey imported without section reference choices" );
      new android.os.Handler( android.os.Looper.getMainLooper() ).post(
        () -> TDToast.makeWarn( R.string.section_selection_import_warning ) );
    }
  }

  /** check if manifest file is OK
   * @param app   application
   * @param fis   zip archive input stream
   * @note called by MainWindow
   */
  static public int getOkManifest( TopoDroidApp app, InputStream fis )
  {
    importDetail.remove();
    int ok_manifest = ERR_UNKNOWN;
    ZipEntry ze;
    // mManifestPath = null;
    boolean missing = true; // missing manifest
    try {
      ZipInputStream zin = new ZipInputStream( fis );
      Set< String > entry_names = new HashSet<>();
      // int nr_entry = 0;
      while ( ( ze = zin.getNextEntry() ) != null ) {  // NOTE getNextEntry() throws ZipException if zip file entry name contains '..' or starts with '/'
        TDLog.v( "ZIP get OK manifest: zentry name <" + ze.getName() + ">" );
        if ( ! ArchiveEntryPolicy.isSafeName( ze.getName() ) || ! entry_names.add( ze.getName() ) ) {
          return ERR_FORMAT;
        }
        if ( ze.getName().toLowerCase( Locale.getDefault() ).equals( "manifest" ) ) {
          missing = false;
          // String pathname = TDPath.getManifestFile( );
          // TDLog.v( "OK manifest: pathname " + pathname + " entry \"" + ze.getName() + "\"");
          // FileOutputStream fout = TDFile.getFileOutputStream( pathname );
          ByteArrayOutputStream bout = new ByteArrayOutputStream();
          int size = decompressEntry( zin, ze, bout );
          // TDLog.v( "ZIP manifest: \"" + ze.getName() + "\" size " + size );
          if ( size > 0 ) {
            Manifest parsed = new Manifest();
            ok_manifest = checkManifestFile(bout.toString(),parsed);
            TDLog.v( "ZIP manifest [1]: \"" + ze.getName() + "\" size " + size + " ok " + ok_manifest + " survey " + parsed.survey );
          } else {
            TDLog.e( "ZIP manifest: \"" + ze.getName() + "\" size " + size );
          }
          // TDFile.deleteFile( pathname );
          if ( ok_manifest < 0 ) return ok_manifest;
          // TDLog.Log( TDLog.LOG_ZIP, "un-archive manifest " + ok_manifest );
          break;
        }
        zin.closeEntry();
      }
    } catch ( FileNotFoundException e ) {
      TDLog.e( "ZIP 11 file not found " + e.getMessage() );
      return ERR_FILE;
    } catch ( IOException e ) {
      TDLog.e( "ZIP 11 IO error " + e.getMessage() );
      return ERR_IO;
    }
    TDLog.v("ZIP 11 missing " + missing );
    if ( missing ) return ERR_MF_MISS;
    return ok_manifest;
  }

  public static int unArchive(TopoDroidApp app, InputStream fis)
  {
    return importArchive(app,null,fis);
  }

  // ZipInputStream treats EOF between entries as success. A document stream needs a
  // seekable private copy so ZipFile can check its central directory and end record.
  private static ZipFile openArchive(File archive,InputStream source) throws IOException
  {
    if (source != null) {
      try (OutputStream out = new BufferedOutputStream(new FileOutputStream(archive))) {
        copyEntry(source,out);
      }
    }
    return new ZipFile(archive);
  }

  private static synchronized int importArchive(TopoDroidApp app,File file,InputStream source)
  {
    importDetail.remove();
    int ok_manifest = 0;
    boolean sql_success = false;
    long loaded_survey_id = -1;
    String section_choices = null;
    String stationMedia = null;
    String sketch_order = null;
    String pathname;
    java.util.Map<String,File> drawings = new java.util.LinkedHashMap<>();
    java.util.Map<String,File> photos = new java.util.LinkedHashMap<>();
    java.util.Map<String,File> audios = new java.util.LinkedHashMap<>();
    java.util.Map<String,File> notes = new java.util.LinkedHashMap<>();
    File sqlFile = null;
    ZipEntry ze;
    DataHelper app_data = TopoDroidApp.mData;
    Manifest parsed = new Manifest();
    File surveyDirectory = null;
    boolean existingDirectory = true;
    java.util.List<String> directories = new java.util.ArrayList<>();

    try {
      // Only this synchronized importer uses this private directory. Clear leftovers from a killed process.
      File staging = app.getDir("archive_import",android.content.Context.MODE_PRIVATE);
      File[] leftovers = staging.listFiles();
      if (leftovers == null) throw new IOException("Cannot open ZIP staging directory");
      for (File old : leftovers) if (!old.delete()) throw new IOException("Cannot clear previous ZIP staging files");
      File archive = file == null ? File.createTempFile("archive-input-", ".zip", staging) : file;
      try (InputStream input = source;
           ZipFile directory = openArchive(archive,input);
           ZipInputStream zin = new ZipInputStream(new BufferedInputStream(new FileInputStream(archive)))) {
        Set< String > entry_names = new HashSet<>();
        // int nr_entry = 0;
        while ( ( ze = zin.getNextEntry() ) != null ) {  // NOTE getNextEntry() throws ZipException if zip file entry name contains '..' or starts with '/'
          TDLog.v( "ZIP 8 entry " + ze.getName() ); // entry names do not have directory but only filename with extension
          if ( ! ArchiveEntryPolicy.isSafeName( ze.getName() ) || ! entry_names.add( ze.getName() ) ) {
            ok_manifest = ERR_FORMAT;
            break;
          }
          // ++ nr_entry;
          if (ze.isDirectory()) {
            directories.add(ze.getName());
          } else if ("manifest".equalsIgnoreCase(ze.getName())) {
            if (parsed.survey != null) { ok_manifest = ERR_FORMAT; break; }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            if (decompressEntry(zin,ze,bytes)<=0) { ok_manifest = ERR_FORMAT; break; }
            int checked = checkManifestFile(bytes.toString(),parsed);
            if (checked < 0) { ok_manifest = checked; break; }
          } else {
            pathname = null;
            if (ze.getName().equals(SketchManagementService.ARCHIVE_ENTRY)) {
              sketch_order = readSectionChoices(zin);
            } else if (ze.getName().equals(StationMediaArchive.ENTRY)) {
              stationMedia=readSectionChoices(zin);
            } else if ( ze.getName().equals( SectionReferenceRepository.ARCHIVE_ENTRY ) ) {
              section_choices = readSectionChoices( zin );
            } else if ( ze.getName().equals( "survey.sql" ) ) {
              sqlFile = File.createTempFile("archive-survey-", ".sql", staging);
              pathname = sqlFile.getPath();
            } else if ( ze.getName().endsWith( TDPath.TDR ) ) {
              File staged = File.createTempFile("archive-sketch-", ".tmp", staging);
              drawings.put(ze.getName(),staged);
              pathname = staged.getPath();
            // } else if ( ze.getName().endsWith( TDPath.TDR3 ) ) {
            //   pathname = TDPath.getTdr3File( ze.getName() );
            } else if (!isEmbeddedSymbolBundle(ze.getName())) {
              String name = ze.getName();
              SurveyAssets.checkName(name);
              java.util.Map<String,File> entries = name.toLowerCase(Locale.ROOT).endsWith(".wav") ? audios : photos;
              if (entries.containsKey(name)) throw new IOException("Duplicate archive entry " + name);
              File staged = File.createTempFile("archive-media-", ".tmp", staging);
              entries.put(name,staged);
              pathname = staged.getPath();
            }
            if ( pathname != null ) {
              File output = new File(pathname);
              long size;
              try (FileOutputStream fout = new FileOutputStream(output)) {
                size = copyEntry(zin,fout);
              }
              // TDLog.Log( TDLog.LOG_ZIP, "Unzip file \"" + pathname + "\" size " + size );
              // TDLog.v( "Unzip file \"" + pathname + "\" size " + size );
              if (size == 0 && (output.equals(sqlFile) || drawings.containsValue(output))) {
                importDetail.set("Empty ZIP entry: "+ze.getName());
                ok_manifest = ERR_IO;
                zin.closeEntry();
                break;
              }
            }
          }
          // Finish even ignored entries. This checks the data CRC and fills in
          // sizes stored after compressed data before comparing with the directory.
          zin.closeEntry();
          ZipEntry expected = directory.getEntry(ze.getName());
          if (expected == null || !expected.getName().equals(ze.getName())
              || expected.getMethod() != ze.getMethod() || expected.getCrc() != ze.getCrc()
              || expected.getSize() != ze.getSize() || expected.getCompressedSize() != ze.getCompressedSize())
            throw new ZipException("Inconsistent ZIP entry " + ze.getName());
        }
        if (ok_manifest >= ERR_OK && entry_names.size() != directory.size())
          throw new ZipException("Incomplete ZIP entry list");
      } finally {
        // Recover space for installing the extracted media. Never remove a caller's file.
        if (file == null && !archive.delete()) TDLog.e("Cannot remove staged ZIP");
      }
      if (ok_manifest >= ERR_OK && parsed.survey == null) ok_manifest = ERR_MF_MISS;
      if (ok_manifest >= ERR_OK && sqlFile != null) {
        surveyDirectory = new File(TDPath.getSurveyDir(parsed.survey));
        existingDirectory = surveyDirectory.exists();
        TDPath.setSurveyPaths(parsed.survey);
        for (String dir : directories) TDFile.makeTopoDroidDir(TDPath.getDirFile(dir));
        String noteName = parsed.survey+".txt";
        if (photos.containsKey(noteName)) notes.put(noteName,photos.remove(noteName));
        final String choices = section_choices, order = sketch_order, mediaOwners=stationMedia;
        loaded_survey_id = app_data.loadFromFile(sqlFile.getPath(),parsed.dbVersion,(sid,project) -> {
          StationMediaArchive.restore(project,mediaOwners);
          Set<String> matched = new HashSet<>();
          for (PlotInfo plot : app_data.selectAllPlots(sid)) {
            String filename = parsed.survey + "-" + plot.name + ".tdr";
            File staged = drawings.get(filename);
            if (staged == null) continue;
            byte[] bytes;
            try {
              bytes = com.topodroid.store.SketchImport.readFile(staged);
              if (bytes == null || bytes.length == 0) throw new IOException("Missing drawing");
              com.topodroid.store.SketchImport.importPlot(project,plot.id,filename,bytes);
            } catch (IOException e) {
              String message = "Could not read drawing "+filename+" from the ZIP. Retry the import.";
              importDetail.set(message);
              throw new IOException(message,e);
            }
            matched.add(filename);
          }
          if (matched.size() != drawings.size()) throw new IOException("Archive contains a drawing without a matching plot");
          SurveyAssets.importFiles(project,photos,audios,notes.get(parsed.survey+".txt"));
          restoreSectionChoices(app_data,sid,choices);
          if (!SketchManagementService.importArchive(app_data,sid,order)) {
            TDLog.e("Survey imported without sketch ordering");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> TDToast.makeWarn(R.string.sketch_order_import_warning));
          }
        });
        sql_success = loaded_survey_id > 0;
      }
    } catch (ZipException e) {
      importDetail.set(app.getString(R.string.archive_incomplete));
      TDLog.e("ZIP import: " + e.getMessage());
      ok_manifest = ERR_IO;
    } catch ( FileNotFoundException e ) {
      TDLog.e( "ZIP 8 file not found " + e.getMessage() );
      ok_manifest = ERR_FILE;
    } catch ( IOException e ) {
      TDLog.e( "ZIP 8 IO error " + e.getMessage() );
      ok_manifest = ERR_IO;
    } finally {
      if (sqlFile != null) sqlFile.delete();
      for (java.util.Map<String,File> entries : java.util.Arrays.asList(drawings,photos,audios,notes))
        for (File staged : entries.values()) staged.delete();
      if (surveyDirectory != null) TDPath.setSurveyPaths( null );
    }
    if ( ok_manifest == ERR_OK && ! sql_success ) ok_manifest = ERR_SQL;
    if ( ok_manifest < 0 && ok_manifest != ERR_SURVEY ) {
      if ( loaded_survey_id > 0 ) app_data.doDeleteSurvey( loaded_survey_id );
      if (!existingDirectory) {
        File[] children = surveyDirectory.listFiles(File::isDirectory);
        if (children != null) for (File child : children) child.delete(); // Only empty import directories.
        surveyDirectory.delete();
      }
    }
    TDLog.v( "unarchive stream returns " + ok_manifest );
    if ( ok_manifest == ERR_OK ) {
      if ( sql_success  && DataHelper.hasResetColor() ) ok_manifest = ERR_OK_WITH_COLOR_RESET;
    } 
    return ok_manifest; // return neg (failure) non-neg (success)
  }

}
