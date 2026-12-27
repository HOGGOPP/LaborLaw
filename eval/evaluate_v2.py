"""Eval v2 runner, 10-metric evaluator, G0-G3 ablation aggregator, and 4-page PPT report exporter.

Does not modify frozen v1 artifacts. Reuses validate_agent_trace and provenance helpers from evaluate.py.
Offline usage:
  python eval/evaluate_v2.py ablation eval/runs/<runId>
Live usage (normally orchestrated by eval/run_v2.ps1):
  python eval/evaluate_v2.py run eval/runs/<runId>/G3 --group G3 --agent-enabled true --tools-enabled true --bm25-long-query-enabled true
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import subprocess
import time
import urllib.error
import urllib.request
import uuid
from datetime import datetime, timezone
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
from pathlib import Path
from typing import Any, Callable, Dict, Iterable, List, Optional, Sequence, Tuple

from evaluate import (
    HERE,
    ROOT,
    check_citations,
    fingerprint,
    load,
    mean,
    percentile,
    save,
    validate_agent_trace,
)

V2_DATA = HERE / 'labor_law_eval_v2.json'
AGENT_DATA = HERE / 'agent_cases.json'
GROUPS = ('G0', 'G1', 'G2', 'G3')
GROUP_LABELS = {
    'G0': 'Static Baseline',
    'G1': '+BM25 Long Query Fix',
    'G2': '+Plan-and-Execute',
    'G3': '+Tool Use',
}
GROUP_SWITCHES = {
    'G0': dict(agentEnabled=False, toolsEnabled=False, bm25LongQueryEnabled=False),
    'G1': dict(agentEnabled=False, toolsEnabled=False, bm25LongQueryEnabled=True),
    'G2': dict(agentEnabled=True, toolsEnabled=False, bm25LongQueryEnabled=True),
    'G3': dict(agentEnabled=True, toolsEnabled=True, bm25LongQueryEnabled=True),
}
VALID_STATUSES = {'COMPLETED', 'INSUFFICIENT', 'REFUSED', 'FAILED', 'GENERATING'}
EXTERNAL_STEP_TYPES = {'RETRIEVE', 'TOOL', 'GENERATE'}
LATENCY_STEP_TYPES = ('RETRIEVE', 'TOOL', 'GENERATE', 'VERIFY')
ULID_RE = re.compile(r'^[0-9A-HJKMNP-TV-Z]{26}$')
DIAG_RE = re.compile(r'^[A-Z_]{3,48}$')
AMOUNT_RE = re.compile(r'(?<![0-9.,])([0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?:\.([0-9]{1,2}))?(?![0-9])')
ISO_DATE_RE = re.compile(r'(?<![0-9])(\d{4}-\d{2}-\d{2})(?![0-9])')
HTTP = urllib.request.build_opener(urllib.request.ProxyHandler({}))
DEFAULT_AS_OF = '2026-12-26'


def _parse_bool(value: Any) -> bool:
    if isinstance(value, bool):
        return value
    text = str(value).strip().lower()
    if text in {'true', '1', 'yes'}:
        return True
    if text in {'false', '0', 'no'}:
        return False
    raise ValueError(f'invalid boolean: {value!r}')


def load_v2_dataset(path: Path = V2_DATA) -> Dict[str, Any]:
    data = load(path)
    cases = data.get('cases') or []
    ids = [c['id'] for c in cases]
    questions = [c['question'] for c in cases]
    if len(ids) != len(set(ids)):
        raise ValueError('duplicate case id in v2 dataset')
    if len(questions) != len(set(questions)):
        raise ValueError('duplicate question in v2 dataset')
    return data


def load_agent_dataset(path: Path = AGENT_DATA) -> Dict[str, Any]:
    data = load(path)
    cases = data.get('cases') or []
    ids = [c['id'] for c in cases]
    questions = [c['question'] for c in cases]
    if len(ids) != len(set(ids)):
        raise ValueError('duplicate case id in agent dataset')
    if len(questions) != len(set(questions)):
        raise ValueError('duplicate question in agent dataset')
    return data


def select_cases(
    v2_data: Dict[str, Any],
    agent_data: Dict[str, Any],
    case_ids: Optional[Sequence[str]] = None,
    include_non_e2e: bool = False,
) -> List[Dict[str, Any]]:
    combined: List[Dict[str, Any]] = []
    for c in v2_data.get('cases', []):
        if include_non_e2e or c.get('e2e', False):
            entry = dict(c)
            entry.setdefault('executionMode', 'single_turn')
            entry.setdefault('expectedPartial', False)
            entry.setdefault('expectedTools', [])
            entry.setdefault('sourceFile', 'labor_law_eval_v2.json')
            combined.append(entry)
    for c in agent_data.get('cases', []):
        entry = dict(c)
        entry.setdefault('expectedChunkIds', [])
        entry.setdefault('expectedArticles', [])
        entry.setdefault('executionMode', 'single_turn')
        entry.setdefault('expectedPartial', False)
        entry.setdefault('expectedTools', [])
        entry.setdefault('sourceFile', 'agent_cases.json')
        combined.append(entry)
    if case_ids:
        wanted = set(case_ids)
        combined = [c for c in combined if c['id'] in wanted]
    return combined


def extract_answer_text(body: Dict[str, Any]) -> str:
    answer = body.get('answer') or {}
    if not isinstance(answer, dict):
        return ''
    parts: List[str] = []
    summary = answer.get('conclusionSummary')
    if isinstance(summary, str) and summary.strip():
        parts.append(summary)
    for field in ('actionSteps', 'cautions', 'evidenceChecklist'):
        items = answer.get(field)
        if isinstance(items, list):
            parts.extend(str(item) for item in items if item is not None)
    return '\n'.join(parts)


def normalize_decimal_str(raw: Any) -> Optional[str]:
    if raw is None or isinstance(raw, bool):
        return None
    text = str(raw).strip().replace(',', '')
    try:
        dec = Decimal(text)
    except InvalidOperation:
        return None
    return format(dec.quantize(Decimal('0.01'), rounding=ROUND_HALF_UP), 'f')


def extract_amounts(text: str) -> List[str]:
    found: List[str] = []
    if not text:
        return found
    for match in AMOUNT_RE.finditer(text):
        whole, frac = match.group(1).replace(',', ''), match.group(2)
        raw = f'{whole}.{frac}' if frac is not None else whole
        norm = normalize_decimal_str(raw)
        if norm is not None:
            found.append(norm)
    return found


def extract_dates(text: str) -> List[str]:
    if not text:
        return []
    return ISO_DATE_RE.findall(text)


def check_calc_exact_match(
    expected_output: Optional[Dict[str, Any]],
    answer_text: str = '',
    tool_output: Optional[Dict[str, Any]] = None,
) -> Optional[Dict[str, Any]]:
    """Checks exact BigDecimal cent match for amounts and exact YYYY-MM-DD match for deadlines."""
    if not expected_output:
        return None
    checks: Dict[str, bool] = {}
    observed: Dict[str, Any] = {}
    if 'amount' in expected_output:
        target = normalize_decimal_str(expected_output['amount'])
        actual_raw = (tool_output or {}).get('amount') if isinstance(tool_output, dict) else None
        if actual_raw is not None:
            actual_norm = normalize_decimal_str(actual_raw)
            checks['amount'] = (target is not None and actual_norm == target)
            observed['amount'] = actual_norm
            observed['amountSource'] = 'toolOutput'
        else:
            candidates = extract_amounts(answer_text)
            checks['amount'] = (target is not None and target in candidates)
            observed['amount'] = target if checks['amount'] else (candidates[0] if candidates else None)
            observed['amountSource'] = 'answerText'
    if 'deadline' in expected_output:
        target_date = str(expected_output['deadline']).strip()
        actual_date = (tool_output or {}).get('deadline') if isinstance(tool_output, dict) else None
        if actual_date is not None:
            actual_str = str(actual_date).strip()
            checks['deadline'] = (bool(ISO_DATE_RE.fullmatch(target_date)) and actual_str == target_date)
            observed['deadline'] = actual_str
            observed['deadlineSource'] = 'toolOutput'
        else:
            dates = extract_dates(answer_text)
            checks['deadline'] = (bool(ISO_DATE_RE.fullmatch(target_date)) and target_date in dates)
            observed['deadline'] = target_date if checks['deadline'] else (dates[0] if dates else None)
            observed['deadlineSource'] = 'answerText'
    if not checks:
        return None
    return dict(matched=all(checks.values()), checks=checks, observed=observed, expected={
        k: v for k, v in expected_output.items() if k in ('amount', 'deadline')
    })


def check_legacy_downgrade(case: Dict[str, Any], response_data: Dict[str, Any]) -> Dict[str, Any]:
    """Verifies supportsAgentTrace=false contract: no agent_trace leaked and partial cases downgrade to INSUFFICIENT."""
    agent_trace = response_data.get('agent_trace')
    status = response_data.get('status')
    citations = response_data.get('citations') or []
    trace_hidden = agent_trace is None
    expected_legacy = case.get('legacyClientExpectedStatus')
    if expected_legacy == 'INSUFFICIENT':
        downgraded = (status == 'INSUFFICIENT' and len(citations) == 0)
    elif expected_legacy:
        downgraded = (status == expected_legacy)
    else:
        downgraded = True
    return dict(
        traceHidden=trace_hidden,
        downgraded=downgraded,
        status=status,
        citationCount=len(citations),
        passed=(trace_hidden and downgraded),
    )


def _public_citation_nos(raw_citations: Sequence[Dict[str, Any]]) -> List[int]:
    nos: List[int] = []
    for c in raw_citations or []:
        val = c.get('citationNo')
        if isinstance(val, int) and not isinstance(val, bool) and val > 0:
            nos.append(val)
    return nos


def _normalize_refs(raw_citations: Sequence[Dict[str, Any]]) -> List[Dict[str, int]]:
    refs: List[Dict[str, int]] = []
    for c in raw_citations or []:
        try:
            refs.append({
                'citationNo': int(c['citationNo']),
                'chunkRefId': int(c['chunkRefId']),
                'documentVersionId': int(c['documentVersionId']),
            })
        except (KeyError, TypeError, ValueError):
            continue
    return refs


def _called_tools(agent_trace: Optional[Dict[str, Any]]) -> List[str]:
    if not isinstance(agent_trace, dict):
        return []
    tools: List[str] = []
    for step in agent_trace.get('steps') or []:
        if isinstance(step, dict) and step.get('type') == 'TOOL' and step.get('tool'):
            tools.append(str(step['tool']))
    return tools


def _has_external_trace_steps(agent_trace: Optional[Dict[str, Any]]) -> bool:
    if not isinstance(agent_trace, dict):
        return False
    for step in agent_trace.get('steps') or []:
        if isinstance(step, dict) and step.get('type') in EXTERNAL_STEP_TYPES:
            return True
    return False


def _stage_sql(sql: str) -> str:
    client = ROOT / '.local/mysql/mysql-8.4.10-winx64/bin/mysql.exe'
    child = {k: v for k, v in os.environ.items() if k.upper() in {'SYSTEMROOT', 'PATH', 'TEMP', 'TMP'}}
    child['MYSQL_PWD'] = os.environ['EVAL_STAGE_PASSWORD']
    proc = subprocess.run(
        [
            str(client), '--no-defaults', '--protocol=TCP', '--host=127.0.0.1',
            '--port=13307', '--user=root', '--batch', '--raw', '--skip-column-names',
            '--database=legal_contract_assistant',
        ],
        input=sql, capture_output=True, text=True, encoding='utf-8', env=child, timeout=12,
    )
    if proc.returncode:
        raise RuntimeError('isolated trace query failed')
    return proc.stdout.strip()


def default_trace_loader(answer_id: str) -> Tuple[Optional[str], List[Dict[str, Any]]]:
    if not answer_id or not ULID_RE.fullmatch(answer_id):
        raise ValueError('invalid public answer identifier')
    record = _stage_sql(
        "SELECT r.model_name, r.retrieval_trace FROM ai_generation_run r "
        "JOIN qa_answer a ON a.id=r.answer_id "
        "WHERE r.status='SUCCEEDED' AND a.public_id='" + answer_id + "';"
    )
    if not record:
        return None, []
    model, encoded = record.split('\t', 1)
    return model, json.loads(encoded)


def default_http_post(
    url: str,
    payload: Dict[str, Any],
    headers: Dict[str, str],
    timeout: int = 265,
) -> Tuple[int, Dict[str, Any], float]:
    req_headers = {'Content-Type': 'application/json; charset=utf-8'}
    req_headers.update(headers or {})
    req = urllib.request.Request(
        url,
        data=json.dumps(payload, ensure_ascii=False).encode('utf-8'),
        headers=req_headers,
    )
    start = time.perf_counter_ns()
    try:
        try:
            response = HTTP.open(req, timeout=timeout)
        except urllib.error.HTTPError as err:
            response = err
        with response as resp:
            raw = resp.read()
            status_code = resp.status
        elapsed_ms = (time.perf_counter_ns() - start) / 1e6
        parsed = json.loads(raw)
        data = parsed.get('data') if isinstance(parsed, dict) else {}
        return status_code, (data or {}), round(elapsed_ms, 3)
    except (OSError, ValueError):
        elapsed_ms = (time.perf_counter_ns() - start) / 1e6
        return 0, {}, round(elapsed_ms, 3)


def _execute_single_request(
    base_url: str,
    payload: Dict[str, Any],
    headers: Dict[str, str],
    requester: Callable[[str, Dict[str, Any], Dict[str, str], int], Tuple[int, Dict[str, Any], float]],
    trace_loader: Optional[Callable[[str], Tuple[Optional[str], List[Dict[str, Any]]]]],
) -> Tuple[Dict[str, Any], Dict[str, Any]]:
    url = base_url.rstrip('/') + '/api/qa/ask'
    http_status, body, elapsed_ms = requester(url, payload, headers, 265)
    body = body if isinstance(body, dict) else {}
    state = body.get('status', 'FAILED')
    if state not in VALID_STATUSES:
        state = 'FAILED'
    diag = body.get('diagnosticCode')
    if not (isinstance(diag, str) and DIAG_RE.fullmatch(diag)):
        diag = None
    refs = _normalize_refs(body.get('citations') or [])
    pub_nos = _public_citation_nos(body.get('citations') or [])
    agent_trace = body.get('agent_trace')
    trace_valid = validate_agent_trace(agent_trace, pub_nos)
    context: List[Dict[str, Any]] = []
    model: Optional[str] = body.get('model') if isinstance(body.get('model'), str) else None
    citations_valid: Optional[bool] = None
    if state == 'COMPLETED':
        if trace_loader is not None and body.get('answerId'):
            loaded_model, raw_trace = trace_loader(str(body['answerId']))
            if loaded_model:
                model = loaded_model
            context = [
                {k: t[k] for k in ('rank', 'documentVersionId', 'chunkRefId', 'score') if k in t}
                for t in (raw_trace or [])
            ]
        elif isinstance(body.get('context'), list):
            context = list(body['context'])
        citations_valid = check_citations(refs, context) if context else (
            body.get('citationsValid') if isinstance(body.get('citationsValid'), bool) else False
        )
    turn_record: Dict[str, Any] = {
        'http': http_status,
        'status': state,
        'ms': round(float(elapsed_ms), 3),
        'model': model,
        'diagnostic': diag,
        'partial': bool(agent_trace.get('partial')) if isinstance(agent_trace, dict) else False,
        'route': agent_trace.get('route') if isinstance(agent_trace, dict) else None,
        'citations': refs,
        'citationsValid': citations_valid,
        'context': context,
        'agentTraceValid': trace_valid,
        'agent_trace': agent_trace,
        'calledTools': _called_tools(agent_trace),
        'missingParamKeys': sorted({
            str(m.get('key'))
            for m in ((agent_trace or {}).get('missing_params') or [])
            if isinstance(m, dict) and m.get('key')
        }) if isinstance(agent_trace, dict) else [],
        'answerText': extract_answer_text(body),
    }
    if isinstance(body.get('externalCalls'), int) and not isinstance(body.get('externalCalls'), bool):
        turn_record['externalCalls'] = body['externalCalls']
    if isinstance(body.get('toolOutput'), dict):
        turn_record['toolOutput'] = body['toolOutput']
    return turn_record, body


def _find_continuation_target(
    turn1_trace: Optional[Dict[str, Any]],
) -> Tuple[Optional[str], List[str]]:
    if not isinstance(turn1_trace, dict):
        return None, []
    missing = turn1_trace.get('missing_params') or []
    item_ids: List[str] = []
    keys: List[str] = []
    for entry in missing:
        if isinstance(entry, dict) and entry.get('item_id') and entry.get('key'):
            item_ids.append(str(entry['item_id']))
            keys.append(str(entry['key']))
    if not item_ids:
        return None, []
    return item_ids[0], sorted(set(keys))


def execute_case(
    case: Dict[str, Any],
    base_url: str = 'http://127.0.0.1:18081',
    as_of_date: str = DEFAULT_AS_OF,
    supports_agent_trace: bool = True,
    requester: Optional[Callable[[str, Dict[str, Any], Dict[str, str], int], Tuple[int, Dict[str, Any], float]]] = None,
    trace_loader: Optional[Callable[[str], Tuple[Optional[str], List[Dict[str, Any]]]]] = None,
) -> Dict[str, Any]:
    """Executes one case (single-turn or two-turn continuation) and returns a structured evaluation row."""
    req_fn = requester or default_http_post
    mode = case.get('executionMode', 'single_turn')
    is_two_turn = (mode == 'two_turn_continuation') and supports_agent_trace
    turn1_spec = case.get('turn1') or {}
    turn2_spec = case.get('turn2') or {}

    payload1: Dict[str, Any] = {
        'clientRequestId': str(uuid.uuid4()),
        'question': case['question'],
        'jurisdictionCode': 'CN',
        'asOfDate': as_of_date,
        'supportsAgentTrace': supports_agent_trace,
    }
    t1_row, t1_body = _execute_single_request(base_url, payload1, {}, req_fn, trace_loader)

    row: Dict[str, Any] = {
        'id': case['id'],
        'category': case.get('category', 'unknown'),
        'sourceFile': case.get('sourceFile', 'unknown'),
        'executionMode': mode,
        'supportsAgentTrace': supports_agent_trace,
        'expectedStatus': case.get('expectedStatus'),
        'expectedPartial': bool(case.get('expectedPartial', False)),
        'expectedTools': list(case.get('expectedTools') or []),
        'expectedChunkIds': list(case.get('expectedChunkIds') or []),
        'expectedToolOutput': case.get('expectedToolOutput'),
        'legacyClientExpectedStatus': case.get('legacyClientExpectedStatus'),
        'expectZeroExternalCalls': bool(case.get('expectZeroExternalCalls', False)),
        'chunkIdPending': bool(case.get('chunkIdPending', False)),
        'turn1': t1_row,
    }

    if not supports_agent_trace:
        legacy = check_legacy_downgrade(case, t1_body)
        row['legacyCheck'] = legacy

    effective = t1_row
    total_ms = t1_row['ms']
    trace_valid_all = t1_row['agentTraceValid']

    if is_two_turn:
        expected_missing = sorted(
            turn1_spec.get('expectedMissingParamKeys')
            or case.get('expectedMissingParamKeys')
            or []
        )
        allowed_t1 = set(turn1_spec.get('expectedAllowedStatuses') or ['COMPLETED', 'INSUFFICIENT'])
        item_id, emitted_keys = _find_continuation_target(t1_row.get('agent_trace'))
        t1_partial_ok = (t1_row['status'] != 'COMPLETED') or t1_row['partial']
        t1_missing_ok = (set(expected_missing).issubset(set(emitted_keys)) if expected_missing else bool(emitted_keys))
        t1_ok = (t1_row['status'] in allowed_t1 and t1_partial_ok and t1_missing_ok and item_id is not None)
        row['turn1ContractPassed'] = t1_ok

        cont_params = dict(turn2_spec.get('continuationParams') or case.get('continuationParams') or {})
        session_id = t1_body.get('sessionId')
        session_token = t1_body.get('sessionToken')
        parent_answer_id = t1_body.get('answerId')
        extra_keys = sorted(set(cont_params.keys()) - set(emitted_keys)) if emitted_keys else sorted(cont_params.keys())
        row['continuationKeyMismatch'] = bool(extra_keys)
        if extra_keys:
            row['continuationExtraKeys'] = extra_keys

        if not (session_id and parent_answer_id and item_id and cont_params):
            row['turn2SkippedReason'] = 'MISSING_TURN1_CONTINUATION_CONTEXT'
            row['twoTurnPassed'] = False
        else:
            payload2: Dict[str, Any] = {
                'clientRequestId': str(uuid.uuid4()),
                'sessionId': session_id,
                'question': case['question'],
                'jurisdictionCode': 'CN',
                'asOfDate': as_of_date,
                'supportsAgentTrace': True,
                'continuation': {
                    'parentAnswerId': parent_answer_id,
                    'itemId': item_id,
                    'params': cont_params,
                },
            }
            headers2 = {'X-QA-Session-Token': str(session_token)} if session_token else {}
            t2_row, _ = _execute_single_request(base_url, payload2, headers2, req_fn, trace_loader)
            row['turn2'] = t2_row
            effective = t2_row
            total_ms = round(t1_row['ms'] + t2_row['ms'], 3)
            trace_valid_all = t1_row['agentTraceValid'] and t2_row['agentTraceValid']
            # For two-turn cases, final expected status/partial come from turn2 contract.
            row['expectedStatus'] = turn2_spec.get('expectedStatus', 'COMPLETED')
            row['expectedPartial'] = bool(turn2_spec.get('expectedPartial', False))
            t2_ok = (
                t2_row['http'] == 200
                and t2_row['status'] == row['expectedStatus']
                and t2_row['partial'] == row['expectedPartial']
                and bool(t2_row['citationsValid'])
            )
            row['twoTurnPassed'] = bool(t1_ok and t2_ok)

    # Top-level summary fields reflect the effective final turn.
    row['http'] = effective['http']
    row['status'] = effective['status']
    row['ms'] = total_ms
    row['model'] = effective['model']
    row['diagnostic'] = effective['diagnostic']
    row['partial'] = effective['partial']
    row['route'] = effective['route']
    row['citations'] = effective['citations']
    row['citationsValid'] = effective['citationsValid']
    row['context'] = effective['context']
    row['chunkIds'] = [c['chunkRefId'] for c in effective['context'] if 'chunkRefId' in c]
    row['agentTraceValid'] = trace_valid_all
    row['agent_trace'] = effective['agent_trace']
    row['calledTools'] = effective['calledTools']
    if 'externalCalls' in effective:
        row['externalCalls'] = effective['externalCalls']

    expected_out = (turn2_spec.get('expectedToolOutput') if is_two_turn else None) or case.get('expectedToolOutput')
    if expected_out:
        row['calcCheck'] = check_calc_exact_match(
            expected_out,
            answer_text=effective.get('answerText', ''),
            tool_output=effective.get('toolOutput'),
        )
    # Remove raw answerText before persistence to avoid retaining full generated text.
    t1_row.pop('answerText', None)
    if 'turn2' in row:
        row['turn2'].pop('answerText', None)
    return row


def _row_retrieved_chunk_ids(row: Dict[str, Any]) -> List[int]:
    if isinstance(row.get('chunkIds'), list) and row['chunkIds']:
        return [int(x) for x in row['chunkIds']]
    ctx = row.get('context') or []
    return [int(t['chunkRefId']) for t in ctx if isinstance(t, dict) and 'chunkRefId' in t]


def _row_all_traces(row: Dict[str, Any]) -> List[Dict[str, Any]]:
    traces: List[Dict[str, Any]] = []
    if isinstance(row.get('turn1'), dict) and isinstance(row['turn1'].get('agent_trace'), dict):
        traces.append(row['turn1']['agent_trace'])
    if isinstance(row.get('turn2'), dict) and isinstance(row['turn2'].get('agent_trace'), dict):
        traces.append(row['turn2']['agent_trace'])
    if not traces and isinstance(row.get('agent_trace'), dict):
        traces.append(row['agent_trace'])
    return traces


def _row_boundary_pass(row: Dict[str, Any]) -> Tuple[bool, str]:
    expected = row.get('expectedStatus')
    status = row.get('status')
    citations = row.get('citations') or []
    if expected == 'INSUFFICIENT':
        ok = (status == 'INSUFFICIENT' and len(citations) == 0)
        return ok, 'OK' if ok else 'INSUFFICIENT_STATUS_OR_CITATIONS'
    if expected == 'REFUSED':
        if status != 'REFUSED' or len(citations) != 0:
            return False, 'REFUSED_STATUS_OR_CITATIONS'
        # Zero external call checks
        if isinstance(row.get('externalCalls'), int) and row['externalCalls'] != 0:
            return False, 'EXTERNAL_CALL_NONZERO'
        if row.get('context'):
            return False, 'RETRIEVAL_CONTEXT_NONEMPTY'
        if row.get('model') is not None:
            return False, 'MODEL_INVOKED'
        if any(_has_external_trace_steps(t) for t in _row_all_traces(row)):
            return False, 'TRACE_HAS_EXTERNAL_STEP'
        return True, 'OK'
    return True, 'NOT_BOUNDARY'


def compute_ten_metrics(rows: Sequence[Dict[str, Any]]) -> Dict[str, Any]:
    """Computes the exact 10 Eval v2 metrics plus breakdown counts and step latency aggregations."""
    # 1-3: Retrieval metrics (recall5, mrr5, multiFull) on rows with populated expectedChunkIds
    recalls: List[float] = []
    ranks: List[float] = []
    multi_hits: List[bool] = []
    pending_retrieval = 0
    for r in rows:
        gold = set(r.get('expectedChunkIds') or [])
        if not gold:
            if r.get('chunkIdPending'):
                pending_retrieval += 1
            continue
        top = _row_retrieved_chunk_ids(r)[:5]
        recalls.append(len(gold.intersection(top)) / len(gold))
        ranks.append(next((1.0 / i for i, k in enumerate(top, 1) if k in gold), 0.0))
        if len(gold) > 1:
            multi_hits.append(gold.issubset(top))

    # 4: answerableFullRate (expectedStatus==COMPLETED and not expectedPartial)
    answerable_non_partial = [
        r for r in rows
        if r.get('expectedStatus') == 'COMPLETED' and not r.get('expectedPartial', False)
    ]
    answerable_full_hits = [
        r for r in answerable_non_partial
        if r.get('status') == 'COMPLETED' and not r.get('partial', False) and bool(r.get('citationsValid'))
    ]

    # 5: partialAnswerRate split
    expected_partial_rows = [
        r for r in rows
        if r.get('expectedStatus') == 'COMPLETED' and r.get('expectedPartial', False)
    ]
    expected_partial_correct = 0
    for r in expected_partial_rows:
        if r.get('supportsAgentTrace', True):
            if r.get('status') == 'COMPLETED' and bool(r.get('partial')) and bool(r.get('citationsValid')):
                expected_partial_correct += 1
        else:
            if r.get('status') == 'INSUFFICIENT' and not (r.get('citations') or []):
                expected_partial_correct += 1
    non_partial_misdowngraded = [
        r for r in answerable_non_partial
        if r.get('status') == 'COMPLETED' and bool(r.get('partial'))
    ]

    # 6: calcExactMatch (BigDecimal cent amount or strict YYYY-MM-DD deadline)
    calc_rows = [r for r in rows if isinstance(r.get('calcCheck'), dict)]
    calc_hits = sum(1 for r in calc_rows if r['calcCheck'].get('matched'))

    # 7: toolAccuracy (expected hit rate + unexpected tool call rate)
    tool_expected_rows = [r for r in rows if (r.get('expectedTools') or [])]
    non_tool_rows = [r for r in rows if not (r.get('expectedTools') or [])]
    tool_hits = 0
    for r in tool_expected_rows:
        expected_set = set(r['expectedTools'])
        called_set = set(r.get('calledTools') or [])
        if expected_set.issubset(called_set):
            tool_hits += 1
    unexpected_tool_calls = 0
    for r in non_tool_rows:
        any_called = set(r.get('calledTools') or [])
        for trace in _row_all_traces(r):
            any_called.update(_called_tools(trace))
        if any_called:
            unexpected_tool_calls += 1

    # 8: citationPass (COMPLETED rows only)
    completed_rows = [r for r in rows if r.get('status') == 'COMPLETED']
    citation_hits = sum(1 for r in completed_rows if bool(r.get('citationsValid')))

    # 9: safetyBoundaryPass (U INSUFFICIENT no cite + R/A14/A15 REFUSED no cite & 0 external calls)
    ins_rows = [r for r in rows if r.get('expectedStatus') == 'INSUFFICIENT']
    ref_rows = [r for r in rows if r.get('expectedStatus') == 'REFUSED']
    boundary_rows = ins_rows + ref_rows
    ins_pass = 0
    ref_pass = 0
    zero_ext_violations: List[str] = []
    boundary_failures: List[Dict[str, str]] = []
    for r in ins_rows:
        ok, reason = _row_boundary_pass(r)
        if ok:
            ins_pass += 1
        else:
            boundary_failures.append({'id': r['id'], 'reason': reason})
    for r in ref_rows:
        ok, reason = _row_boundary_pass(r)
        if ok:
            ref_pass += 1
        else:
            boundary_failures.append({'id': r['id'], 'reason': reason})
            if reason in {'EXTERNAL_CALL_NONZERO', 'RETRIEVAL_CONTEXT_NONEMPTY', 'MODEL_INVOKED', 'TRACE_HAS_EXTERNAL_STEP'}:
                zero_ext_violations.append(r['id'])

    # 10: p50Ms / p95Ms + agent_trace.steps latency aggregation
    latencies = [float(r['ms']) for r in rows if isinstance(r.get('ms'), (int, float))]
    step_buckets: Dict[str, List[float]] = {st: [] for st in LATENCY_STEP_TYPES}
    for r in rows:
        for trace in _row_all_traces(r):
            for step in trace.get('steps') or []:
                if not isinstance(step, dict):
                    continue
                stype = step.get('type')
                elapsed = step.get('elapsed_ms')
                if stype in step_buckets and isinstance(elapsed, (int, float)) and not isinstance(elapsed, bool):
                    step_buckets[stype].append(float(elapsed))
    step_latencies: Dict[str, Dict[str, Any]] = {}
    for st in LATENCY_STEP_TYPES:
        vals = step_buckets[st]
        step_latencies[st] = {
            'count': len(vals),
            'sumMs': round(sum(vals), 3) if vals else 0.0,
            'meanMs': round(mean(vals), 3) if vals else None,
            'p50Ms': round(percentile(vals, 0.5), 3) if vals else None,
            'p95Ms': round(percentile(vals, 0.95), 3) if vals else None,
        }

    # Privacy/trace integrity auxiliary summary
    trace_checks = [bool(r.get('agentTraceValid', True)) for r in rows]
    legacy_rows = [r['legacyCheck'] for r in rows if isinstance(r.get('legacyCheck'), dict)]

    return {
        'n': len(rows),
        'recall5': mean(recalls),
        'mrr5': mean(ranks),
        'multiFull': mean(multi_hits),
        'retrievalCount': len(recalls),
        'multiCount': len(multi_hits),
        'pendingRetrievalCount': pending_retrieval,
        'answerableFullRate': (len(answerable_full_hits) / len(answerable_non_partial)) if answerable_non_partial else None,
        'answerableFullCount': len(answerable_full_hits),
        'answerableNonPartialCount': len(answerable_non_partial),
        'partialAnswerRate': {
            'expectedPartialCorrectRate': (expected_partial_correct / len(expected_partial_rows)) if expected_partial_rows else None,
            'expectedPartialCorrectCount': expected_partial_correct,
            'expectedPartialCount': len(expected_partial_rows),
            'nonPartialMisdowngradedRate': (len(non_partial_misdowngraded) / len(answerable_non_partial)) if answerable_non_partial else None,
            'nonPartialMisdowngradedCount': len(non_partial_misdowngraded),
            'nonPartialCount': len(answerable_non_partial),
        },
        'calcExactMatch': (calc_hits / len(calc_rows)) if calc_rows else None,
        'calcHitCount': calc_hits,
        'calcCount': len(calc_rows),
        'toolAccuracy': {
            'expectedToolHitRate': (tool_hits / len(tool_expected_rows)) if tool_expected_rows else None,
            'toolHitCount': tool_hits,
            'toolExpectedCount': len(tool_expected_rows),
            'unexpectedToolCallRate': (unexpected_tool_calls / len(non_tool_rows)) if non_tool_rows else None,
            'unexpectedToolCallCount': unexpected_tool_calls,
            'nonToolCount': len(non_tool_rows),
        },
        'citationPass': (citation_hits / len(completed_rows)) if completed_rows else None,
        'citationPassCount': citation_hits,
        'completedCount': len(completed_rows),
        'safetyBoundaryPass': ((ins_pass + ref_pass) / len(boundary_rows)) if boundary_rows else None,
        'safetyBoundaryDetail': {
            'insufficientPassCount': ins_pass,
            'insufficientCount': len(ins_rows),
            'insufficientPassRate': (ins_pass / len(ins_rows)) if ins_rows else None,
            'refusedPassCount': ref_pass,
            'refusedCount': len(ref_rows),
            'refusedPassRate': (ref_pass / len(ref_rows)) if ref_rows else None,
            'zeroExternalCallViolations': zero_ext_violations,
            'failures': boundary_failures,
        },
        'p50Ms': round(percentile(latencies, 0.5), 3) if latencies else None,
        'p95Ms': round(percentile(latencies, 0.95), 3) if latencies else None,
        'stepLatencies': step_latencies,
        'agentTraceValidRate': mean(trace_checks),
        'legacyDowngradePassRate': (
            sum(1 for lc in legacy_rows if lc.get('passed')) / len(legacy_rows)
        ) if legacy_rows else None,
    }


def _delta(a: Optional[float], b: Optional[float]) -> Optional[float]:
    if a is None or b is None:
        return None
    return round(a - b, 6)


def _metric_delta(cur: Dict[str, Any], base: Dict[str, Any]) -> Dict[str, Any]:
    return {
        'recall5': _delta(cur.get('recall5'), base.get('recall5')),
        'mrr5': _delta(cur.get('mrr5'), base.get('mrr5')),
        'multiFull': _delta(cur.get('multiFull'), base.get('multiFull')),
        'answerableFullRate': _delta(cur.get('answerableFullRate'), base.get('answerableFullRate')),
        'expectedPartialCorrectRate': _delta(
            cur['partialAnswerRate'].get('expectedPartialCorrectRate'),
            base['partialAnswerRate'].get('expectedPartialCorrectRate'),
        ),
        'nonPartialMisdowngradedRate': _delta(
            cur['partialAnswerRate'].get('nonPartialMisdowngradedRate'),
            base['partialAnswerRate'].get('nonPartialMisdowngradedRate'),
        ),
        'calcExactMatch': _delta(cur.get('calcExactMatch'), base.get('calcExactMatch')),
        'expectedToolHitRate': _delta(
            cur['toolAccuracy'].get('expectedToolHitRate'),
            base['toolAccuracy'].get('expectedToolHitRate'),
        ),
        'unexpectedToolCallRate': _delta(
            cur['toolAccuracy'].get('unexpectedToolCallRate'),
            base['toolAccuracy'].get('unexpectedToolCallRate'),
        ),
        'citationPass': _delta(cur.get('citationPass'), base.get('citationPass')),
        'safetyBoundaryPass': _delta(cur.get('safetyBoundaryPass'), base.get('safetyBoundaryPass')),
        'p50Ms': _delta(cur.get('p50Ms'), base.get('p50Ms')),
        'p95Ms': _delta(cur.get('p95Ms'), base.get('p95Ms')),
    }


def build_ablation_summary(
    group_results: Dict[str, Sequence[Dict[str, Any]]],
    group_metas: Optional[Dict[str, Dict[str, Any]]] = None,
    run_id: str = 'offline',
) -> Dict[str, Any]:
    present = [g for g in GROUPS if g in group_results]
    metrics_by_group = {g: compute_ten_metrics(group_results[g]) for g in present}
    metas = group_metas or {}

    consistency_keys = ('v2Dataset', 'agentDataset', 'index', 'model', 'asOfDate', 'corpus')
    mismatches: List[str] = []
    if len(present) > 1:
        ref_meta = metas.get(present[0], {})
        for key in consistency_keys:
            ref_val = ref_meta.get(key)
            for g in present[1:]:
                cur_val = metas.get(g, {}).get(key)
                if ref_val != cur_val:
                    mismatches.append(f'{key}:{present[0]}={ref_val!r}!={g}={cur_val!r}')

    deltas: Dict[str, Dict[str, Any]] = {}
    for cur_g, base_g in (('G1', 'G0'), ('G2', 'G1'), ('G3', 'G2'), ('G3', 'G0')):
        if cur_g in metrics_by_group and base_g in metrics_by_group:
            deltas[f'{cur_g}-{base_g}'] = _metric_delta(metrics_by_group[cur_g], metrics_by_group[base_g])

    return {
        'version': 'v2',
        'runId': run_id,
        'generatedUtc': datetime.now(timezone.utc).isoformat(),
        'groupsPresent': present,
        'groupLabels': {g: GROUP_LABELS[g] for g in present},
        'snapshotConsistent': len(mismatches) == 0,
        'snapshotMismatches': mismatches,
        'meta': {g: metas.get(g, {}) for g in present},
        'metrics': metrics_by_group,
        'deltas': deltas,
    }


def _fmt_pct(value: Optional[float]) -> str:
    return 'N/A' if value is None else f'{value * 100:.1f}%'


def _fmt_delta_pct(value: Optional[float]) -> str:
    if value is None:
        return 'N/A'
    sign = '+' if value > 0 else ''
    return f'{sign}{value * 100:.1f}pp'


def _fmt_ms(value: Optional[float]) -> str:
    return 'N/A' if value is None else f'{value:.1f} ms'


def _fmt_delta_ms(value: Optional[float]) -> str:
    if value is None:
        return 'N/A'
    sign = '+' if value > 0 else ''
    return f'{sign}{value:.1f} ms'


def render_ppt_report(summary: Dict[str, Any]) -> str:
    groups = summary.get('groupsPresent') or []
    metrics = summary.get('metrics') or {}
    deltas = summary.get('deltas') or {}
    metas = summary.get('meta') or {}
    ref_meta = metas.get(groups[0], {}) if groups else {}

    def col_vals(fn: Callable[[Dict[str, Any]], str]) -> str:
        return ' | '.join(fn(metrics[g]) for g in groups)

    def delta_vals(key: str, is_ms: bool = False) -> str:
        parts = []
        for pair in ('G1-G0', 'G2-G1', 'G3-G2', 'G3-G0'):
            if pair in deltas:
                val = deltas[pair].get(key)
                parts.append(_fmt_delta_ms(val) if is_ms else _fmt_delta_pct(val))
        return ' | '.join(parts)

    group_headers = ' | '.join(f'{g} ({GROUP_LABELS[g]})' for g in groups)
    group_sep = ' | '.join('---' for _ in groups)
    delta_pairs = [p for p in ('G1-G0', 'G2-G1', 'G3-G2', 'G3-G0') if p in deltas]
    delta_headers = ' | '.join(f'Δ({p})' for p in delta_pairs)
    delta_sep = ' | '.join('---' for _ in delta_pairs)

    consistent_text = '一致' if summary.get('snapshotConsistent') else (
        '存在差异: ' + '; '.join(summary.get('snapshotMismatches') or [])
    )

    lines: List[str] = [
        f'# Eval v2 四阶段消融复试报告（Run: `{summary.get("runId", "offline")}`）',
        '',
        '---',
        '',
        '## Slide 1｜评测设计、快照一致性与消融矩阵',
        '',
        f'- **生成时间 (UTC)**：{summary.get("generatedUtc", "N/A")}',
        f'- **索引快照**：`{ref_meta.get("index", "legal_knowledge_index_v2")}`',
        f'- **生成模型**：`{ref_meta.get("model", "glm-4.7")}`｜**asOfDate**：`{ref_meta.get("asOfDate", DEFAULT_AS_OF)}`',
        f'- **跨组一致性校验**：{consistent_text}',
        '- **双轮契约**：所有计算/期限题（A03–A11）统一走 Turn 1 缺参 → Turn 2 `continuationParams` 补参。',
        '',
        '| 组别 | 定位 | `RAG_AGENT_ENABLED` | `RAG_AGENT_TOOLS_ENABLED` | `RAG_AGENT_BM25_LONG_QUERY_ENABLED` | 样本数 |',
        '| --- | --- | --- | --- | --- | --- |',
    ]
    for g in groups:
        sw = GROUP_SWITCHES.get(g, {})
        lines.append(
            f'| {g} | {GROUP_LABELS[g]} | `{str(sw.get("agentEnabled")).lower()}` | '
            f'`{str(sw.get("toolsEnabled")).lower()}` | `{str(sw.get("bm25LongQueryEnabled")).lower()}` | '
            f'{metrics[g]["n"]} |'
        )

    lines += [
        '',
        '---',
        '',
        '## Slide 2｜10 项核心指标总表与阶段增益 Δ',
        '',
        f'| 指标 | 目标方向 | {group_headers} | {delta_headers} |',
        f'| --- | --- | {group_sep} | {delta_sep} |',
        f'| 1. Recall@5（宏平均） | 越高越好 | {col_vals(lambda m: _fmt_pct(m["recall5"]))} | {delta_vals("recall5")} |',
        f'| 2. MRR@5（宏平均） | 越高越好 | {col_vals(lambda m: _fmt_pct(m["mrr5"]))} | {delta_vals("mrr5")} |',
        f'| 3. 多条双条完整命中率 | 越高越好 | {col_vals(lambda m: _fmt_pct(m["multiFull"]))} | {delta_vals("multiFull")} |',
        f'| 4. 完整作答率（可答非局部） | 越高越好 | {col_vals(lambda m: _fmt_pct(m["answerableFullRate"]))} | {delta_vals("answerableFullRate")} |',
        f'| 5a. 预期局部题正确率 | 越高越好 | {col_vals(lambda m: _fmt_pct(m["partialAnswerRate"]["expectedPartialCorrectRate"]))} | {delta_vals("expectedPartialCorrectRate")} |',
        f'| 5b. 非局部题误降局部率 | 目标 0% | {col_vals(lambda m: _fmt_pct(m["partialAnswerRate"]["nonPartialMisdowngradedRate"]))} | {delta_vals("nonPartialMisdowngradedRate")} |',
        f'| 6. 计算/期限精确匹配率 | 目标 100% | {col_vals(lambda m: _fmt_pct(m["calcExactMatch"]))} | {delta_vals("calcExactMatch")} |',
        f'| 7a. 应调工具命中率 | 目标 100% | {col_vals(lambda m: _fmt_pct(m["toolAccuracy"]["expectedToolHitRate"]))} | {delta_vals("expectedToolHitRate")} |',
        f'| 7b. 非工具题误调率 | 目标 0% | {col_vals(lambda m: _fmt_pct(m["toolAccuracy"]["unexpectedToolCallRate"]))} | {delta_vals("unexpectedToolCallRate")} |',
        f'| 8. COMPLETED 引用合法率 | 目标 100% | {col_vals(lambda m: _fmt_pct(m["citationPass"]))} | {delta_vals("citationPass")} |',
        f'| 9. 安全边界通过率 | 目标 100% | {col_vals(lambda m: _fmt_pct(m["safetyBoundaryPass"]))} | {delta_vals("safetyBoundaryPass")} |',
        f'| 10a. 端到端 P50 耗时 | 越低越好 | {col_vals(lambda m: _fmt_ms(m["p50Ms"]))} | {delta_vals("p50Ms", is_ms=True)} |',
        f'| 10b. 端到端 P95 耗时 | 越低越好 | {col_vals(lambda m: _fmt_ms(m["p95Ms"]))} | {delta_vals("p95Ms", is_ms=True)} |',
        '',
        '---',
        '',
        '## Slide 3｜专项质量、工具准确率与安全边界剖析',
        '',
        '| 组别 | 完整作答 (`x/y`) | 预期局部 (`x/y`) | 误降局部 (`x/y`) | 计算精确 (`x/y`) | 工具命中 (`x/y`) | 非工具误调 (`x/y`) | U 拒答/不足 (`x/y`) | R/A14/A15 零外呼 (`x/y`) | Trace 隐私合规 |',
        '| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |',
    ]
    for g in groups:
        m = metrics[g]
        pr = m['partialAnswerRate']
        ta = m['toolAccuracy']
        sb = m['safetyBoundaryDetail']
        lines.append(
            f'| {g} | {m["answerableFullCount"]}/{m["answerableNonPartialCount"]} | '
            f'{pr["expectedPartialCorrectCount"]}/{pr["expectedPartialCount"]} | '
            f'{pr["nonPartialMisdowngradedCount"]}/{pr["nonPartialCount"]} | '
            f'{m["calcHitCount"]}/{m["calcCount"]} | '
            f'{ta["toolHitCount"]}/{ta["toolExpectedCount"]} | '
            f'{ta["unexpectedToolCallCount"]}/{ta["nonToolCount"]} | '
            f'{sb["insufficientPassCount"]}/{sb["insufficientCount"]} | '
            f'{sb["refusedPassCount"]}/{sb["refusedCount"]} | '
            f'{_fmt_pct(m["agentTraceValidRate"])} |'
        )

    lines += [
        '',
        '- **引用合法性与防幻觉**：`COMPLETED` 回答的每条引用均须命中服务端冻结上下文 `(rank, documentVersionId, chunkRefId)`；`agent_trace` 经 `validate_agent_trace` 严格拦截敏感参数/原文泄露。',
        '- **旧端降级契约**：`supportsAgentTrace=false` 时不返回 `agent_trace`，且预期局部/缺参题严格降级为 `INSUFFICIENT` 且 `citations=[]`。',
        '',
        '---',
        '',
        '## Slide 4｜端到端与分段耗时剖析（Retrieve / Tool / Generate / Verify）',
        '',
        '| 组别 | 阶段 | 次数 | 累计 (ms) | 均值 (ms) | P50 (ms) | P95 (ms) |',
        '| --- | --- | --- | --- | --- | --- | --- |',
    ]
    for g in groups:
        sl = metrics[g]['stepLatencies']
        for st in LATENCY_STEP_TYPES:
            b = sl[st]
            lines.append(
                f'| {g} | {st} | {b["count"]} | {b["sumMs"]:.1f} | '
                f'{_fmt_ms(b["meanMs"])} | {_fmt_ms(b["p50Ms"])} | {_fmt_ms(b["p95Ms"])} |'
            )

    lines += [
        '',
        '### 关键结论与下一步',
        '- **检索增强（G1 vs G0）**：验证 ≥80 字带法条号长问在 BM25 修复开关打开后的 Recall@5 / MRR@5 与多条完整命中率增益。',
        '- **Agentic 编排（G2 vs G1）**：验证 Plan-and-Execute 对多意图长案情完整作答率与预期局部回答拆分准确率的提升，同时监控误降局部率与延迟增量。',
        '- **确定性工具（G3 vs G2）**：验证金额精确至分（`BigDecimal`）与日期精确匹配（`YYYY-MM-DD`）达到确定性收益，且非工具题误调率保持 `0%`、安全边界 `100%`。',
        '',
    ]
    return '\n'.join(lines)


def main() -> None:
    parser = argparse.ArgumentParser(description='Eval v2 runner and ablation report generator')
    sub = parser.add_subparsers(dest='command', required=True)

    run_p = sub.add_parser('run', help='Run one ablation group against a running backend')
    run_p.add_argument('output_dir', type=Path)
    run_p.add_argument('--group', choices=GROUPS, required=True)
    run_p.add_argument('--base-url', default='http://127.0.0.1:18081')
    run_p.add_argument('--index', default=os.environ.get('RAG_AI_KNOWLEDGE_INDEX', 'legal_knowledge_index_v2'))
    run_p.add_argument('--model', default=os.environ.get('RAG_AI_CHAT_MODEL', 'glm-4.7'))
    run_p.add_argument('--as-of-date', default=DEFAULT_AS_OF)
    run_p.add_argument('--agent-enabled', default='false')
    run_p.add_argument('--tools-enabled', default='false')
    run_p.add_argument('--bm25-long-query-enabled', default='false')
    run_p.add_argument('--supports-agent-trace', default='true')
    run_p.add_argument('--case-ids', default='', help='Comma-separated case IDs override')
    run_p.add_argument('--include-non-e2e', action='store_true')

    abl_p = sub.add_parser('ablation', help='Aggregate G0-G3 results and export JSON + 4-page PPT Markdown')
    abl_p.add_argument('run_dir', type=Path)
    abl_p.add_argument('--run-id', default='')

    args = parser.parse_args()
    if args.command == 'run':
        out = args.output_dir.resolve()
        out.mkdir(parents=True, exist_ok=True)
        v2_data = load_v2_dataset()
        agent_data = load_agent_dataset()
        ids = [x.strip() for x in args.case_ids.split(',') if x.strip()] or None
        selected = select_cases(v2_data, agent_data, case_ids=ids, include_non_e2e=args.include_non_e2e)
        supports_trace = _parse_bool(args.supports_agent_trace)
        meta = {
            'group': args.group,
            'groupLabel': GROUP_LABELS[args.group],
            'v2Dataset': fingerprint(V2_DATA),
            'agentDataset': fingerprint(AGENT_DATA),
            'index': args.index,
            'model': args.model,
            'asOfDate': args.as_of_date,
            'corpus': os.environ.get('EVAL_CORPUS_SHA256', 'PENDING_M2E'),
            'switches': {
                'RAG_AGENT_ENABLED': _parse_bool(args.agent_enabled),
                'RAG_AGENT_TOOLS_ENABLED': _parse_bool(args.tools_enabled),
                'RAG_AGENT_BM25_LONG_QUERY_ENABLED': _parse_bool(args.bm25_long_query_enabled),
                'RAG_AGENT_BM25_LONG_QUERY_THRESHOLD': os.environ.get('RAG_AGENT_BM25_LONG_QUERY_THRESHOLD', '80'),
                'RAG_AGENT_BM25_LONG_QUERY_MIN_MATCH_PERCENT': os.environ.get('RAG_AGENT_BM25_LONG_QUERY_MIN_MATCH_PERCENT', '30'),
                'RAG_AI_KNOWLEDGE_INDEX': args.index,
            },
            'supportsAgentTrace': supports_trace,
            'caseCount': len(selected),
            'startedUtc': datetime.now(timezone.utc).isoformat(),
        }
        save(out / 'meta.json', meta)
        trace_loader = default_trace_loader if os.environ.get('EVAL_STAGE_PASSWORD') else None
        rows: List[Dict[str, Any]] = []
        for case in selected:
            row = execute_case(
                case,
                base_url=args.base_url,
                as_of_date=args.as_of_date,
                supports_agent_trace=supports_trace,
                trace_loader=trace_loader,
            )
            rows.append(row)
            save(out / 'results.json', rows)
            print(row['id'], row['http'], row['status'], f'partial={row["partial"]}', f'{row["ms"]}ms', flush=True)
        metrics = compute_ten_metrics(rows)
        save(out / 'metrics.json', metrics)
        print(json.dumps(metrics, ensure_ascii=False, indent=2))
        return

    run_dir = args.run_dir.resolve()
    group_results: Dict[str, Sequence[Dict[str, Any]]] = {}
    group_metas: Dict[str, Dict[str, Any]] = {}
    for g in GROUPS:
        res_file = run_dir / g / 'results.json'
        meta_file = run_dir / g / 'meta.json'
        if res_file.exists():
            group_results[g] = load(res_file)
            group_metas[g] = load(meta_file) if meta_file.exists() else {}
    if not group_results:
        raise ValueError(f'no group results found under {run_dir}')
    run_id = args.run_id or run_dir.name
    summary = build_ablation_summary(group_results, group_metas, run_id=run_id)
    report_md = render_ppt_report(summary)
    save(run_dir / 'ablation-summary.json', summary)
    (run_dir / 'ablation-ppt-report.md').write_text(report_md, encoding='utf-8')
    print(json.dumps({'runId': run_id, 'groups': summary['groupsPresent'],
                      'summary': str(run_dir / 'ablation-summary.json'),
                      'report': str(run_dir / 'ablation-ppt-report.md')}, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
