#!/usr/bin/env python3
"""Compile-risk checks for the MobileMoE project. No Kotlin compiler / Android SDK needed (stdlib only).

This is NOT a compiler. It looks for mistakes that a human reviewer tends to miss and that
tools/verify_static.py does not cover, for the toolchain pinned in the Gradle files
(Kotlin 2.0.21, Compose BOM 2024.10.01, Material3 1.3.x, AGP 8.7.3, targetSdk 34):

  LEX  Kotlin block comments NEST ("files/*.json" inside a comment swallows the rest of the file);
       "$name" followed by a CJK letter becomes one identifier ("$EXE_NAME的文件" does not compile)
  IMP  imports without a matching dependency; icons outside material-icons-core;
       `by remember/collectAs...` without the getValue/setValue imports; missing imports of common helpers
  ARG  named arguments that do not exist (Compose components, project data classes)
  SCP  Modifier.weight()/align() outside a Row/Column/Box scope
  OPT  experimental Material3/Foundation APIs without @OptIn
  FLO  `return` in a non-inline lambda, `break`/`continue` inside a lambda, labels that match nothing
  NUL  dereferencing a mutable nullable property (smart cast is impossible)
  NUM  `Long == 0` (Int literal), `Float = 0.5` (Double literal)
  AND  Android 14 rules: foreground-service type + permission, android:exported, PendingIntent mutability,
       registerReceiver flags, POST_NOTIFICATIONS

Heuristics, so a hit is "look here", not proof; a clean run is not proof of a clean build either.

Usage:
  python3 tools/verify_compile_risks.py              # exit code 1 if there is any ERROR
  python3 tools/verify_compile_risks.py --selftest   # every check must fire on a known-bad sample
"""
import argparse
import glob
import os
import re
import sys
import tempfile
import unicodedata
import xml.etree.ElementTree as ET

# ---------------------------------------------------------------------------------------------- lexer


def _id_start(ch):
    return ch == '_' or unicodedata.category(ch) in ('Lu', 'Ll', 'Lt', 'Lm', 'Lo', 'Nl')


def _id_part(ch):
    return _id_start(ch) or unicodedata.category(ch) == 'Nd'


class Lexed:
    """src; code = comments and string/char literals blanked; code_s = comments blanked, strings -> 'S'."""

    def __init__(self, src):
        self.src = src
        self.errors = []          # (line, msg)
        self.nested = []          # (line, text)   '/*' inside a block comment
        self.templates = []       # (line, name)   "$name" templates
        self.strings = []         # (start, end)
        n = len(src)
        out = list(src)
        line_of = [0] * (n + 1)
        ln = 1
        for i, ch in enumerate(src):
            line_of[i] = ln
            if ch == '\n':
                ln += 1
        line_of[n] = ln
        self.line_of = line_of

        def blank(a, b):
            for k in range(a, b):
                if out[k] != '\n':
                    out[k] = ' '

        def scan_char(i):
            j = i + 1
            if j < n and src[j] == '\\':
                j += 2
                while j < n and src[j] not in "'\n":
                    j += 1
            else:
                j += 1
            if j < n and src[j] == "'":
                return j + 1
            self.errors.append((line_of[i], 'bad char literal'))
            return i + 1

        def scan_template(i):
            depth = 1
            while i < n:
                ch = src[i]
                if ch == '{':
                    depth += 1
                elif ch == '}':
                    depth -= 1
                    if depth == 0:
                        return i + 1
                elif ch == '"':
                    raw = src.startswith('"""', i)
                    a = i
                    i = scan_string(i + (3 if raw else 1), raw)
                    self.strings.append((a, i))
                    blank(a, i)
                    continue
                elif ch == "'":
                    j = scan_char(i)
                    blank(i, j)
                    i = j
                    continue
                i += 1
            self.errors.append((line_of[n], 'unterminated ${ } in string'))
            return n

        def scan_string(i, raw):
            while i < n:
                ch = src[i]
                if raw:
                    if src.startswith('"""', i):
                        j = i + 3
                        while j < n and src[j] == '"':
                            j += 1
                        return j
                else:
                    if ch == '\\':
                        i += 2
                        continue
                    if ch == '"':
                        return i + 1
                    if ch == '\n':
                        self.errors.append((line_of[i], 'newline inside string literal'))
                        return i
                if ch == '$' and i + 1 < n:
                    nx = src[i + 1]
                    if nx == '{':
                        i = scan_template(i + 2)
                        continue
                    if _id_start(nx):
                        j = i + 1
                        while j < n and _id_part(src[j]):
                            j += 1
                        self.templates.append((line_of[i], src[i + 1:j]))
                        i = j
                        continue
                i += 1
            self.errors.append((line_of[min(i, n)], 'unterminated string literal'))
            return n

        i = 0
        while i < n:
            ch = src[i]
            if src.startswith('//', i):
                j = src.find('\n', i)
                j = n if j < 0 else j
                blank(i, j)
                i = j
            elif src.startswith('/*', i):
                depth, j, start = 1, i + 2, i
                while j < n and depth > 0:
                    if src.startswith('/*', j):
                        depth += 1
                        self.nested.append((line_of[j], src[j:j + 40].split('\n')[0]))
                        j += 2
                    elif src.startswith('*/', j):
                        depth -= 1
                        j += 2
                    else:
                        j += 1
                if depth > 0:
                    self.errors.append((line_of[start], 'unclosed block comment (Kotlin block comments nest)'))
                blank(start, j)
                i = j
            elif ch == '"':
                raw = src.startswith('"""', i)
                a = i
                i = scan_string(i + (3 if raw else 1), raw)
                self.strings.append((a, i))
                blank(a, i)
            elif ch == "'":
                j = scan_char(i)
                blank(i, j)
                i = j
            else:
                i += 1
        self.code = ''.join(out)
        s = list(self.code)
        for a, b in self.strings:
            for k in range(a, b):
                if src[k] != '\n':
                    s[k] = 'S'
        self.code_s = ''.join(s)

    def line(self, pos):
        return self.line_of[min(pos, len(self.line_of) - 1)]


def balanced(code, i, o='(', c=')'):
    """i is just after the opening bracket; returns the index just after the matching closing one."""
    d = 1
    while i < len(code) and d:
        d += (code[i] == o) - (code[i] == c)
        i += 1
    return i


def split_args(s):
    out, d, cur = [], 0, ''
    for ch in s:
        if ch in '([{':
            d += 1
        if ch in ')]}':
            d -= 1
        if ch == ',' and d == 0:
            out.append(cur)
            cur = ''
        else:
            cur += ch
    if cur.strip():
        out.append(cur)
    return out


NAMED = re.compile(r'\s*(\w+)\s*=(?!=)')

# ---------------------------------------------------------------------------------------------- tables

# material-icons-core (the only icon set on the classpath: material3 pulls it in, -extended is NOT a dependency)
CORE_ICONS = set('''AccountBox AccountCircle Add AddCircle ArrowBack ArrowDropDown ArrowForward Build Call Check CheckCircle Clear
Close Create DateRange Delete Done Edit Email ExitToApp Face Favorite FavoriteBorder Home Info KeyboardArrowDown
KeyboardArrowLeft KeyboardArrowRight KeyboardArrowUp List LocationOn Lock MailOutline Menu MoreVert Notifications Person
Phone Place PlayArrow Refresh Search Send Settings Share ShoppingCart Star ThumbUp Warning'''.split())
CORE_AUTOMIRRORED = set('ArrowBack ArrowForward ExitToApp KeyboardArrowLeft KeyboardArrowRight List Send ThumbUp'.split())

# import prefix -> (artifact substring that must appear in the Gradle dependencies, severity)
OPTIONAL_ARTIFACTS = [
    ('androidx.compose.ui.tooling.preview.', 'ui-tooling-preview', 'ERROR'),
    ('androidx.compose.ui.tooling.', 'ui-tooling', 'ERROR'),
    ('androidx.appcompat.', 'androidx.appcompat:appcompat', 'ERROR'),
    ('com.google.android.material.', 'com.google.android.material:material', 'ERROR'),
    ('androidx.navigation.', 'navigation-compose', 'ERROR'),
    ('androidx.lifecycle.viewmodel.compose.', 'lifecycle-viewmodel-compose', 'WARN'),
    ('androidx.work.', 'androidx.work:', 'ERROR'),
    ('androidx.room.', 'androidx.room:', 'ERROR'),
    ('androidx.datastore.', 'androidx.datastore:', 'ERROR'),
    ('kotlinx.serialization.', 'kotlinx-serialization', 'ERROR'),
    ('okhttp3.', 'okhttp', 'ERROR'),
    ('coil.', 'io.coil-kt', 'ERROR'),
    ('coil3.', 'io.coil-kt', 'ERROR'),
]
M2_PREFIX = 'androidx.compose.material.'          # Material 2; only .icons. and .ripple. come with material3

# functions that need an explicit import (identifier -> import); matched as plain calls
NEEDS = {
    'remember': 'androidx.compose.runtime.remember', 'mutableStateOf': 'androidx.compose.runtime.mutableStateOf',
    'rememberCoroutineScope': 'androidx.compose.runtime.rememberCoroutineScope',
    'LaunchedEffect': 'androidx.compose.runtime.LaunchedEffect', 'DisposableEffect': 'androidx.compose.runtime.DisposableEffect',
    'SideEffect': 'androidx.compose.runtime.SideEffect', 'derivedStateOf': 'androidx.compose.runtime.derivedStateOf',
    'key': 'androidx.compose.runtime.key', 'rememberSaveable': 'androidx.compose.runtime.saveable.rememberSaveable',
    'mutableStateListOf': 'androidx.compose.runtime.mutableStateListOf', 'snapshotFlow': 'androidx.compose.runtime.snapshotFlow',
    'rememberScrollState': 'androidx.compose.foundation.rememberScrollState',
    'rememberLazyListState': 'androidx.compose.foundation.lazy.rememberLazyListState',
    'items': 'androidx.compose.foundation.lazy.items', 'itemsIndexed': 'androidx.compose.foundation.lazy.itemsIndexed',
    'isSystemInDarkTheme': 'androidx.compose.foundation.isSystemInDarkTheme',
    'buildAnnotatedString': 'androidx.compose.ui.text.buildAnnotatedString', 'withStyle': 'androidx.compose.ui.text.withStyle',
    'delay': 'kotlinx.coroutines.delay', 'withContext': 'kotlinx.coroutines.withContext',
    'withTimeoutOrNull': 'kotlinx.coroutines.withTimeoutOrNull',
    'currentCoroutineContext': 'kotlinx.coroutines.currentCoroutineContext',
    'thread': 'kotlin.concurrent.thread',
}
# extension functions: always called as `receiver.name(...)`
NEEDS_DOT = {
    'collectAsState': 'androidx.compose.runtime.collectAsState',
    'collectAsStateWithLifecycle': 'androidx.lifecycle.compose.collectAsStateWithLifecycle',
    'roundToInt': 'kotlin.math.roundToInt', 'ensureActive': 'kotlinx.coroutines.ensureActive',
    'toArgb': 'androidx.compose.ui.graphics.toArgb',
}
# Modifier extension functions (only checked inside a Modifier chain, so members like out.size() do not match)
MODIFIER_EXT = {
    'clickable': 'androidx.compose.foundation.clickable', 'background': 'androidx.compose.foundation.background',
    'border': 'androidx.compose.foundation.border', 'horizontalScroll': 'androidx.compose.foundation.horizontalScroll',
    'verticalScroll': 'androidx.compose.foundation.verticalScroll', 'combinedClickable': 'androidx.compose.foundation.combinedClickable',
    'padding': 'androidx.compose.foundation.layout.padding', 'fillMaxSize': 'androidx.compose.foundation.layout.fillMaxSize',
    'fillMaxWidth': 'androidx.compose.foundation.layout.fillMaxWidth', 'fillMaxHeight': 'androidx.compose.foundation.layout.fillMaxHeight',
    'size': 'androidx.compose.foundation.layout.size', 'width': 'androidx.compose.foundation.layout.width',
    'height': 'androidx.compose.foundation.layout.height', 'heightIn': 'androidx.compose.foundation.layout.heightIn',
    'widthIn': 'androidx.compose.foundation.layout.widthIn', 'sizeIn': 'androidx.compose.foundation.layout.sizeIn',
    'offset': 'androidx.compose.foundation.layout.offset', 'imePadding': 'androidx.compose.foundation.layout.imePadding',
    'navigationBarsPadding': 'androidx.compose.foundation.layout.navigationBarsPadding',
    'statusBarsPadding': 'androidx.compose.foundation.layout.statusBarsPadding',
    'systemBarsPadding': 'androidx.compose.foundation.layout.systemBarsPadding',
    'wrapContentSize': 'androidx.compose.foundation.layout.wrapContentSize', 'aspectRatio': 'androidx.compose.foundation.layout.aspectRatio',
    'clip': 'androidx.compose.ui.draw.clip', 'alpha': 'androidx.compose.ui.draw.alpha', 'shadow': 'androidx.compose.ui.draw.shadow',
    'graphicsLayer': 'androidx.compose.ui.graphics.graphicsLayer', 'pointerInput': 'androidx.compose.ui.input.pointer.pointerInput',
    'semantics': 'androidx.compose.ui.semantics.semantics', 'testTag': 'androidx.compose.ui.platform.testTag',
    'animateContentSize': 'androidx.compose.animation.animateContentSize',
}
DELEGATE_RHS = re.compile(r'remember|mutableStateOf|mutableIntStateOf|mutableFloatStateOf|collectAsState|derivedStateOf|produceState|AsState')

# allowed named arguments of the Compose/Material3 calls the project uses (Compose 1.7.5 / Material3 1.3.1)
_TEXT = 'text modifier color fontSize fontStyle fontWeight fontFamily letterSpacing textDecoration textAlign lineHeight overflow softWrap maxLines minLines onTextLayout style inlineContent'
SIG = {k: v.split() for k, v in {
    'Text': _TEXT,
    'Icon': 'imageVector painter bitmap contentDescription modifier tint',
    'IconButton': 'onClick modifier enabled colors interactionSource content',
    'FilledIconButton': 'onClick modifier enabled shape colors interactionSource content',
    'Button': 'onClick modifier enabled shape colors elevation border contentPadding interactionSource content',
    'OutlinedButton': 'onClick modifier enabled shape colors elevation border contentPadding interactionSource content',
    'TextButton': 'onClick modifier enabled shape colors elevation border contentPadding interactionSource content',
    'OutlinedTextField': 'value onValueChange modifier enabled readOnly textStyle label placeholder leadingIcon trailingIcon prefix suffix supportingText isError visualTransformation keyboardOptions keyboardActions singleLine maxLines minLines interactionSource shape colors',
    'Switch': 'checked onCheckedChange modifier thumbContent enabled colors interactionSource',
    'Slider': 'value onValueChange modifier enabled valueRange onValueChangeFinished colors steps interactionSource thumb track',
    'RadioButton': 'selected onClick modifier enabled colors interactionSource',
    'AlertDialog': 'onDismissRequest confirmButton modifier dismissButton icon title text shape containerColor iconContentColor titleContentColor textContentColor tonalElevation properties',
    'DropdownMenu': 'expanded onDismissRequest modifier offset scrollState properties content shape containerColor tonalElevation shadowElevation border',
    'DropdownMenuItem': 'text onClick modifier leadingIcon trailingIcon enabled colors contentPadding interactionSource',
    'Card': 'modifier shape colors elevation border content onClick enabled interactionSource',
    'Surface': 'modifier shape color contentColor tonalElevation shadowElevation border content onClick enabled interactionSource selected checked onCheckedChange',
    'Scaffold': 'modifier topBar bottomBar snackbarHost floatingActionButton floatingActionButtonPosition containerColor contentColor contentWindowInsets content',
    'TopAppBar': 'title modifier navigationIcon actions expandedHeight windowInsets colors scrollBehavior',
    'NavigationDrawerItem': 'label selected onClick modifier icon badge shape colors interactionSource',
    'ModalNavigationDrawer': 'drawerContent modifier drawerState gesturesEnabled scrimColor content',
    'ModalDrawerSheet': 'modifier drawerShape drawerContainerColor drawerContentColor drawerTonalElevation windowInsets content',
    'LinearProgressIndicator': 'modifier color trackColor strokeCap progress gapSize drawStopIndicator',
    'CircularProgressIndicator': 'modifier color strokeWidth trackColor strokeCap progress',
    'FilterChip': 'selected onClick label modifier enabled leadingIcon trailingIcon shape colors elevation border interactionSource',
    'HorizontalDivider': 'modifier thickness color',
    'LazyColumn': 'modifier state contentPadding reverseLayout verticalArrangement horizontalAlignment flingBehavior userScrollEnabled overscrollEffect content',
    'Column': 'modifier verticalArrangement horizontalAlignment content',
    'Row': 'modifier horizontalArrangement verticalAlignment content',
    'Box': 'modifier contentAlignment propagateMinConstraints content',
    'Spacer': 'modifier',
    'MaterialTheme': 'colorScheme shapes typography content',
    'SelectionContainer': 'modifier content',
    'BackHandler': 'enabled onBack',
    'rememberLauncherForActivityResult': 'contract onResult',
    'PaddingValues': 'all horizontal vertical start top end bottom',
    'RoundedCornerShape': 'size percent topStart topEnd bottomEnd bottomStart',
    'SpanStyle': 'color fontSize fontWeight fontStyle fontSynthesis fontFamily fontFeatureSettings letterSpacing baselineShift textGeometricTransform localeList background textDecoration shadow platformStyle drawStyle brush alpha',
    'TextStyle': 'color fontSize fontWeight fontStyle fontSynthesis fontFamily fontFeatureSettings letterSpacing baselineShift textGeometricTransform localeList background textDecoration shadow textAlign textDirection lineHeight textIndent platformStyle lineHeightStyle lineBreak hyphens brush alpha drawStyle textMotion',
}.items()}

# receiver scope of the content lambda of common calls (None = no receiver scope, i.e. transparent for weight/align)
SCOPE = {'Row': 'RowScope', 'Column': 'ColumnScope', 'Box': 'BoxScope', 'LazyColumn': 'LazyListScope', 'LazyRow': 'LazyListScope',
         'Button': 'RowScope', 'OutlinedButton': 'RowScope', 'TextButton': 'RowScope', 'FilledTonalButton': 'RowScope',
         'Card': 'ColumnScope', 'ElevatedCard': 'ColumnScope', 'OutlinedCard': 'ColumnScope', 'ModalDrawerSheet': 'ColumnScope',
         'DropdownMenu': 'ColumnScope', 'items': 'LazyItemScope'}
TRANSPARENT = {'Surface', 'Scaffold', 'AlertDialog', 'SelectionContainer', 'MaterialTheme', 'ModalNavigationDrawer', 'DropdownMenuItem',
               'IconButton', 'FilledIconButton', 'TopAppBar', 'NavigationDrawerItem', 'remember', 'key', 'LaunchedEffect', 'let', 'run',
               'apply', 'also', 'with', 'if', 'else', 'when', 'for', 'while', 'try', 'catch', 'finally'}

# experimental APIs -> opt-in marker (Material3 1.3.1 / Compose 1.7.5)
EXPERIMENTAL = {n: 'ExperimentalMaterial3Api' for n in (
    'TopAppBar CenterAlignedTopAppBar MediumTopAppBar LargeTopAppBar ExposedDropdownMenuBox ExposedDropdownMenuDefaults menuAnchor '
    'ModalBottomSheet rememberModalBottomSheetState BottomSheetScaffold SearchBar DatePicker TimePicker SwipeToDismissBox '
    'rememberSwipeToDismissBoxState BasicAlertDialog PullToRefreshBox TooltipBox PlainTooltip SegmentedButton '
    'SingleChoiceSegmentedButtonRow pinnedScrollBehavior enterAlwaysScrollBehavior exitUntilCollapsedScrollBehavior').split()}
EXPERIMENTAL.update({n: 'ExperimentalFoundationApi' for n in 'stickyHeader combinedClickable basicMarquee animateItemPlacement'.split()})
EXPERIMENTAL.update({n: 'ExperimentalLayoutApi' for n in 'FlowRow FlowColumn isImeVisible'.split()})
EXPERIMENTAL.update({'LocalSoftwareKeyboardController': 'ExperimentalComposeUiApi', 'pointerInteropFilter': 'ExperimentalComposeUiApi'})

# lambdas in which a bare `return` is NOT allowed (not inline)
NON_INLINE = set('launch async LaunchedEffect DisposableEffect SideEffect withContext withTimeoutOrNull thread post postDelayed '
                 'collect collectLatest setContent Button OutlinedButton TextButton IconButton Surface Card Scaffold LazyColumn lazy'.split())

# ---------------------------------------------------------------------------------------------- project model


class Project:
    def __init__(self, root):
        self.root = root
        self.kt = {}
        for p in sorted(glob.glob(os.path.join(root, 'app', 'src', '**', '*.kt'), recursive=True)):
            with open(p, encoding='utf-8') as fh:
                self.kt[os.path.relpath(p, root)] = Lexed(fh.read())
        gp = os.path.join(root, 'app', 'build.gradle.kts')
        self.gradle = open(gp, encoding='utf-8').read() if os.path.exists(gp) else ''
        m = re.search(r'targetSdk\s*=\s*(\d+)', self.gradle)
        self.target_sdk = int(m.group(1)) if m else 34
        self.has_icons_extended = 'material-icons-extended' in self.gradle
        mp = os.path.join(root, 'app', 'src', 'main', 'AndroidManifest.xml')
        self.manifest = ET.parse(mp).getroot() if os.path.exists(mp) else None
        # project data classes: name -> ctor parameter names
        self.classes = {}
        for f in self.kt.values():
            for m in re.finditer(r'\b(?:data\s+class|class)\s+(\w+)\s*(?:<[^>]*>)?\s*(?:private\s+|internal\s+)?(?:constructor\s*)?\(', f.code):
                end = balanced(f.code, m.end())
                names = []
                for a in split_args(f.code[m.end():end - 1]):
                    pm = re.match(r'\s*(?:(?:private|public|internal|override)\s+)?(?:va[lr]\s+)?(\w+)\s*:', a)
                    if pm:
                        names.append(pm.group(1))
                if names:
                    self.classes.setdefault(m.group(1), names)


def imports_of(f):
    exact, wild = set(), set()
    for m in re.finditer(r'^\s*import\s+([\w.]+?)(\.\*)?\s*(?:as\s+\w+)?\s*$', f.src, re.M):
        (wild if m.group(2) else exact).add(m.group(1))
    return exact, wild


# ---------------------------------------------------------------------------------------------- checks


def check_lexical(pr, add):
    for p, f in pr.kt.items():
        for ln, msg in f.errors:
            add('ERROR', p, ln, 'LEX01', msg)
        for ln, t in f.nested:
            add('WARN', p, ln, 'LEX02', 'block comment contains "/*" (Kotlin nests block comments; a glob such as '
                'files/*.json inside a comment leaves it unclosed): ' + t)
        for ln, name in f.templates:
            if any(ord(c) > 127 for c in name):
                add('ERROR', p, ln, 'LEX03', '"$%s": the identifier swallowed the following non-ASCII letters; write "${...}"' % name)


def check_imports(pr, add):
    for p, f in pr.kt.items():
        exact, wild = imports_of(f)
        # IMP01: imports whose artifact is not a dependency
        for fqn in sorted(exact | wild):
            for prefix, art, sev in OPTIONAL_ARTIFACTS:
                if fqn.startswith(prefix) or fqn + '.' == prefix:
                    if art not in pr.gradle:
                        add(sev, p, _first_line(f, 'import ' + fqn), 'IMP01', 'import %s needs the dependency "%s" (not in app/build.gradle.kts)' % (fqn, art))
                    break
            else:
                if fqn.startswith(M2_PREFIX) and not fqn.startswith(('androidx.compose.material.icons.', 'androidx.compose.material.ripple.')):
                    if 'androidx.compose.material:material' not in pr.gradle.replace('material3', ''):
                        add('ERROR', p, _first_line(f, 'import ' + fqn), 'IMP01', 'import %s is Material 2; only material3 is a dependency' % fqn)
        # IMP02: icons outside material-icons-core
        if not pr.has_icons_extended:
            for m in re.finditer(r'\bIcons\.((?:AutoMirrored\.)?)(Default|Filled|Outlined|Rounded|Sharp|TwoTone)\.(\w+)', f.code):
                auto, name = m.group(1), m.group(3)
                ok = name in (CORE_AUTOMIRRORED if auto else CORE_ICONS)
                if not ok:
                    add('ERROR', p, f.line(m.start()), 'IMP02', 'Icons.%s%s.%s is not in material-icons-core (material-icons-extended is not a dependency)'
                        % (auto, m.group(2), name))
        # IMP03: delegates
        dele = [(k, n) for k, n, rhs in re.findall(r'\b(va[lr])\s+(\w+)(?:\s*:\s*[^=\n]+?)?\s+by\s+([^\n]*)', f.code) if DELEGATE_RHS.search(rhs)]
        for need, flag in (('getValue', bool(dele)), ('setValue', any(k == 'var' for k, _ in dele))):
            fqn = 'androidx.compose.runtime.' + need
            if flag and fqn not in exact and 'androidx.compose.runtime' not in wild:
                add('ERROR', p, 1, 'IMP03', 'delegated Compose state (`by remember/collectAs…`) needs `import %s`' % fqn)
        # IMP04: plain functions that need an import
        declared = set(re.findall(r'\bfun\s+(?:[\w.<>?]+\.)?(\w+)\s*\(', f.code))
        for name, fqn in NEEDS.items():
            if name in declared:
                continue
            m = re.search(r'(?<![\w.])' + name + r'\s*[({]', f.code)
            if name == 'items' and m is None:
                continue
            if m and fqn not in exact and fqn.rsplit('.', 1)[0] not in wild:
                add('ERROR', p, f.line(m.start()), 'IMP04', '`%s` is used but `import %s` is missing' % (name, fqn))
        for name, fqn in NEEDS_DOT.items():
            m = re.search(r'\.' + name + r'\s*\(', f.code)
            if m and name not in declared and fqn not in exact and fqn.rsplit('.', 1)[0] not in wild:
                add('ERROR', p, f.line(m.start()), 'IMP04', '`.%s()` is used but `import %s` is missing' % (name, fqn))
        for name, fqn in MODIFIER_EXT.items():
            m = re.search(r'[Mm]odifier(?:\s*\.\w+\s*\((?:[^()]|\([^()]*\))*\))*\s*\.' + name + r'\s*\(', f.code)
            if m and fqn not in exact and fqn.rsplit('.', 1)[0] not in wild:
                add('ERROR', p, f.line(m.start()), 'IMP04', 'Modifier.%s(...) is used but `import %s` is missing' % (name, fqn))
        m = re.search(r'\.launch\s*(?:\([^)]*\))?\s*\{', f.code)
        if m and 'kotlinx.coroutines.launch' not in exact and 'kotlinx.coroutines' not in wild:
            add('ERROR', p, f.line(m.start()), 'IMP04', '`launch { }` is used but `import kotlinx.coroutines.launch` is missing')
        for unit in ('dp', 'sp'):
            m = re.search(r'\b\d[\d_.]*\.' + unit + r'\b', f.code)
            if m and 'androidx.compose.ui.unit.' + unit not in exact and 'androidx.compose.ui.unit' not in wild:
                add('ERROR', p, f.line(m.start()), 'IMP04', '`%s` literal is used but `import androidx.compose.ui.unit.%s` is missing' % (unit, unit))


def _first_line(f, text):
    i = f.src.find(text)
    return f.line(i) if i >= 0 else 1


def check_named_args(pr, add):
    for p, f in pr.kt.items():
        code = f.code_s
        for name, allowed in SIG.items():
            for m in re.finditer(r'(?<![\w.])' + name + r'\s*\(', code):
                if re.search(r'fun\s+(?:<[^>]+>\s*)?$', code[max(0, m.start() - 12):m.start()]):
                    continue
                end = balanced(code, m.end())
                for a in split_args(code[m.end():end - 1]):
                    mm = NAMED.match(a)
                    if mm and mm.group(1) not in allowed:
                        add('ERROR', p, f.line(m.start()), 'ARG01', '%s has no parameter named "%s"' % (name, mm.group(1)))
        allparams = {x for ps in pr.classes.values() for x in ps}
        for cname, params in pr.classes.items():
            if not cname[0].isupper():
                continue
            for m in re.finditer(r'(?<![\w.])' + cname + r'\s*\(', code):
                if re.search(r'(?:class|fun|object)\s+(?:<[^>]+>\s*)?$', code[max(0, m.start() - 14):m.start()]):
                    continue
                end = balanced(code, m.end())
                args = split_args(code[m.end():end - 1])
                for a in args:
                    mm = NAMED.match(a)
                    if mm and mm.group(1) not in params:
                        add('ERROR', p, f.line(m.start()), 'ARG02', '%s(...) has no parameter named "%s" (declared: %s)' % (cname, mm.group(1), ', '.join(params)))
                if sum(1 for a in args if not NAMED.match(a)) > len(params):
                    add('ERROR', p, f.line(m.start()), 'ARG02', '%s(...) takes %d parameters, got more positional arguments' % (cname, len(params)))
        for m in re.finditer(r'\.copy\s*\(', code):
            end = balanced(code, m.end())
            for a in split_args(code[m.end():end - 1]):
                mm = NAMED.match(a)
                if mm and mm.group(1) not in allparams:
                    add('ERROR', p, f.line(m.start()), 'ARG02', '.copy(%s = ...) matches no property of any project class' % mm.group(1))


def _owner(code, pos):
    """name of the call / keyword whose lambda or block starts at the '{' at code[pos]"""
    j = pos - 1
    while j >= 0 and code[j] in ' \t\r\n':
        j -= 1
    if j >= 0 and code[j] == ')':
        d, k = 0, j
        while k >= 0:
            d += (code[k] == ')') - (code[k] == '(')
            if d == 0:
                break
            k -= 1
        before = code[max(0, k - 14):k].rstrip()
        if re.search(r'\b(for|while)$', before):
            return 'for'
        j = k - 1
        while j >= 0 and code[j] in ' \t\r\n':
            j -= 1
        if re.search(r'\bfun\s+\w+\s*$', code[max(0, k - 80):k]):
            return 'fun'
    m = re.search(r'(\w+)\s*$', code[max(0, j - 60):j + 1])
    return m.group(1) if m else None


def _owners_at(code, pos):
    stack = []
    for i in range(pos):
        c = code[i]
        if c == '{':
            stack.append(i)
        elif c == '}' and stack:
            stack.pop()
    return [_owner(code, q) for q in reversed(stack)]


def check_scopes(pr, add):
    want = {'weight': ('RowScope', 'ColumnScope'), 'align': ('RowScope', 'ColumnScope', 'BoxScope'), 'matchParentSize': ('BoxScope',)}
    for p, f in pr.kt.items():
        for m in re.finditer(r'\.(weight|align|matchParentSize)\s*\(', f.code):
            seen = None
            for o in _owners_at(f.code, m.start()):
                if o in SCOPE:
                    seen = (o, SCOPE[o])
                    break
                if o in TRANSPARENT or o in (None, 'fun'):
                    continue
            if seen is not None and seen[1] not in want[m.group(1)]:
                add('ERROR', p, f.line(m.start()), 'SCP01', 'Modifier.%s() used inside %s{} whose scope is %s (needs %s)' % (m.group(1), seen[0], seen[1], '/'.join(want[m.group(1)])))
            elif seen is None and m.group(1) == 'weight':
                add('WARN', p, f.line(m.start()), 'SCP01', 'Modifier.weight() with no enclosing Row/Column found; check the receiver scope')


def check_optin(pr, add):
    for p, f in pr.kt.items():
        code = f.code
        spans = []                                  # (start, end, markers)
        for m in re.finditer(r'@(file:)?OptIn\(([^)]*)\)', code):
            markers = set(re.findall(r'(\w+)::class', m.group(2)))
            if m.group(1):
                spans.append((0, len(code), markers))
                continue
            j = m.end()
            km = re.search(r'\b(fun|class|object|interface)\b', code[j:j + 200])
            if not km:
                continue
            k = j + km.end()
            d = 0
            while k < len(code):                    # first '{' or '=' at parenthesis depth 0
                c = code[k]
                d += (c == '(') - (c == ')')
                if d == 0 and c == '{':
                    spans.append((m.start(), balanced(code, k + 1, '{', '}'), markers))
                    break
                if d == 0 and c == '=':
                    spans.append((m.start(), min(len(code), k + 4000), markers))
                    break
                k += 1
        for name, marker in EXPERIMENTAL.items():
            for m in re.finditer(r'(?<![\w.])' + name + r'\b', code):
                if re.match(r'\s*import\b', code[code.rfind('\n', 0, m.start()) + 1:m.end()]):
                    continue
                if re.search(r'\bfun\s+$', code[max(0, m.start() - 6):m.start()]):
                    continue
                if not any(a <= m.start() < b and marker in mk for a, b, mk in spans):
                    add('ERROR', p, f.line(m.start()), 'OPT01', '%s is experimental: needs @OptIn(%s::class) on the enclosing declaration' % (name, marker))
                    break


def check_control_flow(pr, add):
    for p, f in pr.kt.items():
        code = f.code
        for m in re.finditer(r'\b(break|continue|return)\b(?!@)', code):
            kw = m.group(1)
            for o in _owners_at(code, m.start()):
                if o in ('for', 'while', 'do') and kw != 'return':
                    break
                if o == 'fun':
                    break
                if o in ('if', 'else', 'when', 'try', 'catch', 'finally', None):
                    continue
                if kw == 'return':
                    if o in NON_INLINE:
                        add('ERROR', p, f.line(m.start()), 'FLO01', 'bare `return` inside the lambda of `%s` (not inline): use return@%s' % (o, o))
                    break
                # break/continue inside a lambda (Kotlin 2.0: not allowed, even in inline lambdas)
                if o not in ('class', 'object'):
                    add('ERROR', p, f.line(m.start()), 'FLO01', '`%s` inside the lambda of `%s` (only allowed inside a loop in the same lambda)' % (kw, o))
                break
        for m in re.finditer(r'\b(?:return|break|continue)@(\w+)', code):
            lab = m.group(1)
            if lab not in _owners_at(code, m.start()) and not re.search(r'\b' + lab + r'@\s*(?:for|while|do)', code):
                add('ERROR', p, f.line(m.start()), 'FLO02', 'label @%s does not name an enclosing lambda/loop' % lab)


def check_nullable_members(pr, add):
    for p, f in pr.kt.items():
        code = f.code
        for m in re.finditer(r'^([ \t]*)(?:@\w+\s+)*(?:private\s+|internal\s+|protected\s+)?(?:lateinit\s+)?var\s+(\w+)\s*:\s*([^=\n{]+?)\?\s*(?:=|$)', code, re.M):
            if len(m.group(1)) > 4:                 # only class members / top level; locals can be smart-cast
                continue
            name = m.group(2)
            for u in re.finditer(r'(?<![\w.])' + name + r'\.(\w+)', code):
                add('ERROR', p, f.line(u.start()), 'NUL01', '`%s.%s`: %s is a mutable nullable property, so it cannot be smart-cast; copy it to a local val or use ?.' % (name, u.group(1), name))


def check_numeric(pr, add):
    for p, f in pr.kt.items():
        code = f.code
        longs = set(re.findall(r'\b(?:val|var)\s+(\w+)\s*(?::\s*Long\b|=\s*\d+L\b)', code)) | set(re.findall(r'(\w+)\s*:\s*Long\b', code))
        for m in re.finditer(r'([\w.]+)\s*(==|!=)\s*(-?\d+)(?![\dLlfF.xX])', code):
            if m.group(1).split('.')[-1] in longs:
                add('ERROR', p, f.line(m.start()), 'NUM01', '`%s` is a Long: compare with %sL, not with an Int literal' % (m.group(1), m.group(3)))
        for m in re.finditer(r'\.(?:length\(\)|lastModified\(\))\s*(==|!=)\s*(-?\d+)(?![\dLlfF.xX])', code):
            add('ERROR', p, f.line(m.start()), 'NUM01', 'Long compared with an Int literal (use %sL)' % m.group(2))
        for m in re.finditer(r'(\w+)\s*:\s*Float\s*=\s*(-?\d+\.\d+)(?![fF\d])', code):
            add('ERROR', p, f.line(m.start()), 'NUM02', 'Float initialised with the Double literal %s (write %sf)' % (m.group(2), m.group(2)))


def check_android_rules(pr, add):
    man = pr.manifest
    perms = set()
    if man is not None:
        ns = '{http://schemas.android.com/apk/res/android}'
        perms = {e.get(ns + 'name', '').rsplit('.', 1)[-1] for e in man.iter('uses-permission')}
        mp = 'app/src/main/AndroidManifest.xml'
        for comp in list(man.iter('activity')) + list(man.iter('service')) + list(man.iter('receiver')):
            if comp.find('intent-filter') is not None and comp.get(ns + 'exported') is None and pr.target_sdk >= 31:
                add('ERROR', mp, 1, 'AND02', '<%s %s> has an intent-filter but no android:exported (required since targetSdk 31)' % (comp.tag, comp.get(ns + 'name')))
        for svc in man.iter('service'):
            types = svc.get(ns + 'foregroundServiceType')
            if types and pr.target_sdk >= 34:
                if 'FOREGROUND_SERVICE' not in perms:
                    add('ERROR', mp, 1, 'AND01', 'foreground service %s needs <uses-permission FOREGROUND_SERVICE>' % svc.get(ns + 'name'))
                for t in types.split('|'):
                    if t.strip() == 'shortService':          # the only type without its own permission
                        continue
                    need = 'FOREGROUND_SERVICE_' + re.sub(r'(?<!^)(?=[A-Z])', '_', t.strip()).upper()
                    if need not in perms:
                        add('ERROR', mp, 1, 'AND01', 'foregroundServiceType="%s" needs <uses-permission android.permission.%s> on targetSdk 34' % (t, need))
    for p, f in pr.kt.items():
        code = f.code
        for m in re.finditer(r'PendingIntent\.get(?:Activity|Activities|Broadcast|Service|ForegroundService)\s*\(', code):
            end = balanced(code, m.end())
            if not re.search(r'FLAG_IMMUTABLE|FLAG_MUTABLE', code[m.end():end]):
                add('ERROR', p, f.line(m.start()), 'AND03', 'PendingIntent without FLAG_IMMUTABLE/FLAG_MUTABLE throws on targetSdk 31+')
        for m in re.finditer(r'(?<![\w.])registerReceiver\s*\(', code):
            end = balanced(code, m.end())
            if len(split_args(code[m.end():end - 1])) < 3 and pr.target_sdk >= 34:
                add('WARN', p, f.line(m.start()), 'AND04', 'registerReceiver without RECEIVER_EXPORTED/NOT_EXPORTED throws on targetSdk 34 (for non-system broadcasts)')
        for m in re.finditer(r'(?<![\w.])startForeground\s*\(', code):
            end = balanced(code, m.end())
            if len(split_args(code[m.end():end - 1])) < 3 and pr.target_sdk >= 34:
                add('WARN', p, f.line(m.start()), 'AND01', 'startForeground(id, notification) without a type relies on the manifest type; prefer ServiceCompat.startForeground(..., type)')
        if 'POST_NOTIFICATIONS' in code and man is not None and 'POST_NOTIFICATIONS' not in perms:
            add('ERROR', p, f.line(code.find('POST_NOTIFICATIONS')), 'AND05', 'POST_NOTIFICATIONS is used but not declared in the manifest')


CHECKS = [check_lexical, check_imports, check_named_args, check_scopes, check_optin, check_control_flow,
          check_nullable_members, check_numeric, check_android_rules]


def run(root):
    pr = Project(root)
    found = []

    def add(sev, path, line, cid, msg):
        found.append((sev, path, line, cid, msg))

    for chk in CHECKS:
        chk(pr, add)
    return pr, sorted(set(found), key=lambda t: (t[0] != 'ERROR', t[1], t[2], t[3]))


# ---------------------------------------------------------------------------------------------- self-test

_BAD_KT = r'''package app.mobilemoe.chat.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.ui.tooling.preview.Preview

class Msg(val role: String, val content: String)

class Holder {
    private var tts: String? = null
    fun a(done: Long, f: java.io.File, name: String) {
        scope.launch { if (done == 0) return }
        list.forEach { if (it > 1) continue }
        tts.length
        val label = "找不到$name的文件"
        val t: Float = 0.5
        val m = Msg(rolle = "user", content = "hi")
        thread { return@threadX }
    }
}
@Composable
fun Screen() {
    var x by remember { mutableStateOf(0) }
    Icon(Icons.Default.Mic, contentDescription = null)
    Text("hi", colour = Color.Red)
    Box { Row { } }
    Surface { Text("x", modifier = Modifier.weight(1f)) }
    Box { Text("y", modifier = Modifier.weight(1f)) }
    TopAppBar(title = { })
    Modifier.padding(4.dp)
    val st = flow.collectAsStateWithLifecycle()
    val k = (x * 2f).roundToInt()
}
'''
_GOOD_KT = '''package app.mobilemoe.chat.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// a glob such as files/*.json is harmless in a line comment
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Good(scope: CoroutineScope, exit: Int, ids: List<Int>, size: Long) {
    var n by remember { mutableStateOf(0) }
    TopAppBar(title = { Text("ok") })
    Row(modifier = Modifier.fillMaxWidth().padding(4.dp)) {
        Text("a", modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null)
        Icon(Icons.Default.Add, contentDescription = null)
    }
    scope.launch { if (n > 1) return@launch }
    for (i in ids) { if (i == 0) continue }
    if (size == 0L) n += 1
    val msg = "crash (exit=$exit) 。 $n times"
    val msg2 = "崩溃（exit=$exit）。"
    val bytes = out
        .size()
}
'''
_BAD_COMMENT_KT = '''package app.mobilemoe.chat

/** reads files/*.json from the app directory */
fun a() {}
'''
_BAD_MANIFEST = '''<manifest xmlns:android="http://schemas.android.com/apk/res/android">
  <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
  <application><activity android:name=".A"><intent-filter><action android:name="MAIN"/></intent-filter></activity>
  <service android:name=".S" android:exported="false" android:foregroundServiceType="dataSync"/></application></manifest>'''
_BAD_KT2 = '''package app.mobilemoe.chat
class S {
    fun n(c: android.content.Context) {
        android.app.PendingIntent.getActivity(c, 0, android.content.Intent(), 0)
        startForeground(1, notification)
        registerReceiver(receiver, filter)
        val p = Manifest.permission.POST_NOTIFICATIONS
    }
}
'''
_EXPECT = ['LEX01', 'LEX02', 'LEX03', 'IMP01', 'IMP02', 'IMP03', 'IMP04', 'ARG01', 'ARG02', 'SCP01', 'OPT01', 'FLO01', 'FLO02',
           'NUL01', 'NUM01', 'NUM02', 'AND01', 'AND02', 'AND03', 'AND04', 'AND05']


def selftest():
    with tempfile.TemporaryDirectory() as tmp:
        src = os.path.join(tmp, 'app', 'src', 'main')
        os.makedirs(os.path.join(src, 'java', 'x'))
        with open(os.path.join(tmp, 'app', 'build.gradle.kts'), 'w') as fh:
            fh.write('android { defaultConfig { targetSdk = 34 } }\ndependencies { implementation("androidx.compose.material3:material3") }\n')
        with open(os.path.join(src, 'AndroidManifest.xml'), 'w') as fh:
            fh.write(_BAD_MANIFEST)
        with open(os.path.join(src, 'java', 'x', 'Bad.kt'), 'w', encoding='utf-8') as fh:
            fh.write(_BAD_KT)
        with open(os.path.join(src, 'java', 'x', 'Bad2.kt'), 'w', encoding='utf-8') as fh:
            fh.write(_BAD_KT2)
        with open(os.path.join(src, 'java', 'x', 'Bad0.kt'), 'w', encoding='utf-8') as fh:
            fh.write(_BAD_COMMENT_KT)
        with open(os.path.join(src, 'java', 'x', 'Good.kt'), 'w', encoding='utf-8') as fh:
            fh.write(_GOOD_KT)
        _, found = run(tmp)
    false_alarms = [t for t in found if t[1].endswith('Good.kt')]
    ids = {t[3] for t in found}
    missing = [i for i in _EXPECT if i not in ids]
    for t in found:
        print('  selftest hit  %s:%d [%s] %s' % (os.path.basename(t[1]), t[2], t[3], t[4][:80]))
    scope_errors = [t for t in found if t[3] == 'SCP01' and t[0] == 'ERROR']
    if missing or false_alarms or not scope_errors:
        if missing:
            print('SELFTEST FAILED: these checks did not fire on the known-bad sample: ' + ', '.join(missing))
        if not scope_errors:
            print('SELFTEST FAILED: SCP01 did not report an ERROR for weight() inside Box')
        for t in false_alarms:
            print('SELFTEST FAILED: false alarm on the known-good sample: %s:%d [%s] %s' % (t[1], t[2], t[3], t[4]))
        return 1
    print('selftest ok: all %d check ids fired on the known-bad sample, none on the known-good sample' % len(_EXPECT))
    return 0


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--selftest', action='store_true', help='prove that every check fires on a known-bad sample')
    ap.add_argument('--root', default=os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'), help='project root')
    args = ap.parse_args()
    if args.selftest:
        return selftest()
    pr, found = run(os.path.abspath(args.root))
    for sev, path, line, cid, msg in found:
        print('%-5s %s:%d [%s] %s' % (sev, path, line, cid, msg))
    errs = sum(1 for t in found if t[0] == 'ERROR')
    warns = len(found) - errs
    print('verify_compile_risks: %d Kotlin files, %d error(s), %d warning(s)' % (len(pr.kt), errs, warns))
    return 1 if errs else 0


if __name__ == '__main__':
    sys.exit(main())
