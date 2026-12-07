#!/usr/bin/env python3
"""Static sanity checks for the project. This is NOT a compiler.

Catches the cheap mistakes that would otherwise only show up in a Gradle build, and the typical collisions
when several branches / chats are merged into one tree:

  * malformed XML; unbalanced ( [ { in Kotlin / Java / Gradle files (strings, chars, comments ignored)
  * imports of app.mobilemoe.chat.* that point at nothing
  * capitalised identifiers and @annotations that are neither imported, declared in the package, nor default-imported
  * the same top-level class/object declared in two files of one package (Redeclaration)
  * Compose icons that need material-icons-extended; imports that need a Gradle dependency that is missing
  * Manifest.permission.* used in code but not declared; network code without the INTERNET permission
  * resource references (R.x.y, @x/y) that do not exist; duplicate <string>/<color>/... names; broken vector pathData
  * duplicate manifest components; package line that does not match the folder
Exit status 1 when there is an error; warnings are things to look at.
"""
import os
import re
import sys
import xml.dom.minidom
import xml.etree.ElementTree as ET

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
errors, warnings = [], []


def err(m):
    errors.append(m)


def warn(m):
    warnings.append(m)


def files(*exts):
    for dp, dn, fn in os.walk(ROOT):
        dn[:] = sorted(d for d in dn if d not in ("build", ".gradle", "__pycache__", ".git"))
        for f in sorted(fn):
            if f.endswith(exts):
                yield os.path.join(dp, f)


def rel(p):
    return os.path.relpath(p, ROOT)


def read(p):
    with open(p, encoding="utf-8") as f:
        return f.read()


# ---------------------------------------------------------------- 1) XML
for p in files(".xml"):
    try:
        xml.dom.minidom.parse(p)
    except Exception as e:  # noqa
        err("XML %s: %s" % (rel(p), e))


# ---------------------------------------------------------------- 2) strip strings/comments + bracket balance
def strip(src, kotlin):
    out = []
    n = len(src)
    i = 0

    def blank(a, b):
        for ch in src[a:b]:
            out.append("\n" if ch == "\n" else " ")

    def str_end(i):
        i += 1
        while i < n:
            c = src[i]
            if c == "\\":
                i += 2
                continue
            if c == '"':
                return i + 1
            if kotlin and c == "$" and i + 1 < n and src[i + 1] == "{":
                i += 2
                depth = 1
                while i < n and depth:
                    d = src[i]
                    if d == '"':
                        i = str_end(i)
                        continue
                    if d == "'":
                        i = chr_end(i)
                        continue
                    if d == "{":
                        depth += 1
                    elif d == "}":
                        depth -= 1
                    i += 1
                continue
            i += 1
        return i

    def chr_end(i):
        i += 1
        if i < n and src[i] == "\\":
            i += 2
        else:
            i += 1
        while i < n and src[i] != "'":
            i += 1
        return i + 1

    while i < n:
        c = src[i]
        if src.startswith("//", i):
            j = src.find("\n", i)
            j = n if j < 0 else j
            blank(i, j)
            i = j
        elif src.startswith("/*", i):
            j = src.find("*/", i + 2)
            j = n if j < 0 else j + 2
            blank(i, j)
            i = j
        elif kotlin and src.startswith('"""', i):
            j = src.find('"""', i + 3)
            j = n if j < 0 else j + 3
            blank(i, j)
            i = j
        elif c == '"':
            j = str_end(i)
            blank(i, j)
            i = j
        elif c == "'":
            j = chr_end(i)
            blank(i, j)
            i = j
        else:
            out.append(c)
            i += 1
    return "".join(out)


def check_brackets(path, code):
    stack = []
    line = 1
    for c in code:
        if c == "\n":
            line += 1
        elif c in "([{":
            stack.append((c, line))
        elif c in ")]}":
            if not stack:
                err("BRACKETS %s:%d unmatched %s" % (rel(path), line, c))
                return
            o, ol = stack.pop()
            if "([{".index(o) != ")]}".index(c):
                err("BRACKETS %s:%d %s (opened line %d) closed by %s" % (rel(path), line, o, ol, c))
                return
    for o, ol in stack:
        err("BRACKETS %s:%d unclosed %s" % (rel(path), ol, o))


codes = {}
for p in files(".kt", ".kts", ".java"):
    src = read(p)
    code = strip(src, not p.endswith(".java"))
    codes[p] = (src, code)
    check_brackets(p, code)

# ---------------------------------------------------------------- 3) declarations, imports, unresolved names
DECL = re.compile(
    r"^((?:(?:public|private|internal|protected|data|sealed|enum|abstract|open|const|lateinit|inline|suspend|"
    r"operator|final|annotation|override|tailrec|external|infix)\s+)*)(class|interface|object|fun|val|var|typealias)\s+"
    r"(?:<[^>]*>\s+)?(?:[\w<>?,.]+\.)?(\w+)",
    re.M,
)
NESTED = re.compile(
    r"^[ \t]+(?:(?:public|private|internal|data|sealed|enum|abstract|open|final|inner)\s+)*(?:class|interface|object)\s+(\w+)",
    re.M,
)
PKG = re.compile(r"^package\s+([\w.]+)", re.M)
IMP = re.compile(r"^import\s+([\w.]+?)(\.\*)?(?:\s+as\s+(\w+))?\s*$", re.M)

pkg_of, known, nested_in_file = {}, {}, {}
decls = {}  # (pkg, name) -> [(path, kind, private)]
for p, (src, code) in codes.items():
    m = PKG.search(src)
    pkg = m.group(1) if m else ""
    pkg_of[p] = pkg
    names = known.setdefault(pkg, set())
    if p.endswith(".java"):
        for mm in re.finditer(r"^(?:public\s+)?(?:final\s+)?(?:abstract\s+)?(?:class|interface|enum)\s+(\w+)", code, re.M):
            names.add(mm.group(1))
            decls.setdefault((pkg, mm.group(1)), []).append((p, "class", False))
    elif not p.endswith(".kts"):
        for mm in DECL.finditer(code):
            mods, kind, name = mm.group(1), mm.group(2), mm.group(3)
            names.add(name)
            decls.setdefault((pkg, name), []).append((p, kind, "private" in mods.split()))
        nested_in_file[p] = set(mm.group(1) for mm in NESTED.finditer(code))

STDLIB = set("""String Int Long Boolean Float Double Unit Any Nothing List MutableList Map MutableMap Set MutableSet Pair
Triple Regex Result Throwable Exception IllegalStateException IllegalArgumentException RuntimeException
UnsupportedOperationException NumberFormatException Math Thread StringBuilder ArrayList HashMap HashSet LinkedHashMap
LinkedHashSet Array ByteArray IntArray LongArray CharArray BooleanArray DoubleArray FloatArray Comparable Iterable
Collection Char Byte Short CharSequence Process ProcessBuilder InterruptedException Runnable System Class Number Enum
MatchResult Sequence Iterator Object Character Charsets Error AssertionError ClosedFloatingPointRange IntRange
Runtime SecurityException Lazy""".split())
KOTLIN_ANNOTATIONS = set("""Suppress Deprecated OptIn Volatile Synchronized JvmStatic JvmField JvmOverloads JvmName
JvmSuppressWildcards Throws Override Target Retention SinceKotlin RequiresOptIn""".split())

for p, (src, code) in codes.items():
    if p.endswith((".java", ".kts")):
        continue
    pkg = pkg_of[p]
    explicit, wildcard = set(), []
    for name, star, alias in IMP.findall(src):
        if star:
            wildcard.append(name)
            if name.startswith("app.mobilemoe.chat") and name not in known:
                err("IMPORT %s: wildcard package %s does not exist" % (rel(p), name))
        else:
            explicit.add(alias or name.split(".")[-1])
            if name.startswith("app.mobilemoe.chat") and name != "app.mobilemoe.chat.R":
                parts = name.split(".")
                ipkg, iname = ".".join(parts[:-1]), parts[-1]
                if iname not in known.get(ipkg, set()):
                    err("IMPORT %s: %s not found in package %s" % (rel(p), iname, ipkg))

    body = "\n".join("" if re.match(r"\s*(import|package)\s", l) else l for l in code.split("\n"))
    declared_here = nested_in_file.get(p, set())

    def resolved(name):
        return (name in STDLIB or name in explicit or name in declared_here or name in known.get(pkg, set())
                or any(name in known.get(w, set()) for w in wildcard))

    seen = set()
    for lineno, l in enumerate(body.split("\n"), 1):
        for m in re.finditer(r"(?<![.\w@])([A-Z][A-Za-z0-9]*)\b", l):
            name = m.group(1)
            if len(name) == 1 or name.upper() == name or name in seen or resolved(name):
                continue
            seen.add(name)
            warn("UNRESOLVED %s:%d `%s` is not imported or declared in package %s" % (rel(p), lineno, name, pkg))
        for m in re.finditer(r"@(?:file:|get:|set:|field:|param:)?([A-Z]\w*)", l):
            name = m.group(1)
            if name in KOTLIN_ANNOTATIONS or ("@" + name) in seen or resolved(name):
                continue
            seen.add("@" + name)
            err("ANNOTATION %s:%d @%s is not imported" % (rel(p), lineno, name))

# ---------------------------------------------------------------- 4) the same name declared twice in one package
for (pkg, name), lst in sorted(decls.items()):
    visible = [(p, k) for p, k, private in lst if not private]
    paths = sorted(set(p for p, _ in visible))
    if len(paths) < 2:
        continue
    kinds = set(k for _, k in visible)
    if kinds & {"class", "interface", "object", "typealias"}:
        err("REDECLARATION %s.%s declared in: %s" % (pkg, name, ", ".join(rel(p) for p in paths)))
    else:
        warn("DUPLICATE %s.%s (%s) declared in: %s" % (pkg, name, "/".join(sorted(kinds)), ", ".join(rel(p) for p in paths)))

# ---------------------------------------------------------------- 5) package line vs folder
for p in codes:
    m = re.search(r"/src/(?:main|test|androidTest)/(?:java|kotlin)/(.+)/[^/]+$", p.replace("\\", "/"))
    if m and pkg_of[p] and pkg_of[p] != m.group(1).replace("/", "."):
        warn("PACKAGE %s declares %s but lives in %s" % (rel(p), pkg_of[p], m.group(1).replace("/", ".")))

# ---------------------------------------------------------------- 6) icons, gradle dependencies
CORE_ICONS = set("""AccountBox AccountCircle Add AddCircle ArrowBack ArrowDropDown ArrowForward Build Call Check CheckCircle
Clear Close Create DateRange Delete Done Edit Email ExitToApp Face Favorite FavoriteBorder Home Info KeyboardArrowDown
KeyboardArrowLeft KeyboardArrowRight KeyboardArrowUp List LocationOn Lock MailOutline Menu MoreVert Notifications
Person Phone Place PlayArrow Refresh Search Send Settings Share ShoppingCart Star ThumbUp Warning""".split())

gradle_path = os.path.join(ROOT, "app", "build.gradle.kts")
gradle = read(gradle_path) if os.path.exists(gradle_path) else ""
coords = re.findall(r'"([\w.\-]+:[\w.\-]+)(?::[^"]*)?"', gradle)
have_extended_icons = any(c.startswith("androidx.compose.material:material-icons-extended") for c in coords)

DEP_RULES = [
    (r"^coil3?\.", "io.coil-kt", "Coil"),
    (r"^okhttp3\.", "com.squareup.okhttp3", "OkHttp"),
    (r"^retrofit2\.", "com.squareup.retrofit2", "Retrofit"),
    (r"^androidx\.navigation\.", "androidx.navigation", "Navigation"),
    (r"^androidx\.room\.", "androidx.room", "Room"),
    (r"^androidx\.datastore\.", "androidx.datastore", "DataStore"),
    (r"^androidx\.work\.", "androidx.work", "WorkManager"),
    (r"^androidx\.camera\.", "androidx.camera", "CameraX"),
    (r"^androidx\.media3\.", "androidx.media3", "Media3"),
    (r"^androidx\.exifinterface\.", "androidx.exifinterface", "ExifInterface"),
    (r"^androidx\.webkit\.", "androidx.webkit", "AndroidX WebKit"),
    (r"^androidx\.documentfile\.", "androidx.documentfile", "DocumentFile"),
    (r"^androidx\.paging\.", "androidx.paging", "Paging"),
    (r"^kotlinx\.serialization\.", "org.jetbrains.kotlinx:kotlinx-serialization", "kotlinx.serialization"),
    (r"^com\.google\.gson\.", "com.google.code.gson", "Gson"),
    (r"^com\.squareup\.moshi\.", "com.squareup.moshi", "Moshi"),
    (r"^io\.ktor\.", "io.ktor", "Ktor"),
    (r"^org\.vosk\.", "com.alphacephei:vosk-android", "Vosk"),
    (r"^dagger\.|^javax\.inject\.|^androidx\.hilt\.", "com.google.dagger", "Hilt/Dagger"),
]
dep_reported = set()
for p, (src, code) in codes.items():
    if p.endswith(".kts"):
        continue
    for name, star, alias in IMP.findall(src):
        m = re.match(r"androidx\.compose\.material\.icons\.(?:automirrored\.)?(?:filled|outlined|rounded|sharp|twotone)\.(\w+)$", name)
        if m and m.group(1) not in CORE_ICONS and not have_extended_icons:
            warn("ICON %s: %s is not in material-icons-core; add androidx.compose.material:material-icons-extended "
                 "or draw it as a vector drawable" % (rel(p), name))
        for pattern, need, label in DEP_RULES:
            if re.match(pattern, name) and not any(c.startswith(need) for c in coords) and (need, p) not in dep_reported:
                dep_reported.add((need, p))
                err("DEPENDENCY %s imports %s but app/build.gradle.kts has no %s dependency (%s)" % (rel(p), name, label, need))
    for m in re.finditer(r"Icons\.Default\.(\w+)", code):
        if m.group(1) not in re.findall(r"^import androidx\.compose\.material\.icons\.filled\.(\w+)$", src, re.M):
            err("ICON %s: Icons.Default.%s without import" % (rel(p), m.group(1)))
    for m in re.finditer(r"Icons\.AutoMirrored\.Filled\.(\w+)", code):
        if m.group(1) not in re.findall(r"^import androidx\.compose\.material\.icons\.automirrored\.filled\.(\w+)$", src, re.M):
            err("ICON %s: Icons.AutoMirrored.Filled.%s without import" % (rel(p), m.group(1)))
    if "/ui/" in p.replace("\\", "/"):
        explicit_names = set(n.split(".")[-1] for n, s, a in IMP.findall(src) if not s)
        wild = [n for n, s, a in IMP.findall(src) if s]
        modifier_fns = ["fillMaxWidth", "fillMaxSize", "fillMaxHeight", "padding", "size", "width", "height", "widthIn",
                        "heightIn", "clickable", "background", "verticalScroll", "horizontalScroll", "clip"]
        for fn in modifier_fns:
            if re.search(r"\.%s\(" % fn, code) and fn not in explicit_names and not any(
                    w.startswith("androidx.compose.foundation") or w.startswith("androidx.compose.ui.draw") for w in wild):
                err("MODIFIER %s: .%s( used without import" % (rel(p), fn))

# ---------------------------------------------------------------- 7) manifest: permissions, components
man_path = os.path.join(ROOT, "app", "src", "main", "AndroidManifest.xml")
declared_perms, components = [], []
if os.path.exists(man_path):
    try:
        tree = ET.parse(man_path)
        ns = "{http://schemas.android.com/apk/res/android}"
        for el in tree.getroot().iter():
            if el.tag == "uses-permission":
                declared_perms.append(el.attrib.get(ns + "name", ""))
            if el.tag in ("activity", "service", "receiver", "provider", "activity-alias"):
                components.append((el.tag, el.attrib.get(ns + "name", "")))
    except Exception as e:  # noqa
        err("MANIFEST cannot be parsed: %s" % e)
    seen_c = set()
    for c in components:
        if c in seen_c:
            err("MANIFEST component declared twice: %s %s" % c)
        seen_c.add(c)
    seen_p = set()
    for pm in declared_perms:
        if pm in seen_p:
            warn("MANIFEST permission declared twice: %s" % pm)
        seen_p.add(pm)
    for tag, name in components:
        if name.startswith("."):
            path = os.path.join(ROOT, "app/src/main/java/app/mobilemoe/chat", name[1:].replace(".", "/") + ".kt")
            if not os.path.exists(path):
                err("MANIFEST %s %s has no source file" % (tag, name))
    used_perms = set()
    network = False
    for p, (src, code) in codes.items():
        if p.endswith(".kts"):
            continue
        for m in re.finditer(r"Manifest\.permission\.(\w+)", code):
            # PreflightAndroid only *asks* whether storage access exists (to explain failures); it never needs it
            if os.path.basename(p) == "PreflightAndroid.java" and m.group(1) == "READ_EXTERNAL_STORAGE":
                continue
            used_perms.add(m.group(1))
        if re.search(r"HttpURLConnection|HttpsURLConnection|openConnection\(|okhttp3\.|import java\.net\.URL\b|io\.ktor\.client", src + code):
            network = True
            net_file = rel(p)
    for perm in sorted(used_perms):
        if "android.permission." + perm not in declared_perms:
            warn("PERMISSION Manifest.permission.%s is used in code but not declared in the manifest" % perm)
    if network and "android.permission.INTERNET" not in declared_perms:
        warn("PERMISSION network code found (e.g. %s) but the manifest has no android.permission.INTERNET" % net_file)

# ---------------------------------------------------------------- 8) resources
res_root = os.path.join(ROOT, "app", "src", "main", "res")
RES_TYPES = ["drawable", "mipmap", "string", "color", "style", "dimen", "xml", "raw", "layout", "array", "bool",
             "integer", "plurals", "font", "anim", "menu", "attr"]
inventory = {t: set() for t in RES_TYPES}
value_tags = {"string": "string", "color": "color", "style": "style", "dimen": "dimen", "integer": "integer", "bool": "bool",
              "plurals": "plurals", "string-array": "array", "integer-array": "array", "array": "array", "attr": "attr"}
value_defs = {}  # (folder, type, name) -> [files]
vector_files = []
if os.path.isdir(res_root):
    for folder in sorted(os.listdir(res_root)):
        fdir = os.path.join(res_root, folder)
        if not os.path.isdir(fdir):
            continue
        base = folder.split("-")[0]
        for f in sorted(os.listdir(fdir)):
            full = os.path.join(fdir, f)
            if base == "values" and f.endswith(".xml"):
                try:
                    for child in ET.parse(full).getroot():
                        t = value_tags.get(child.tag)
                        name = child.attrib.get("name")
                        if t and name:
                            inventory[t].add(name)
                            value_defs.setdefault((folder, t, name), []).append(full)
                except Exception as e:  # noqa
                    err("RES %s cannot be parsed: %s" % (rel(full), e))
            elif base in inventory:
                inventory[base].add(f.split(".")[0])
                if base == "drawable" and f.endswith(".xml"):
                    vector_files.append(full)
for (folder, t, name), lst in sorted(value_defs.items()):
    if len(lst) > 1:
        err("RES duplicate <%s name=\"%s\"> in %s: %s" % (t, name, folder, ", ".join(rel(x) for x in lst)))

REF = re.compile(r"@(drawable|mipmap|string|color|style|dimen|xml|raw|layout|array|bool|integer|plurals|font|anim|menu)/([\w.]+)")
ref_sources = [man_path] + list(files(".xml"))
for p in ref_sources:
    if not os.path.exists(p):
        continue
    for m in REF.finditer(read(p)):
        t, name = m.group(1), m.group(2)
        if name not in inventory[t]:
            err("RES %s references @%s/%s which does not exist" % (rel(p), t, name))
for p, (src, code) in codes.items():
    for m in re.finditer(r"\bR\.(drawable|mipmap|string|color|style|dimen|xml|raw|layout|array|bool|integer|plurals|font|anim|menu)\.(\w+)", code):
        t, name = m.group(1), m.group(2)
        if name not in inventory[t] and name.replace("_", ".") not in inventory[t] and name not in set(x.replace(".", "_") for x in inventory[t]):
            err("RES %s uses R.%s.%s which does not exist" % (rel(p), t, name))

PATH_ARGS = {"M": 2, "L": 2, "H": 1, "V": 1, "C": 6, "S": 4, "Q": 4, "T": 2, "A": 7, "Z": 0}
NUM = r"-?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?"


def validate_path(d):
    rest = re.sub(r"[MmLlHhVvCcSsQqTtAaZz]|" + NUM + r"|[\s,]", "", d)
    if rest:
        return "unexpected characters %r" % rest
    tokens = re.findall(r"[MmLlHhVvCcSsQqTtAaZz]|" + NUM, d)
    if not tokens or tokens[0] not in ("M", "m"):
        return "must start with M"
    i, cmd = 0, None
    while i < len(tokens):
        t = tokens[i]
        if t.isalpha():
            cmd = t
            i += 1
            n = PATH_ARGS[cmd.upper()]
            if n == 0:
                continue
        else:
            if cmd is None or PATH_ARGS[cmd.upper()] == 0:
                return "stray number %s" % t
            n = PATH_ARGS[cmd.upper()]
        if i + n > len(tokens) or any(tokens[i + k].isalpha() for k in range(n)):
            return "command %s needs %d numbers" % (cmd, n)
        i += n
    return None


for p in vector_files:
    text = read(p)
    for m in re.finditer(r'android:pathData="([^"]*)"', text):
        problem = validate_path(m.group(1))
        if problem:
            err("VECTOR %s: pathData %s... %s" % (rel(p), m.group(1)[:40], problem))

for w in warnings:
    print("warn:", w)
for e in errors:
    print("ERROR:", e)
print("%d error(s), %d warning(s)" % (len(errors), len(warnings)))
sys.exit(1 if errors else 0)
