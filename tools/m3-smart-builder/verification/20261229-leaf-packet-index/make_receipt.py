# SPDX-License-Identifier: Apache-2.0
from pathlib import Path
import hashlib,subprocess,json
root=Path('.')
source=root/'leaf_packet.py';test=root/'test_leaf_packet_index.py'
getblob=lambda p:subprocess.check_output(['git','hash-object',str(p)],text=True).strip()
def digest(p):return hashlib.sha256(p.read_bytes()).hexdigest()
assert getblob(root/'baseline_leaf_packet.py')=='194bcae6b6c38115adb1d3e7b4b6f83bfddc38dc'
assert getblob(source)=='697cd778c5405323fc2668f308d84849f1db2868'
red=(root/'10_baseline_RED.stderr.log').read_text();green=(root/'50_TEST.stderr.log').read_text()
assert 'Ran 8 tests' in red and 'FAILED (failures=7)' in red
assert 'Ran 8 tests' in green and green.rstrip().endswith('OK')
for filename in ('60_RUNTIME.stderr.log','70_REPLAY.stderr.log'):
 txt=(root/filename).read_text()
 assert 'Ran 1 test' in txt and txt.rstrip().endswith('OK')
(root/'SESSION_LOG_20261229.md').write_text('''<!-- SPDX-License-Identifier: Apache-2.0 -->
# 2026-12-29 Public Maven fork — read-only leaf-packet generation

- Reused canonical owner: `hsoliwal/maven:tools/m3-smart-builder/scripts/gates/leaf_packet.py` on `master` commit `1f6ddf1f207efec0a1fe7d5dcfa9deb7244aff07`; original Git blob `194bcae6b6c38115adb1d3e7b4b6f83bfddc38dc` exactly reconstructed; no second planner/tool.
- Checked current open PRs, latest file commits and existing source. No overlapping open PR for this source-index fix found in the inspected 2026-12-29 set. Existing separate Maven lifecycle, LMDB and Mavenizer PRs left unchanged.
- Actual defect: `git add -A -N` in proposal scanning alters `.git/index`, including unrelated untracked files, even on refusal. Positive/negative fixtures prove 7 failed custody tests in the preimage (other failure: Unicode path missed). The original `diff` gate's future `git add -A -N` is an independently tracked apply-mode residual, not repaired here.
- Documentation written before source patch. Replaced only proposal-time name discovery: binary `git diff --name-status -z --no-renames <base>` for tracked and `git ls-files --others --exclude-standard -z` for untracked. Decode strictly, refuse TSV control characters, sorted deterministic paths. No staging, no source mutation.
- Executed `diff` review, Python tabnanny PASS, Python py_compile PASS, eight direct subprocess regression tests PASS, isolated runtime/replay test PASS twice and exact-index fixed-point checks PASS. Raw stderr and source diff retained. No Maven reactor, Java compile, PowerShell or Windows tests, SDK release, licensed donor substitution, native debugger or actual CPULLM invocation executed.
- Public GitHub source patch and Drive deposits require separate gated commit/readback. Do not claim publication on the strength of this local record; the remote receipt is additive after actual writes.
''',encoding='utf8')
raw_files=['leaf_packet.py','test_leaf_packet_index.py','PROPOSED_DIFF.md','SOURCE_PATCH.diff','10_baseline_RED.stdout.log','10_baseline_RED.stderr.log','20_GREEN.stderr.log','30_LINT.stdout.log','30_LINT.stderr.log','40_COMPILE.stdout.log','40_COMPILE.stderr.log','50_TEST.stdout.log','50_TEST.stderr.log','60_RUNTIME.stderr.log','70_REPLAY.stderr.log','SESSION_LOG_20261229.md']
notes={f:{'bytes':(root/f).stat().st_size,'sha256':digest(root/f),'git_blob_sha1':getblob(root/f)} for f in raw_files}
receipt={
'schema':'M3_PUBLIC_MAVEN_LEAF_PACKET_INDEX_RECEIPT_V1','utc_date':'2026-12-29','repository':'hsoliwal/maven','base_ref':'master','base_commit':'1f6ddf1f207efec0a1fe7d5dcfa9deb7244aff07','canonical_owner':'tools/m3-smart-builder/scripts/gates/leaf_packet.py','preimage_git_blob_sha1':'194bcae6b6c38115adb1d3e7b4b6f83bfddc38dc','postimage_git_blob_sha1':getblob(source),
'behavior':'Source discovery is read-only; retain tracked, staged, ignored and new Java inputs without adding intent-to-add entries to Git index',
'ordered_gates':[{'stage':'DOCS','status':'PASS','evidence':'PROPOSED_DIFF.md'},{'stage':'EXACT_SOURCE','status':'PASS','evidence':'Git preimage blob exact match'},{'stage':'RED','status':'PASS','evidence':'10_baseline_RED.stderr.log','outcome':'8 tests; 7 failures expected'},{'stage':'DIFF','status':'PASS','evidence':'SOURCE_PATCH.diff'},{'stage':'LINT','status':'PASS','evidence':'30_LINT.stderr.log; exit 0'},{'stage':'COMPILE','status':'PASS','evidence':'40_COMPILE.stderr.log; exit 0'},{'stage':'TEST','status':'PASS','evidence':'50_TEST.stderr.log; 8/8 tests'},{'stage':'RUNTIME','status':'PASS','evidence':'60_RUNTIME.stderr.log'},{'stage':'REPLAY','status':'PASS','evidence':'70_REPLAY.stderr.log'}],
'candidate_execution':'PASS_ISOLATED_CPU','integration_and_release':{k:'NOT_RUN' for k in ['MAVEN_REACTOR','CANON_GATE_APPLY_STAGE','JAVA_JUNIT','WINDOWS','OPENREWRITE','CPULLM_INFERENCE','JNI_NATIVE','JMOD','RELEASE']},'source_compatibility':'retains ordinary Git roster, no public Java API/ABI change',
'review_only':True,'merged':False,'files':notes,'remote_github':'NOT_RUN','remote_drive':'NOT_RUN'}
(root/'LOCAL_VERIFICATION_20261229.json').write_text(json.dumps(receipt,indent=2,sort_keys=True)+'\n',encoding='utf8')
with (root/'SHA256_MANIFEST.tsv').open('w',encoding='utf8',newline='\n') as f:
 f.write('file\tbytes\tsha256\tgit_blob_sha1\n')
 for name,meta in sorted(notes.items()):f.write(f'{name}\t{meta["bytes"]}\t{meta["sha256"]}\t{meta["git_blob_sha1"]}\n')
print('CREATED receipt and manifest',len(notes),'files')
for name in ['leaf_packet.py','test_leaf_packet_index.py','PROPOSED_DIFF.md','LOCAL_VERIFICATION_20261229.json','SHA256_MANIFEST.tsv']:
 print(name,getblob(root/name),digest(root/name),(root/name).stat().st_size)
