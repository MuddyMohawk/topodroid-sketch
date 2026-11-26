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
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
// import java.util.zip.DataFormatException;
import java.util.zip.ZipOutputStream;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipEntry;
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

  private static int mManifestDbVersion = 0;
  private static String mManifestSurveyname = null;


  private String mZipname;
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

  private static boolean manifestSurveyAlreadyPresent( DataHelper app_data )
  {
    if ( app_data == null || mManifestSurveyname == null ) return false;
    if ( app_data.hasSurveyName( mManifestSurveyname ) ) {
      TDLog.e( "ZIP import survey already exists before SQL load: <" + mManifestSurveyname + ">" );
      return true;
    }
    return false;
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
    if ( TDInstance.sid < 0 ) return false;
    DataHelper app_data = TopoDroidApp.mData;
    // if ( app_data == null ) return false;
    
    // File temp = null;
    long sid = TDInstance.sid;
    String survey = TDInstance.survey;
    try (com.topodroid.store.ProjectRegistry.Connection project = app_data.db(sid)) {
      if (project.store == null) return false;
      app_data.prepareSketches(sid, survey, null);
      project.store.sketchSaves().flush();
      // Pin the source while numbering the SQL rows and writing references into drawings.
      project.database.beginTransactionDeferred();
      try {
        ShotIdMap shots = ShotIdMap.forArchive(project.database);
        return writeArchive(app, uri, app_data, sid, survey, shots);
      } finally { project.database.endTransaction(); }
    } catch (IOException | RuntimeException e) {
      TDLog.e("ZIP export failed: " + e.getMessage());
      return false;
    }
  }

  private boolean writeArchive(TopoDroidApp app, Uri uri, DataHelper app_data, long sid,
                               String survey, ShotIdMap shots) {
    boolean ret = true;
    ParcelFileDescriptor pfd = null;
    ZipOutputStream zos = null;
    try {
      String pathname;
      if ( uri == null ) {
        if ( TDSetting.mZipOverwrite ) {
          mZipname = TDPath.getSurveyZipFile( survey );
        } else {
          int k = 0;
          do {
            ++ k;
            mZipname = TDPath.getSurveyZipFile( String.format(Locale.US, "%s.%d", survey, k) );
          } while ( TDPath.existPath( mZipname ) );
        }
        TDPath.checkPath( mZipname );
        zos = new ZipOutputStream( new BufferedOutputStream( TDFile.getFileOutputStream( mZipname ) ) );
      } else {
        pfd = TDsafUri.docWriteFileDescriptor( uri );
        zos = new ZipOutputStream( new BufferedOutputStream( TDsafUri.docFileOutputStream( pfd ) ) );
      }

      pathname = TDPath.getManifestFile( ); // The first entry must be the manifest 
      app.writeManifestFile();
      TDLog.v("ZIP manifest file " + pathname );
      ret &= addEntry( zos, TDFile.getTopoDroidFile(pathname), pathname );
      TDLog.v("ZIP archive post-manifest returns " + ret );

      pathname = TDPath.getSqlFile( );
      ret &= app_data.dumpToFile( pathname, sid, shots );
      TDLog.v("ZIP sqlite file " + pathname );
      if ( ret ) ret &= addEntry( zos, TDFile.getTopoDroidFile(pathname), pathname );
      TDLog.v("ZIP archive post-sqlite returns " + ret );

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
        byte[] buffer = new byte[BUF_SIZE];
        for (java.util.Map.Entry<String,File> entry : SurveyAssets.archiveEntries(project.store).entrySet()) {
          zos.putNextEntry(new ZipEntry(entry.getKey()));
          try (InputStream in = new java.io.FileInputStream(entry.getValue())) {
            int count;
            while ((count = in.read(buffer)) != -1) zos.write(buffer,0,count);
          }
          zos.closeEntry();
        }
      }

      // ret = true;
    } catch ( org.json.JSONException e ) {
      TDLog.e( "ZIP section choices: " + e.getMessage() );
      ret = false;
    } catch ( FileNotFoundException e ) {
      TDLog.v("ZIP 6 file not found " + e.getMessage() );
      ret = false;
    } catch ( IOException | com.topodroid.store.StoreException e ) {
      TDLog.e("ZIP export failed: " + e.getMessage() );
      ret = false;
    } finally {
      if ( zos != null ) try { zos.close(); } catch ( IOException e ) { TDLog.e("ZIP 6 close error"); ret = false; }
      if ( pfd != null ) TDsafUri.closeFileDescriptor( pfd );
      TDFile.deleteFile( TDPath.getSqlFile() );
    }
    if ( ! ret && uri == null && mZipname != null ) TDFile.deleteFile( mZipname );
    TDLog.v("ZIP archive returns " + ret );
    return ret;
  }

  private static long copyEntry(InputStream in, FileOutputStream out) throws IOException {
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
  static private int checkManifestFile( TopoDroidApp app, String manifest )
  {
    mManifestDbVersion = 0;
    mManifestSurveyname = null;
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
        mManifestDbVersion = Integer.parseInt( line );
      } catch ( NumberFormatException e ) {
        TDLog.e( "MANIFEST DB version format error: " + line );
        return ERR_NUMBER;
      }
      
      if ( ! ( mManifestDbVersion >= TDVersion.DATABASE_VERSION_MIN ) ) {
        TDLog.e( "MANIFEST DB version mismatch: found " + mManifestDbVersion + " min " + TDVersion.DATABASE_VERSION_MIN );
        return ERR_DB_OLD;
      }
      if ( ! ( mManifestDbVersion <= TDVersion.DATABASE_VERSION ) ) {
        TDLog.e( "MANIFEST DB version mismatch: found " + mManifestDbVersion + " current " + TDVersion.DATABASE_VERSION );
        return ERR_DB_NEW;
      }

      line = br.readLine();
      if ( line == null || line.trim().length() == 0 ) return ERR_FORMAT;
      String surveyName = TDString.spacesToUnderscore(line.trim());
      if (!ArchiveEntryPolicy.isSafeName(surveyName) || surveyName.indexOf('/') >= 0) return ERR_FORMAT;
      mManifestSurveyname = surveyName;
      // TDLog.v("MANIFEST read <" + mManifestSurveyname + ">" );
      if ( TopoDroidApp.mData == null ) {
        TDLog.e( "MANIFEST app has no database");
        return ERR_NO_DB;
      }
      if ( TopoDroidApp.mData.hasSurveyName( mManifestSurveyname ) ) {
        TDLog.e( "MANIFEST survey exists: <" + mManifestSurveyname + ">" );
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
    TDLog.v("ZIP 7 un-archive file " + filename );
    int manifest;
    try (ZipFile zip = new ZipFile(filename)) {
      ZipEntry entry = zip.getEntry("manifest");
      if (entry == null) return ERR_FILE;
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      try (InputStream in = zip.getInputStream(entry)) {
        if (decompressEntry(in,entry,bytes) <= 0) return ERR_FILE;
      }
      manifest = checkManifestFile(app,bytes.toString());
      if (manifest < 0 && (!force || mManifestSurveyname == null)) return manifest;
    } catch (IOException e) { TDLog.e(e.getMessage()); return ERR_IO; }
    try (InputStream in = TDFile.getFileInputStream(filename)) {
      int result = unArchive(app,in);
      return result == ERR_OK && manifest > ERR_OK ? manifest : result;
    } catch (IOException e) { TDLog.e(e.getMessage()); return ERR_IO; }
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
            ok_manifest = checkManifestFile( app, bout.toString() );
            TDLog.v( "ZIP manifest [1]: \"" + ze.getName() + "\" size " + size + " ok " + ok_manifest + " survey " + mManifestSurveyname );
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

  /** un-archive from an input stream
   * @param app        TopoDroid application
   * @param fis        input stream
   *
   * When this method is called the manifest has been checked and is OK
   * This method sets the survey path by the passed survey-name at start, and resets it to null at the end
   */
  static public int unArchive( TopoDroidApp app, InputStream fis )
  {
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
    if (mManifestSurveyname == null) return ERR_FORMAT;
    if (manifestSurveyAlreadyPresent(app_data)) return ERR_SURVEY;
    File surveyDirectory = new File(TDPath.getSurveyDir(mManifestSurveyname));
    boolean existingDirectory = surveyDirectory.exists();
    TDPath.setSurveyPaths( mManifestSurveyname );

    try {
      // byte buffer[] = new byte[36768];
      // byte[] buffer = new byte[4096];

      // FileInputStream fis = TDFile.getFileInputStream( filename );
      
      ZipInputStream zin = new ZipInputStream( fis );
      Set< String > entry_names = new HashSet<>();
      // int nr_entry = 0;
      while ( ( ze = zin.getNextEntry() ) != null ) {  // NOTE getNextEntry() throws ZipException if zip file entry name contains '..' or starts with '/'
        TDLog.v( "ZIP 8 entry " + ze.getName() ); // entry names do not have directory but only filename with extension
        if ( ! ArchiveEntryPolicy.isSafeName( ze.getName() ) || ! entry_names.add( ze.getName() ) ) {
          ok_manifest = ERR_FORMAT;
          break;
        }
        // ++ nr_entry;
        if ( ze.isDirectory() ) {
          // TDLog.v( "ZIP 8 dir entry " + nr_entry + " \"" + ze.getName() + "\"");
          TDFile.makeTopoDroidDir( TDPath.getDirFile( ze.getName() ) );
        } else if ( ze.getName().equals( "manifest" ) ) {
          // TDLog.v( "ZIP 8 entry " + nr_entry + " \"manifest\": skipping ...");
          // skip
        } else {
          // TDLog.v( "ZIP 8 file entry " + nr_entry + " \"" + ze.getName() + "\"");
          pathname = null;
          if (ze.getName().equals(SketchManagementService.ARCHIVE_ENTRY)) {
            sketch_order = readSectionChoices(zin);
          } else if (ze.getName().equals(StationMediaArchive.ENTRY)) {
            stationMedia=readSectionChoices(zin);
          } else if ( ze.getName().equals( SectionReferenceRepository.ARCHIVE_ENTRY ) ) {
            section_choices = readSectionChoices( zin );
          } else if ( ze.getName().equals( "survey.sql" ) ) {
            if ( manifestSurveyAlreadyPresent( app_data ) ) {
              ok_manifest = ERR_SURVEY;
              zin.closeEntry();
              break;
            }
            sqlFile = File.createTempFile("archive-survey-", ".sql", app.getCacheDir());
            pathname = sqlFile.getPath();
          } else if ( ze.getName().endsWith( TDPath.TDR ) ) {
            File staged = File.createTempFile("archive-sketch-", ".tmp", app.getCacheDir());
            drawings.put(ze.getName(),staged);
            pathname = staged.getPath();
          // } else if ( ze.getName().endsWith( TDPath.TDR3 ) ) {
          //   pathname = TDPath.getTdr3File( ze.getName() );
          } else if (!isEmbeddedSymbolBundle(ze.getName())) {
            String name = ze.getName();
            SurveyAssets.checkName(name);
            java.util.Map<String,File> entries = name.equals(mManifestSurveyname+".txt") ? notes
                : name.toLowerCase(Locale.ROOT).endsWith(".wav") ? audios : photos;
            if (entries.containsKey(name)) throw new IOException("Duplicate archive entry " + name);
            File staged = File.createTempFile("archive-media-", ".tmp", app.getCacheDir());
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
              ok_manifest = ERR_IO;
              zin.closeEntry();
              break;
            }
          }
          zin.closeEntry();
        }
      }
      zin.close();
      if (ok_manifest >= ERR_OK && sqlFile != null) {
        final String choices = section_choices, order = sketch_order, mediaOwners=stationMedia;
        loaded_survey_id = app_data.loadFromFile(sqlFile.getPath(),mManifestDbVersion,(sid,project) -> {
          StationMediaArchive.restore(project,mediaOwners);
          Set<String> matched = new HashSet<>();
          for (PlotInfo plot : app_data.selectAllPlots(sid)) {
            String filename = mManifestSurveyname + "-" + plot.name + ".tdr";
            File staged = drawings.get(filename);
            if (staged == null) continue;
            com.topodroid.store.SketchImport.importPlot(project,plot.id,filename,
                com.topodroid.store.SketchImport.readFile(staged));
            matched.add(filename);
          }
          if (matched.size() != drawings.size()) throw new IOException("Archive contains a drawing without a matching plot");
          SurveyAssets.importFiles(project,photos,audios,notes.get(mManifestSurveyname+".txt"));
          restoreSectionChoices(app_data,sid,choices);
          if (!SketchManagementService.importArchive(app_data,sid,order)) {
            TDLog.e("Survey imported without sketch ordering");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> TDToast.makeWarn(R.string.sketch_order_import_warning));
          }
        });
        sql_success = loaded_survey_id > 0;
      }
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
      TDPath.setSurveyPaths( null );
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
