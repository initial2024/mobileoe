#!/usr/bin/env python3
import pathlib,re
s=pathlib.Path('app/src/main/java/app/mobilemoe/chat/ui/GgufExperimentScreen.kt').read_text()
p=s[s.index('private fun ResearchPanel'):s.index('@OptIn(ExperimentalMaterial3Api')]
assert 'Dialog(onDismissRequest = onClose' in p and 'fillMaxHeight(0.86f)' in p
assert 'Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())' in p
assert p.index('verticalScroll') < p.index('Button(onClick = onClose') and 'Text(closeLabel)' in p
assert 'if (options) ResearchPanel("推理参数"' in s and '完成 · 自动保存' in s
assert s.index('if (options) ResearchPanel') < s.index('Scaffold(topBar') and 'if (options) {' not in s
assert 'FlowRow' in s and 'ExperimentalLayoutApi::class' in s
for text in ['threads = t; saveStableSettings()', 'tokens = n; saveStableSettings()', 'ctx = c; saveStableSettings()', 'prefillLarge = false; saveStableSettings()', 'prefillLarge = true; saveStableSettings()', 'thinking = false; saveStableSettings()', 'thinking = true; saveStableSettings()']:assert text in s,text
assert 'if (modelMenu) ResearchPanel' in s and '导入本机 GGUF 候选' in s
for token in ['slotUsable(slot.sha)','slotCanValidate(slot.sha)','validateVariant(slot.sha, listener)','selectModel(target, listener)','importVariant(uri, candidateExpected, listener)','expectedHashMatched','machineReady && !locked','5 GiB','候选不可用']:assert token in s,token
assert 'if (details) ResearchPanel' in s and 'SelectionContainer { Text(status' in s
assert 'Text("26B", maxLines = 1, overflow = TextOverflow.Ellipsis)' in s
assert 'consumeWindowInsets(padding).fillMaxSize().imePadding()' in s
assert 'LazyColumn(state = list, modifier = Modifier.weight(1f)' in s
assert 'Button(enabled = ready && !storageBusy' in s
print('PASS responsive source invariants; not Compose render or Android device test')

assert "跨专家队列（实验）" not in s and "已选专家预读（实验）" not in s
assert "machineReady && profiling, false, false)" in s
assert "experimental && flat" not in s and "experimental && prefetch" not in s
print("PASS rejected expert modes are absent in UI and forced off at actual RunProfile entry")
