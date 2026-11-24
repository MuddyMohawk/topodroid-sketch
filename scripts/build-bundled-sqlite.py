"""Rebuild the vendored SQLite Android AAR with the app's Gradle wrapper."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import urllib.request
import zipfile


ROOT = Path(__file__).resolve().parents[1]
WORK = ROOT / "workbench" / "sqlite-build"
COMMIT = "fc24cc4284eaa77a391d48caaf47d15c37e7bbe3"
NDK = "28.0.13004108"
VERSION = "3.54.1"


def download(name, url, algorithm, digest):
    path = WORK / name
    if not path.exists():
        with urllib.request.urlopen(url, timeout=120) as src, path.open("wb") as dst:
            shutil.copyfileobj(src, dst)
    if hashlib.new(algorithm, path.read_bytes()).hexdigest() != digest:
        raise ValueError(f"Unexpected {algorithm} for {path}")
    return zipfile.ZipFile(path)


def configure_wal_binding(module):
    """Let an individual database request FULL on every connection created by its pool."""
    sources = module / "src/main/java/io/requery/android/database/sqlite"
    replacements = {
        "SQLiteDatabaseConfiguration.java": [
            ("    public boolean foreignKeyConstraintsEnabled;",
             "    public boolean foreignKeyConstraintsEnabled;\n\n"
             "    /** Use FULL synchronous mode on all WAL connections for this database. */\n"
             "    public boolean fullWalSync;"),
            ("        foreignKeyConstraintsEnabled = other.foreignKeyConstraintsEnabled;",
             "        foreignKeyConstraintsEnabled = other.foreignKeyConstraintsEnabled;\n"
             "        fullWalSync = other.fullWalSync;"),
        ],
        "SQLiteConnection.java": [
            ("setSyncMode(SQLiteGlobal.getWALSyncMode());",
             'setSyncMode(mConfiguration.fullWalSync ? "FULL" : SQLiteGlobal.getWALSyncMode());'),
        ],
    }
    for name, changes in replacements.items():
        path = sources / name
        source = path.read_text(encoding="utf-8")
        for old, new in changes:
            if source.count(old) != 1:
                raise ValueError(f"Unexpected upstream WAL configuration in {name}")
            source = source.replace(old, new)
        path.write_bytes(source.encode("utf-8"))


def main():
    WORK.mkdir(parents=True, exist_ok=True)
    module = WORK / "library"
    module.mkdir(exist_ok=True)
    with download("bindings.zip", f"https://codeload.github.com/requery/sqlite-android/zip/{COMMIT}",
                  "sha256", "f4f38cd6b9195e3c60ca4df9dee50aaa4f884dbbe5a2fb76c7abd599d6d8aa5c") as archive:
        prefix = f"sqlite-android-{COMMIT}/sqlite-android/"
        for member in archive.namelist():
            if member.startswith(prefix + "src/main/") or member == prefix + "proguard-rules.pro":
                if not member.endswith("/"):
                    target = module / member[len(prefix):]
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes(archive.read(member))
        license_text = archive.read(f"sqlite-android-{COMMIT}/LICENSE")
    configure_wal_binding(module)
    with download("sqlite.zip", "https://www.sqlite.org/2026/sqlite-amalgamation-3540100.zip",
                  "sha3_256", "92281c86e2957f9b9305890f9ac04204caa7b677cc868dc326d942689df28e30") as archive:
        for filename in ("sqlite3.c", "sqlite3.h"):
            (module / "src/main/jni/sqlite" / filename).write_bytes(
                archive.read(f"sqlite-amalgamation-3540100/{filename}"))

    # Use the app toolchain to package the upstream Java, JNI makefiles and consumer rules.
    (WORK / "settings.gradle").write_text("""
pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = 'bundled-sqlite'
include ':library'
""", encoding="utf-8")
    (WORK / "gradle.properties").write_text("android.useAndroidX=true\n", encoding="utf-8")
    (module / "build.gradle").write_text("""
plugins { id 'com.android.library' version '9.1.1' }
android {
    namespace 'io.requery.android.sqlite'
    compileSdk 36
    ndkVersion '%s'
    defaultConfig {
        minSdk 21
        consumerProguardFiles 'proguard-rules.pro'
        ndk { abiFilters 'armeabi-v7a', 'arm64-v8a', 'x86', 'x86_64' }
    }
    externalNativeBuild { ndkBuild { path file('src/main/jni/Android.mk') } }
    compileOptions {
        sourceCompatibility JavaVersion.VERSION_17
        targetCompatibility JavaVersion.VERSION_17
    }
}
dependencies {
    api 'androidx.core:core:1.15.0'
    api 'androidx.sqlite:sqlite:2.4.0'
}
""" % NDK, encoding="utf-8")
    wrapper = "gradlew.bat" if os.name == "nt" else "gradlew"
    subprocess.run([str(ROOT / wrapper), "-p", str(WORK), "-g", str(ROOT / ".gradle-test-home"),
                    "--console=plain", "--max-workers=4", ":library:assembleRelease"], cwd=WORK, check=True)
    dest = ROOT / "app" / "vendor"
    dest.mkdir(exist_ok=True)
    aar = dest / f"sqlite-android-{VERSION}.aar"
    shutil.copyfile(module / "build/outputs/aar/library-release.aar", aar)
    (dest / "sqlite-android-LICENSE.txt").write_bytes(license_text)
    print(f"{aar.name} SHA-256 {hashlib.sha256(aar.read_bytes()).hexdigest()}")


if __name__ == "__main__":
    main()
