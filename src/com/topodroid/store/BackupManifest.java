package com.topodroid.store;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;
import org.json.*;

/** Format 1. Parsed paths are constrained to their role before any file is opened. */
public final class BackupManifest {
  static final Pattern GENERATION = Pattern.compile("[0-9]{8}-[0-9]{6}-[0-9]+");
  static final Pattern UUID = Pattern.compile("[0-9a-f]{32}");
  private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
  private static final Pattern ASSET = Pattern.compile("assets/[0-9a-f]{32}\\.[a-z0-9]+");
  private static final int MAX_BYTES = 16 * 1024 * 1024;

  public final String projectId, name, replicaId, appVersion, utc, generation;
  public final int schema;
  public final long revision, localSequence, lamport;
  public final boolean photos, audio;
  public final BackupSummary summary;
  final Entry snapshot;
  final Map<String,Entry> assets;
  final Map<String,Entry> symbols;
  final Map<String,Integer> omitted;
  final Set<String> pending;
  final Set<String> unlinked;

  public boolean complete() { return pending.isEmpty() && unlinked.isEmpty(); }
  public int unlinkedCount() { return unlinked.size(); }
  public boolean full() { return photos && audio && complete(); }
  public int assetCount() { return assets.size(); }
  public String symbolFingerprint() {
    StringBuilder result=new StringBuilder();
    for (Map.Entry<String,Entry> symbol : symbols.entrySet())
      result.append(symbol.getKey()).append('=').append(symbol.getValue()==null?"-":symbol.getValue().digest);
    return result.toString();
  }
  public File reference(FileBackupTarget target,String folder,String id) throws IOException {
    Entry asset=assets.get(id);
    require(asset!=null,"Reference image missing");
    BackupEngine.checkFile(target,folder,asset,null);
    return new File(new File(target.location(),folder),asset.path);
  }
  public int omittedCount() { return omitted.size(); }
  public String manifestPath() { return "gen/" + generation + ".json"; }

  static String hex(byte[] bytes) {
    char[] out = new char[bytes.length * 2];
    String digits = "0123456789abcdef";
    for (int i=0; i<bytes.length; ++i) {
      out[2*i] = digits.charAt((bytes[i] & 255) >>> 4);
      out[2*i+1] = digits.charAt(bytes[i] & 15);
    }
    return new String(out);
  }

  static final class Entry {
    final String path, digest;
    final long size;

    Entry(String path, long size, String digest) throws IOException {
      require(size >= 0 && HASH.matcher(digest).matches(), "invalid length or checksum for " + path);
      this.path = path;
      this.size = size;
      this.digest = digest;
    }

    Entry(JSONObject o) throws IOException, JSONException {
      this(text(o,"file"), number(o,"size"), text(o,"sha256"));
    }

    JSONObject json() throws JSONException {
      return new JSONObject().put("file",path).put("size",size).put("sha256",digest);
    }

    static Entry measure(String path, InputStream in, OutputStream copy, long limit) throws IOException {
      MessageDigest md;
      try { md = MessageDigest.getInstance("SHA-256"); }
      catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
      byte[] buffer = new byte[65536];
      long n = 0;
      for (int count; (count = in.read(buffer)) != -1;) {
        if (count > limit - n) throw new IOException("Unexpected length: " + path);
        md.update(buffer,0,count);
        if (copy != null) copy.write(buffer,0,count);
        n += count;
      }
      return new Entry(path,n,hex(md.digest()));
    }

    static Entry local(String path, File file) throws IOException {
      try (InputStream in = new FileInputStream(file)) {
        return measure(path,in,null,file.length());
      }
    }

    void check(Entry other) throws IOException {
      if (other == null || size != other.size || !digest.equals(other.digest) || !path.equals(other.path))
        throw new IOException("Backup checksum mismatch: " + path);
    }
  }

  BackupManifest(BackupInventory data, String generation, String utc, String version, Entry snapshot,
                 Map<String,Entry> symbols) {
    this.generation = generation;
    this.utc = utc;
    this.appVersion = version;
    this.snapshot = snapshot;
    projectId = data.projectId;
    name = data.name;
    replicaId = data.replicaId;
    schema = data.schema;
    revision = data.revision;
    localSequence = data.localSequence;
    lamport = data.lamport;
    photos = data.photos;
    audio = data.audio;
    summary = data.summary;
    assets = data.assets;
    pending = data.pending;
    unlinked = data.unlinked;
    omitted = data.omitted;
    this.symbols = symbols;
  }

  static void require(boolean ok, String what) throws IOException {
    if (!ok) throw new IOException("Invalid backup: " + what);
  }

  private static String text(JSONObject o, String key) throws JSONException, IOException {
    Object v = o.get(key);
    require(v instanceof String && !((String)v).isEmpty(), key);
    return (String)v;
  }

  private static String uuid(String id) throws IOException {
    require(UUID.matcher(id).matches(), "UUID");
    return id;
  }

  private static long number(JSONObject o,String key) throws JSONException, IOException {
    Object v = o.get(key);
    require((v instanceof Integer || v instanceof Long) && ((Number)v).longValue() >= 0, key);
    return ((Number)v).longValue();
  }

  private static int count(JSONObject o,String key) throws JSONException, IOException {
    long n = number(o,key);
    require(n <= Integer.MAX_VALUE,key);
    return (int)n;
  }

  private static boolean flag(JSONObject o, String key) throws JSONException, IOException {
    Object v = o.get(key);
    require(v instanceof Boolean,key);
    return (Boolean)v;
  }

  private static List<String> strings(JSONArray array, boolean ids) throws JSONException, IOException {
    Set<String> result = new LinkedHashSet<>();
    for (int i=0; i<array.length(); ++i) {
      Object item = array.get(i);
      require(item instanceof String && !((String)item).isEmpty(),"invalid entry");
      String value = (String)item;
      require(result.add(ids ? uuid(value) : value),"duplicate entry");
    }
    return new ArrayList<>(result);
  }

  private BackupManifest(JSONObject root, String id) throws IOException, JSONException {
    require(number(root,"format")==1 && GENERATION.matcher(id).matches(),"format or generation");
    generation = id;
    projectId = uuid(text(root,"project_uuid"));
    name = text(root,"project_name");
    appVersion = text(root,"app_version");
    replicaId = uuid(text(root,"replica_uuid"));
    schema = count(root,"schema_version");
    require(schema > 0 && schema <= Migrations.VERSION, "unsupported schema " + schema);
    revision = number(root,"revision");
    localSequence = number(root,"local_seq");
    lamport = number(root,"lamport");
    utc = text(root,"created_utc");
    require(utc.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z") &&
        id.equals(utc.replace("-","").replace("T","-").replace(":","").replace("Z","")+"-"+revision),
        "timestamp or revision");
    JSONObject scope = root.getJSONObject("scope");
    photos = flag(scope,"photos");
    audio = flag(scope,"audio");
    JSONObject s = root.getJSONObject("summary");
    summary = new BackupSummary(count(s,"shots"),count(s,"traverse_legs"),count(s,"photos"),
        strings(s.getJSONArray("last_stations"),false),strings(s.getJSONArray("sketch_ids"),true),
        strings(s.getJSONArray("populated_sketch_ids"),true));
    require(count(s,"sketches")==summary.sketches.size(),"sketch count");
    snapshot = new Entry(root.getJSONObject("snapshot"));
    require(snapshot.path.equals("gen/"+id+".sqlite"),"snapshot path");
    pending = new LinkedHashSet<>(strings(root.getJSONArray("pending_assets"),true));
    unlinked = new LinkedHashSet<>(strings(root.getJSONArray("unlinked_media"),false));
    for (String item : unlinked) require(item.matches("(photo|audio|reference)/[0-9a-f]{32}"),"unlinked media");
    require(flag(root,"complete")==complete(),"completeness");
    omitted = new LinkedHashMap<>();
    JSONArray skip = root.getJSONArray("omitted_assets");
    for (int i=0; i<skip.length(); ++i) {
      JSONObject o = skip.getJSONObject(i);
      String key = uuid(text(o,"uuid"));
      int kind = count(o,"kind");
      require((kind==AssetStore.PHOTO && !photos || kind==AssetStore.AUDIO && !audio)
          && !pending.contains(key) && omitted.put(key,kind)==null, "unexpected exclusion");
    }
    assets = new LinkedHashMap<>();
    JSONArray files = root.getJSONArray("assets");
    for (int i=0; i<files.length(); ++i) {
      Entry asset = new Entry(files.getJSONObject(i));
      require(ASSET.matcher(asset.path).matches(),"asset path");
      String key = asset.path.substring(7,39);
      require(!pending.contains(key) && !omitted.containsKey(key) && assets.put(key,asset)==null,"asset coverage");
    }
    symbols = new LinkedHashMap<>();
    JSONArray defs = root.getJSONArray("symbols");
    for (int i=0; i<defs.length(); ++i) {
      JSONObject o = defs.getJSONObject(i);
      String kind = text(o,"kind"), key = kind+"/"+text(o,"name");
      require((kind.equals("point") || kind.equals("line") || kind.equals("area"))
          && !symbols.containsKey(key) && o.has("file"),"symbol");
      Entry entry = o.isNull("file") ? null : new Entry(o);
      if (entry!=null) require(entry.path.equals("symbols/"+kind+"/"+entry.digest),"symbol path");
      symbols.put(key,entry);
    }
  }

  static BackupManifest read(InputStream in, String id) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] b = new byte[8192];
    for (int n; (n=in.read(b))!=-1;) {
      require(n <= MAX_BYTES-out.size(),"manifest too large");
      out.write(b,0,n);
    }
    try {
      JSONTokener tokener = new JSONTokener(out.toString("UTF-8"));
      Object root = tokener.nextValue();
      require(root instanceof JSONObject && tokener.nextClean()==0,"manifest structure");
      return new BackupManifest((JSONObject)root,id);
    } catch (JSONException | IllegalArgumentException e) {
      throw new IOException("Invalid backup manifest " + id,e);
    }
  }

  byte[] encode() throws IOException {
    try {
      JSONObject s = new JSONObject().put("shots",summary.shots).put("traverse_legs",summary.traverseLegs)
          .put("photos",summary.photos).put("sketches",summary.sketches.size())
          .put("last_stations",new JSONArray(summary.lastStations))
          .put("sketch_ids",new JSONArray(summary.sketches))
          .put("populated_sketch_ids",new JSONArray(summary.populated));
      JSONArray files = new JSONArray(), skip = new JSONArray(), defs = new JSONArray();
      for (Entry e : assets.values()) files.put(e.json());
      for (String key : omitted.keySet())
        skip.put(new JSONObject().put("uuid",key).put("kind",omitted.get(key)));
      for (String key : symbols.keySet()) {
        Entry e = symbols.get(key);
        int sep = key.indexOf('/');
        JSONObject def = e==null ? new JSONObject().put("file",JSONObject.NULL) : e.json();
        defs.put(def.put("kind",key.substring(0,sep)).put("name",key.substring(sep+1)));
      }
      byte[] bytes = new JSONObject().put("format",1).put("project_uuid",projectId).put("project_name",name)
          .put("app_version",appVersion).put("schema_version",schema).put("replica_uuid",replicaId)
          .put("revision",revision).put("local_seq",localSequence).put("lamport",lamport)
          .put("created_utc",utc).put("complete",complete())
          .put("scope",new JSONObject().put("photos",photos).put("audio",audio))
          .put("summary",s).put("snapshot",snapshot.json()).put("assets",files)
          .put("omitted_assets",skip).put("pending_assets",new JSONArray(pending))
          .put("unlinked_media",new JSONArray(unlinked))
          .put("symbols",defs).toString().getBytes(StandardCharsets.UTF_8);
      require(bytes.length <= MAX_BYTES,"manifest too large");
      return bytes;
    } catch (JSONException e) { throw new IOException("Cannot encode backup manifest",e); }
  }
}
