#!/usr/bin/env python3
import hashlib, json, os, re, shutil, struct, subprocess, sys, zipfile, argparse
from pathlib import Path

ap = argparse.ArgumentParser()
ap.add_argument('--code', type=int, required=True)
ap.add_argument('--vn', required=True)
ap.add_argument('--out', required=True)
ap.add_argument('--tag', required=True)
args = ap.parse_args()

R = Path("/Users/suiyuan/Documents/deepseek-harness/default-workspace/ios18-audit/r118")
E16 = R / "evidence-r118d2fix0816"
E21 = R / "evidence-r118d2fix0821"
E23 = R / "evidence-r118d2fix0823"
E24 = Path(os.environ.get("R118_E24", str(R / "evidence-r118.1.1")))
REPO = Path(os.environ.get("R118_REPO", str(R / "evidence-r118.1" / "source")))
SDK = Path("/Users/suiyuan/Library/Android/sdk")
BT = SDK / "build-tools/36.0.0"
JAR = SDK / "platforms/android-36/android.jar"
if not JAR.is_file():
    JAR = sorted((SDK / "platforms").glob("android-*/android.jar"))[-1]
KEY = Path("/Users/suiyuan/Documents/deepseek-harness/default-workspace/ios18-audit/round72/switcher/r90-network-xr555/r108/keystore/preview-test.jks")
BASE = E21 / "F18droid-R118D2-FIX0821-1270-tb-rpc.apk"
KERNEL = REPO / "build/android/ikernel"
MANIFEST = REPO / "build/kernel-android/kernel-build-config.json"
PKG = "org.f18droid.panel.preview"
OLD_CODE, CODE = 1270, args.code
OLD_VN, NEW_VN = "0.3.0-fix0821-r1", args.vn
CERT = "f1fea0f5c805ebe27a3e6c9d4a3cf649a0707fd15e1b05cd2142ee2389fe5b8f"
OUT = Path(args.out)
WORK = E24 / "build" / ("apk-" + args.tag) / "work"
EXTRACTED_MANIFEST_NAME = "AndroidManifest.xml"
PANEL_BUILT = E16 / "build/panel-1257/libidroidpanel.so"

def run(cmd, cwd=None, env=None, log=None, inp=None):
    p = subprocess.run([str(c) for c in cmd], cwd=cwd, env=env, text=True, input=inp,
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if log:
        os.makedirs(os.path.dirname(log), exist_ok=True)
        open(log, "w", encoding="utf-8").write("$ " + " ".join(str(c) for c in cmd) + "\n" + (p.stdout or ""))
    if p.returncode != 0:
        raise RuntimeError(f"{cmd[:2]} rc={p.returncode}\n{(p.stdout or '')[-4000:]}")
    return p.stdout or ""

def sha(b): return hashlib.sha256(b).hexdigest()
def shaf(p): return sha(Path(p).read_bytes())

def manifest_version(payload, old, new):
    data = bytearray(payload)
    assert struct.unpack_from("<HHI", data) == (3, 8, len(data))
    mapped = ()
    hits = []
    offset = 8
    while offset < len(data):
        kind, header, size = struct.unpack_from("<HHI", data, offset)
        assert 8 <= header <= size <= len(data) - offset
        if kind == 0x0180:
            mapped = struct.unpack_from("<" + "I" * ((size - header) // 4), data, offset + header)
        if kind == 0x0102:
            ext = offset + header
            start, width, count = struct.unpack_from("<HHH", data, ext + 8)
            assert width >= 20 and ext + start + width * count <= offset + size
            for i in range(count):
                attr = ext + start + width * i
                name = struct.unpack_from("<I", data, attr + 4)[0]
                if name < len(mapped) and mapped[name] == 0x0101021B:
                    assert struct.unpack_from("<IHBBI", data, attr + 8) == (0xFFFFFFFF, 8, 0, 0x10, old)
                    hits.append(attr + 16)
        offset += size
    assert offset == len(data) and len(hits) == 1
    struct.pack_into("<I", data, hits[0], new)
    return data

def manifest_version_name(axml: bytes, old_name: str, new_name: str) -> bytearray:
    data = bytearray(axml)
    sp_off = None
    off = 8
    while off < len(data):
        ctype, hsize, csize = struct.unpack_from("<HHI", data, off)
        if ctype == 0x0001:
            sp_off = off
            break
        off += csize
    assert sp_off is not None
    string_count, style_count, flags, strings_start, styles_start = struct.unpack_from("<IIIII", data, sp_off + 8)
    assert flags == 0
    sp_hsize = struct.unpack_from("<H", data, sp_off + 2)[0]
    offsets = [struct.unpack_from("<I", data, sp_off + sp_hsize + 4 * i)[0] for i in range(string_count)]
    base = sp_off + strings_start
    def read_str(idx):
        pos = base + offsets[idx]
        u16len = struct.unpack_from("<H", data, pos)[0]
        raw = bytes(data[pos + 2:pos + 2 + u16len * 2])
        assert data[pos + 2 + u16len * 2:pos + 4 + u16len * 2] == b"\x00\x00"
        return raw.decode("utf-16-le"), u16len, pos
    matches = [i for i in range(string_count) if read_str(i)[0] == old_name]
    assert len(matches) == 1, matches
    target_idx = matches[0]
    text, old_u16len, pos = read_str(target_idx)
    next_off = offsets[target_idx + 1] if target_idx + 1 < string_count else None
    if next_off is not None:
        slot_end = base + next_off
    else:
        csize_sp = struct.unpack_from("<I", data, sp_off + 4)[0]
        slot_end = sp_off + csize_sp
    slot_bytes = slot_end - pos
    new_raw = new_name.encode("utf-16-le")
    assert 2 + len(new_raw) + 2 <= slot_bytes
    data[pos:slot_end] = b"\x00" * slot_bytes
    struct.pack_into("<H", data, pos, len(new_raw) // 2)
    data[pos + 2:pos + 2 + len(new_raw)] = new_raw
    assert read_str(target_idx)[0] == new_name
    return data

if WORK.exists():
    shutil.rmtree(WORK)
(WORK / "gen").mkdir(parents=True)
(WORK / "logs").mkdir()

kernel_sha = shaf(KERNEL)
print("new kernel sha:", kernel_sha)
base_sha = shaf(BASE)
assert base_sha == "64f503561ab06f6943b71cdfc60671bd5bf23cfbfc4fddc9d5f644f2787be09a", base_sha
print("base 1268 apk sha256:", base_sha)
key_sha_before = shaf(KEY)

# 0. extract base manifest to make R.java with matching manifest parameters
with zipfile.ZipFile(BASE) as zf:
    base_manifest = zf.read(EXTRACTED_MANIFEST_NAME)
    base_dex = zf.read("classes.dex")
    base_kernel = zf.read("lib/arm64-v8a/libikernel.so")
    base_gpuhost = zf.read("lib/arm64-v8a/libgpuhost.so")
    base_panel = zf.read("lib/arm64-v8a/libidroidpanel.so")
    base_fwprep = zf.read("lib/arm64-v8a/libfwprep.so")
assert sha(base_kernel) == "17ce51a3c7c9873cee1c853a4b2b829fec34f7b5800423a6704bdcf01bc73c84", sha(base_kernel)  # 1270 packed kernel

# 0b. strip the rebuilt gpu-host (display_out.hpp P2 stamps) into libgpuhost.so, as build-apk.sh does
gpu_bytes = base_gpuhost
assert gpu_bytes[:4] == b"\x7fELF"  # 1262's libgpuhost.so is kept byte-identical (gpu/host unchanged in R4)
# 0c. the rebuilt panel library: packed as built (scripts/build-apk.sh does not strip it)
panel_bytes = PANEL_BUILT.read_bytes()
assert panel_bytes[:4] == b"\x7fELF"
assert panel_bytes == base_panel, "panel library must stay byte-identical to 1270"

# 1. ikernel rebuilt this round (kernel/iokit.cpp fb-client open + boot generation line). The
# production trust anchor is the new kernel binary; its whitelist class was generated by
# scripts/generate-approved-build-hashes.py in the clean tree at manifest source_commit b62f230cb.
import json as _json
_man = _json.loads(MANIFEST.read_text(encoding="utf-8"))
assert _man["kernel_sha256"] == kernel_sha and _man["installed_kernel_sha256"] == kernel_sha, _man
assert _man["kernel_size"] == KERNEL.stat().st_size, _man
_cfg_path = REPO / "kernel/swap-build-config.cmake"
assert sha(_cfg_path.read_bytes()) == _man["config_sha256"], "kernel build config changed"
_head = subprocess.run(["git", "-C", str(REPO), "rev-parse", "HEAD"], capture_output=True, text=True, check=True).stdout.strip()
assert _man["source_commit"] == _head, (_man["source_commit"], _head)
assert _man.get("source_tree_clean") is True
_status = subprocess.run(["git", "-C", str(REPO), "status", "--porcelain"], capture_output=True, text=True, check=True).stdout.strip()
assert not _status, "tree dirty: " + _status
gen_abh = WORK / "gen/dev/idroid/panel/ApprovedBuildHashes.java"
gen_abh.parent.mkdir(parents=True, exist_ok=True)
run(["python3", "scripts/generate-approved-build-hashes.py", "--kernel", "build/android/ikernel",
     "--manifest", "build/kernel-android/kernel-build-config.json", "--output", gen_abh], cwd=str(REPO),
    log=str(WORK / "logs/generate-whitelist.log"))
(WORK / "logs/generate-whitelist-note.txt").write_text(
    "REGENERATED for R2 HEAD: %s\nkernel_sha256=%s manifest source_commit=%s config_sha256=%s\n"
    % (_head, kernel_sha, _man["source_commit"], _man["config_sha256"]), encoding="utf-8")
gen = gen_abh.read_text()
m = re.search(r'PRODUCTION_KERNEL_SHA256\s*=\s*\n?\s*"([0-9a-f]{64})";', gen)
assert m and m.group(1) == kernel_sha, "generated whitelist mismatch"

# 2. R.java via aapt2 link on the repo resources with the r118c manifest substitution
res_src = WORK / "res-src"
shutil.copytree(REPO / "app/res", res_src)
def subst(src, dst):
    text = Path(src).read_text(encoding="utf-8")
    text = (text.replace("${APPLICATION_ID}", PKG)
                .replace("${APP_NAME}", "F18droid")
                .replace("${APP_ICON}", "@mipmap/ic_launcher_anime"))
    Path(dst).parent.mkdir(parents=True, exist_ok=True)
    Path(dst).write_text(text, encoding="utf-8")
manifest = WORK / "AndroidManifest.xml"
subst(REPO / "app/AndroidManifest.xml", manifest)
for rel in ("xml/shortcuts.xml", "xml/shortcuts_classic.xml"):
    subst(REPO / "app/res" / rel, res_src / rel)
run([BT / "aapt2", "compile", "--dir", res_src, "-o", WORK / "res.zip"], log=str(WORK / "logs/aapt2-compile.log"))
run([BT / "aapt2", "link", "--debug-mode", "-o", WORK / "rjava-base.apk", "-I", JAR,
     "--manifest", manifest, "--java", WORK / "gen", "--rename-manifest-package", PKG,
     "--version-code", str(CODE), "--version-name", NEW_VN, WORK / "res.zip"],
    log=str(WORK / "logs/aapt2-link.log"))

rb_badging = run([BT / "aapt", "dump", "badging", WORK / "rjava-base.apk"])
assert f"package: name='{PKG}' versionCode='{CODE}'" in rb_badging, rb_badging.splitlines()[:1]
assert f"versionName='{NEW_VN}'" in rb_badging, rb_badging.splitlines()[:1]

# 3. compile all Java (app/src + experimental/host/java + generated R + generated ABH; not the tracked fail-closed ABH)
tracked_abh = (REPO / "experimental/host/java/dev/idroid/panel/ApprovedBuildHashes.java").resolve()
sources = []
for root in (REPO / "app/src", REPO / "experimental/host/java", WORK / "gen"):
    for dp, _, files in os.walk(root):
        for name in files:
            if name.endswith(".java"):
                p = Path(dp, name).resolve()
                if p != tracked_abh and "dev/idroid/panel/ApprovedBuildHashes.java" not in str(p):
                    sources.append(str(p))
sources.append(str(gen_abh.resolve()))
classes = WORK / "classes"; classes.mkdir()
run(["javac", "--release", "8", "-Xlint:-options", "-nowarn", "-cp", JAR, "-d", classes] + sorted(set(sources)),
    cwd=str(REPO), log=str(WORK / "logs/javac.log"))
class_files = sorted(str(p) for p in classes.rglob("*.class"))
dexdir = WORK / "dex"; dexdir.mkdir()
run([BT / "d8", "--lib", JAR, "--min-api", "26", "--output", dexdir] + class_files,
    log=str(WORK / "logs/d8.log"))
dex_path = dexdir / "classes.dex"
dex_bytes = dex_path.read_bytes()
assert kernel_sha.encode() in dex_bytes, "kernel sha not in dex"
assert b"production_kernel_invalid" in dex_bytes
assert b"TEST_PATTERN: the GPU host failed" in dex_bytes
assert b"panel link: " in dex_bytes and b"panel: shown " in dex_bytes
assert b"panel: freshness uptime=" in dex_bytes

# 4. assemble: copy base entries, swap manifest / classes.dex / libikernel.so
unsigned = WORK / "unsigned.apk"
with zipfile.ZipFile(WORK / "rjava-base.apk") as rz:
    rjava_entries = {n: rz.read(n) for n in rz.namelist() if not n.endswith("/")}
with zipfile.ZipFile(BASE) as before, zipfile.ZipFile(unsigned, "x") as after:
    names = before.namelist()
    assert "classes.dex" in names and "lib/arm64-v8a/libikernel.so" in names
    written = set()
    for entry in before.infolist():
        if entry.filename.startswith("META-INF/") and re.search(r"\.(SF|RSA|DSA|EC|MF)$", entry.filename, re.I):
            continue
        data = before.read(entry)
        if entry.filename in rjava_entries:
            # R118.1.1 P0: every compiled resource (resources.arsc, res/** incl. shortcuts XML
            # with the Preview targetPackage, strings, icons) must come from this build's
            # aapt2 link, not from the r118c base APK.
            data = rjava_entries[entry.filename]
        elif entry.filename == "classes.dex":
            data = dex_bytes
        elif entry.filename == "lib/arm64-v8a/libgpuhost.so":
            data = gpu_bytes
        elif entry.filename == "lib/arm64-v8a/libidroidpanel.so":
            data = panel_bytes
        elif entry.filename == "lib/arm64-v8a/libikernel.so":
            data = KERNEL.read_bytes()
        elif entry.filename == "lib/arm64-v8a/libfwprep.so":
            data = base_fwprep
        written.add(entry.filename)
        after.writestr(entry, data)
    for n, d in rjava_entries.items():
        if n not in written:
            after.writestr(n, d)
            written.add(n)

aligned = WORK / "aligned.apk"
run([BT / "zipalign", "-P", "16", "-f", "4", unsigned, aligned], log=str(WORK / "logs/zipalign.log"))
pw = run(["security", "find-generic-password", "-s", "f18droid-preview-test", "-w"]).strip()
env = dict(os.environ); env["FIX0815_SIGN"] = pw
run([BT / "apksigner", "sign", "--ks", KEY, "--ks-key-alias", "preview-test",
     "--ks-pass", "env:FIX0815_SIGN", "--key-pass", "env:FIX0815_SIGN", "--out", OUT, aligned], env=env,
    log=str(WORK / "logs/sign.log"))
idsig = Path(str(OUT) + ".idsig")
if idsig.exists():
    idsig.replace(WORK / idsig.name)
certs = run([BT / "apksigner", "verify", "--verbose", "--print-certs", OUT], log=str(WORK / "logs/apksigner-verify.log"))
assert f"certificate SHA-256 digest: {CERT}" in certs or f"Signer #1 certificate SHA-256 digest: {CERT}" in certs, certs[:600]
align_out = run([BT / "zipalign", "-c", "-P", "16", "4", OUT])
badging = run([BT / "aapt", "dump", "badging", OUT])
assert f"package: name='{PKG}' versionCode='{CODE}'" in badging, badging.splitlines()[:2]
short_xml = run([BT / "aapt2", "dump", "xmltree", "--file", "res/xml/shortcuts.xml", OUT])
short_xml2 = run([BT / "aapt2", "dump", "xmltree", "--file", "res/xml/shortcuts_classic.xml", OUT])
assert f'targetPackage(0x01010021)="{PKG}"' in short_xml and f'targetPackage(0x01010021)="{PKG}"' in short_xml2, short_xml
vn_found = re.search(r"versionName='([^']*)'", badging).group(1)
assert vn_found == NEW_VN, vn_found
(WORK / "apksigner-verify-1274.txt").write_text(certs)
(WORK / "aapt-badging-1274.txt").write_text(badging)
(WORK / "classes-dex-1279.sha256").write_text(sha(dex_bytes) + "  classes.dex\n")

with zipfile.ZipFile(BASE) as before, zipfile.ZipFile(OUT) as after:
    b = {n for n in before.namelist() if not n.startswith("META-INF/")}
    a = {n for n in after.namelist() if not n.startswith("META-INF/")}
    extra_added = a - b
    assert not extra_added, extra_added
    assert not (b - a), (b ^ a)
    changed = sorted(n for n in b if before.read(n) != after.read(n))
    need = {"AndroidManifest.xml", "classes.dex", "lib/arm64-v8a/libikernel.so"}
    assert need <= set(changed), changed
    for rn, rd in rjava_entries.items():
        assert after.read(rn) == rd, rn
    assert "assets/daemons/idroid-cbprobe.dylib" not in after.namelist()
    assert after.read("lib/arm64-v8a/libgpuhost.so") == gpu_bytes
    assert after.read("lib/arm64-v8a/libikernel.so") == KERNEL.read_bytes()
    assert after.read("lib/arm64-v8a/libfwprep.so") == before.read("lib/arm64-v8a/libfwprep.so")
    assert after.read("lib/arm64-v8a/libidroidpanel.so") == before.read("lib/arm64-v8a/libidroidpanel.so") == panel_bytes
    libs = {n: sha(after.read(n)) for n in sorted(b) if n.startswith("lib/") and n.endswith(".so")}
    entry_list = "".join(f"{sha(after.read(n))}  {n}\n" for n in sorted(b) if not n.endswith("/"))
    (WORK / "entry-sha256-1274.txt").write_text(entry_list)
    assert after.read("classes.dex") == dex_bytes

assert shaf(KEY) == key_sha_before, "keystore modified!"
apk_sha = shaf(OUT)
audit = {
    "base_apk": str(BASE), "base_sha256": base_sha,
    "output_apk": str(OUT), "output_sha256": apk_sha, "output_size": OUT.stat().st_size,
    "package_name": PKG, "versionCode": CODE, "versionName": vn_found,
    "certificate_sha256_expected": CERT,
    "v1_verified": "Verified using v1 scheme (JAR signing): true" in certs,
    "v2_verified": "Verified using v2 scheme (APK Signature Scheme v2): true" in certs,
    "v3_verified": "Verified using v3 scheme (APK Signature Scheme v3): true" in certs,
    "zipalign_check": "OK (exit 0, -P 16 4)",
    "changed_entries_vs_1268": changed,
    "classes_dex_sha256_1268": sha(base_dex), "classes_dex_sha256_1269": sha(dex_bytes),
    "libidroidpanel_sha256_1270": sha(panel_bytes), "libidroidpanel_identical_to_1268": True,
    "dex_contains_kernel_sha": kernel_sha, "dex_contains_test_pattern_marker": True,
    "dex_contains_freshness_marker": b"panel: freshness uptime=" in dex_bytes,
    "libikernel_sha256_1271": kernel_sha, "libikernel_identical_to_1268": False,
    "libfwprep_sha256_1270": sha(base_fwprep),
    "libfwprep_identical_to_1268": True,
    "libfwprep_note": "fwprep Go source unchanged since R1/R2; android binary byte-identical to 1262/1263 (sha 5a668681dbc5f2ab26d19b7f0a4ec39a8c2a821400c99770a93f5ac674d8b370)",
    "libgpuhost_sha256_1270": sha(gpu_bytes), "libgpuhost_identical_to_1268": True,
    
    "panel_lib_built_sha256": shaf(PANEL_BUILT),
    "panel_build_log": "not rebuilt in 1269; reused 1257 build (display.c/video.c unchanged)",
    "source_commit": _head, "kernel_manifest_source_commit": _man["source_commit"], 
    "host_tests_log": "see E23/logs",
    "native_libs_1269": libs,
    "keystore_sha256": key_sha_before, "keystore_unchanged": True,
    "kernel_manifest_sha256": shaf(MANIFEST),
    "badging_package_line": badging.splitlines()[0],
}
(E24 / ("raw/apk-%d-audit.json" % CODE)).write_text(json.dumps(audit, indent=2))
print(json.dumps(audit, indent=2))
