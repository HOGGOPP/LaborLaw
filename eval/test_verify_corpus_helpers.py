import contextlib
import io
import json
import subprocess
import tempfile
import unittest
from pathlib import Path

from sync_v2_anchors import extract_published_docs, main as sync_main, resolve_v2_anchors

HERE = Path(__file__).resolve().parent
VERIFY_PS1 = HERE / 'verify-corpus.ps1'
V1_DATA = HERE / 'labor_law_eval_v1.json'
V2_DATA = HERE / 'labor_law_eval_v2.json'


def _build_mock_docs(dataset: dict, *, replace_injury_with_v9: bool = False) -> list[dict]:
    """Build synthetic PUBLISHED ES docs mirroring v1 or v2 corpus layout."""
    by_id: dict[int, dict] = {}
    for case in dataset['cases']:
        ids = case.get('expectedChunkIds') or []
        arts = case.get('expectedArticles') or []
        for idx, art in enumerate(arts):
            cid = ids[idx] if idx < len(ids) else None
            ver = art.get('documentVersionId')
            if cid is None or ver is None:
                continue
            if replace_injury_with_v9 and ver == 5:
                continue
            by_id[int(cid)] = {
                'chunk_ref_id': int(cid),
                'document_version_id': int(ver),
                'source_title': art['sourceTitle'],
                'article_no': art['articleNo'],
                'document_status': 'PUBLISHED',
            }

    if replace_injury_with_v9:
        # Simulate v9 2010 edition of 工伤保险条例 with new chunk IDs
        v9_articles = [
            (901, '第十四条'),
            (902, '第十五条'),
            (903, '第十七条'),
            (904, '第十八条'),
            (905, '第三十九条'),
            (906, '第六十二条'),
        ]
        for cid, article_no in v9_articles:
            by_id[cid] = {
                'chunk_ref_id': cid,
                'document_version_id': 9,
                'source_title': '工伤保险条例',
                'article_no': article_no,
                'document_status': 'PUBLISHED',
            }
    return list(by_id.values())


def _run_ps_anchor_check(dataset_path: Path, docs: list[dict], index_name: str) -> subprocess.CompletedProcess:
    with tempfile.NamedTemporaryFile('w', encoding='utf-8', suffix='.json', delete=False) as tf:
        json.dump(docs, tf, ensure_ascii=False)
        docs_path = Path(tf.name)
    try:
        ps_script = f"""
$ErrorActionPreference = 'Stop'
$tokens = $null
$errors = $null
$ast = [System.Management.Automation.Language.Parser]::ParseFile('{VERIFY_PS1}', [ref]$tokens, [ref]$errors)
if($errors.Count -ne 0){{ throw "AST errors: $($errors | Out-String)" }}
$fn = $ast.Find({{ param($n) $n -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq 'Assert-CorpusDatasetAnchors' }}, $true)
if($null -eq $fn){{ throw 'Assert-CorpusDatasetAnchors not found' }}
Invoke-Expression $fn.Extent.Text
$dataset = Get-Content -Raw -Encoding UTF8 -LiteralPath '{dataset_path}' | ConvertFrom-Json
$rawDocs = Get-Content -Raw -Encoding UTF8 -LiteralPath '{docs_path}' | ConvertFrom-Json
$docs = @{{}}
foreach($d in $rawDocs){{ $docs[[int]$d.chunk_ref_id] = $d }}
$res = Assert-CorpusDatasetAnchors -Dataset $dataset -Docs $docs -IndexName '{index_name}' -EvalDatasetPath '{dataset_path.name}'
$res | ConvertTo-Json -Compress
"""
        return subprocess.run(
            ['powershell', '-NoProfile', '-Command', ps_script],
            capture_output=True,
            text=True,
            encoding='utf-8',
            errors='replace',
            check=False,
        )
    finally:
        docs_path.unlink(missing_ok=True)


class VerifyCorpusPs1Tests(unittest.TestCase):
    def test_verify_corpus_ps1_ast_parses_cleanly(self):
        ps_script = (
            "$tokens=$null;$errors=$null;"
            f"[void][System.Management.Automation.Language.Parser]::ParseFile('{VERIFY_PS1}',[ref]$tokens,[ref]$errors);"
            "if($errors.Count -ne 0){$errors|Out-String|Write-Error;exit 1}"
            "'OK'"
        )
        proc = subprocess.run(
            ['powershell', '-NoProfile', '-Command', ps_script],
            capture_output=True,
            text=True,
            encoding='utf-8',
            errors='replace',
            check=False,
        )
        self.assertEqual(0, proc.returncode, proc.stderr or proc.stdout)
        self.assertEqual('OK', proc.stdout.strip())

    def test_v1_strict_mode_passes_on_v1_docs_and_fails_on_missing_312(self):
        v1 = json.loads(V1_DATA.read_text(encoding='utf-8'))
        v1_docs = _build_mock_docs(v1, replace_injury_with_v9=False)
        ok = _run_ps_anchor_check(V1_DATA, v1_docs, 'legal_knowledge_index_v1')
        self.assertEqual(0, ok.returncode, ok.stderr or ok.stdout)
        summary = json.loads(ok.stdout.strip().splitlines()[-1])
        self.assertEqual(40, summary['Cases'])
        self.assertEqual(0, summary['PendingLabels'])
        self.assertEqual(0, summary['SupersededLabels'])

        # Missing chunk 312 on v1 index must still strictly fail
        v1_missing_312 = [d for d in v1_docs if d['chunk_ref_id'] != 312]
        bad = _run_ps_anchor_check(V1_DATA, v1_missing_312, 'legal_knowledge_index_v1')
        self.assertNotEqual(0, bad.returncode)
        self.assertIn('missing chunk id 312 for S11', bad.stderr)

    def test_v2_pending_mode_skips_superseded_v5_and_empty_ids_but_checks_active_ids(self):
        v2 = json.loads(V2_DATA.read_text(encoding='utf-8'))
        v2_docs = _build_mock_docs(v2, replace_injury_with_v9=True)
        res = _run_ps_anchor_check(V2_DATA, v2_docs, 'legal_knowledge_index_v2')
        self.assertEqual(0, res.returncode, res.stderr or res.stdout)
        summary = json.loads(res.stdout.strip())
        pending_lines = summary['PendingMessages']
        self.assertEqual(46, summary['Cases'])
        # 46 verified labels: 45 v1 labels - 3 superseded v5 labels (S11/M01) + 4 v2 long-query IDs (V2-L01: 19,20; V2-L03: 47,87) = 46
        self.assertEqual(46, summary['Labels'])
        # Superseded v5 labels: S11(312), M01(314, 315) => 3
        self.assertEqual(3, summary['SupersededLabels'])
        # Empty pending labels: V2-I01(1), V2-I02(1), V2-I03(1), V2-L02(2) => 5
        self.assertEqual(8, summary['PendingLabels'])
        self.assertEqual(8, len(pending_lines))
        self.assertTrue(any('S11' in ln and '312' in ln and 'id=902,ver=9' in ln for ln in pending_lines))
        self.assertTrue(any('V2-I01' in ln and 'id=901,ver=9' in ln for ln in pending_lines))

        # Active v1 chunk (e.g., S01 id=19, document_version_id=1 still active in v2) missing MUST still fail!
        v2_missing_19 = [d for d in v2_docs if d['chunk_ref_id'] != 19]
        bad = _run_ps_anchor_check(V2_DATA, v2_missing_19, 'legal_knowledge_index_v2')
        self.assertNotEqual(0, bad.returncode)
        self.assertIn('missing chunk id 19 for S01', bad.stderr)

    def test_v1_dataset_against_v2_index_skips_superseded_v5_only(self):
        v1 = json.loads(V1_DATA.read_text(encoding='utf-8'))
        v2_docs = _build_mock_docs(v1, replace_injury_with_v9=True)
        res = _run_ps_anchor_check(V1_DATA, v2_docs, 'legal_knowledge_index_v2')
        self.assertEqual(0, res.returncode, res.stderr or res.stdout)
        summary = json.loads(res.stdout.strip())
        self.assertEqual(40, summary['Cases'])
        self.assertEqual(3, summary['SupersededLabels'])
        self.assertEqual(3, summary['PendingLabels'])
        self.assertEqual(42, summary['Labels'])

        # Still fails on missing active chunk id=19
        v2_missing_19 = [d for d in v2_docs if d['chunk_ref_id'] != 19]
        bad = _run_ps_anchor_check(V1_DATA, v2_missing_19, 'legal_knowledge_index_v2')
        self.assertNotEqual(0, bad.returncode)
        self.assertIn('missing chunk id 19 for S01', bad.stderr)

    def test_v2_verified_mode_rejects_any_pending_or_missing_anchor(self):
        v2 = json.loads(V2_DATA.read_text(encoding='utf-8'))
        v2_docs = _build_mock_docs(v2, replace_injury_with_v9=True)
        updated, report = resolve_v2_anchors(v2, v2_docs)
        self.assertEqual('VERIFIED', report['mappingStatusAfter'])
        self.assertEqual([], report['missing'])
        self.assertEqual([], report['ambiguous'])

        with tempfile.NamedTemporaryFile('w', encoding='utf-8', suffix='.json', delete=False) as tf:
            json.dump(updated, tf, ensure_ascii=False)
            tmp_path = Path(tf.name)
        try:
            ok = _run_ps_anchor_check(tmp_path, v2_docs, 'legal_knowledge_index_v2')
            self.assertEqual(0, ok.returncode, ok.stderr or ok.stdout)
            summary = json.loads(ok.stdout.strip().splitlines()[-1])
            self.assertEqual(0, summary['PendingLabels'])
            self.assertEqual(0, summary['SupersededLabels'])
            self.assertEqual('VERIFIED', summary['MappingStatus'])
        finally:
            tmp_path.unlink(missing_ok=True)


class SyncV2AnchorsTests(unittest.TestCase):
    def test_extract_published_docs_filters_non_published(self):
        payload = {
            'hits': {
                'hits': [
                    {'_source': {'chunk_ref_id': 1, 'document_version_id': 1, 'source_title': 'A', 'article_no': '第一条', 'document_status': 'PUBLISHED'}},
                    {'_source': {'chunk_ref_id': 2, 'document_version_id': 1, 'source_title': 'A', 'article_no': '第二条', 'document_status': 'SUPERSEDED'}},
                ]
            }
        }
        docs = extract_published_docs(payload)
        self.assertEqual([1], [d['chunk_ref_id'] for d in docs])

    def test_resolve_v2_anchors_updates_superseded_and_pending_cases(self):
        v2 = json.loads(V2_DATA.read_text(encoding='utf-8'))
        v2_docs = _build_mock_docs(v2, replace_injury_with_v9=True)
        updated, report = resolve_v2_anchors(v2, v2_docs)
        self.assertEqual('VERIFIED', updated['mappingStatus'])
        self.assertEqual([], report['missing'])
        self.assertEqual([], report['ambiguous'])
        by_id = {c['id']: c for c in updated['cases']}
        self.assertEqual([902], by_id['S11']['expectedChunkIds'])
        self.assertEqual(9, by_id['S11']['expectedArticles'][0]['documentVersionId'])
        self.assertEqual([312], by_id['S11']['v1ReferenceChunkIds'])
        self.assertEqual([903, 904], by_id['M01']['expectedChunkIds'])
        self.assertEqual([901], by_id['V2-I01']['expectedChunkIds'])
        self.assertFalse(by_id['V2-I01']['chunkIdPending'])
        self.assertFalse(by_id['V2-L01']['chunkIdPending'])
        self.assertEqual([19, 20], by_id['V2-L01']['expectedChunkIds'])

    def test_cli_dry_run_does_not_modify_and_write_updates_file(self):
        v2 = json.loads(V2_DATA.read_text(encoding='utf-8'))
        v2_docs = _build_mock_docs(v2, replace_injury_with_v9=True)
        with tempfile.TemporaryDirectory() as td:
            ds_path = Path(td) / 'v2.json'
            dump_path = Path(td) / 'es_dump.json'
            ds_path.write_text(json.dumps(v2, ensure_ascii=False, indent=2), encoding='utf-8')
            dump_path.write_text(json.dumps(v2_docs, ensure_ascii=False, indent=2), encoding='utf-8')
            before = ds_path.read_text(encoding='utf-8')

            with contextlib.redirect_stdout(io.StringIO()):
                rc = sync_main(['--dataset', str(ds_path), '--es-dump', str(dump_path)])
            self.assertEqual(0, rc)
            self.assertEqual(before, ds_path.read_text(encoding='utf-8'))

            with contextlib.redirect_stdout(io.StringIO()):
                rc = sync_main(['--dataset', str(ds_path), '--es-dump', str(dump_path), '--write'])
            self.assertEqual(0, rc)
            after = json.loads(ds_path.read_text(encoding='utf-8'))
            self.assertEqual('VERIFIED', after['mappingStatus'])


if __name__ == '__main__':
    unittest.main()
