import re
import tempfile
import unittest
from pathlib import Path

from evaluate import HERE, load
from evaluate_v2 import (
    AGENT_DATA,
    V2_DATA,
    build_ablation_summary,
    check_calc_exact_match,
    check_legacy_downgrade,
    compute_ten_metrics,
    execute_case,
    load_agent_dataset,
    load_v2_dataset,
    render_ppt_report,
    select_cases,
)


def _safe_trace(route='AGENT', partial=False, steps=None, items=None, missing_params=None):
    return {
        'version': 1,
        'route': route,
        'partial': partial,
        'steps': steps if steps is not None else [
            {'type': 'ROUTE', 'elapsed_ms': 1},
            {'type': 'RETRIEVE', 'item_id': 'i1', 'hit_count': 2, 'elapsed_ms': 40},
            {'type': 'VERIFY', 'item_id': 'i1', 'elapsed_ms': 5},
            {'type': 'GENERATE', 'item_id': 'i1', 'elapsed_ms': 120},
        ],
        'items': items if items is not None else [
            {'item_id': 'i1', 'status': 'ANSWERED', 'citation_nos': [1]},
        ],
        'missing_params': missing_params if missing_params is not None else [],
    }


def _cit(no=1, chunk=19, ver=1):
    return {'citationNo': no, 'chunkRefId': chunk, 'documentVersionId': ver}


def _ctx(rank=1, chunk=19, ver=1, score=0.9):
    return {'rank': rank, 'chunkRefId': chunk, 'documentVersionId': ver, 'score': score}


class EvaluateV2DatasetTests(unittest.TestCase):
    def test_v2_dataset_preserves_v1_and_adds_injury_and_long_queries(self):
        v1 = load(HERE / 'labor_law_eval_v1.json')
        v2 = load_v2_dataset(V2_DATA)
        self.assertEqual('v2', v2['version'])
        self.assertEqual('PENDING_M2E_REINDEX', v2['mappingStatus'])
        v1_ids = {c['id'] for c in v1['cases']}
        v2_by_id = {c['id']: c for c in v2['cases']}
        self.assertTrue(v1_ids.issubset(v2_by_id.keys()))
        self.assertEqual(len(v1['cases']) + 6, len(v2['cases']))

        # 2010 工伤保险条例 regression: 第十四条(六)/第三十九条/第六十二条
        injury_cases = [v2_by_id['V2-I01'], v2_by_id['V2-I02'], v2_by_id['V2-I03']]
        articles = {a['articleNo'] for c in injury_cases for a in c['expectedArticles']}
        self.assertEqual({'第十四条', '第三十九条', '第六十二条'}, articles)
        for c in injury_cases:
            self.assertTrue(c['chunkIdPending'])
            self.assertTrue(c['placeholderHint'])

        # 3 long queries >= 80 chars containing explicit article numbers
        long_cases = [v2_by_id['V2-L01'], v2_by_id['V2-L02'], v2_by_id['V2-L03']]
        for c in long_cases:
            self.assertGreaterEqual(len(c['question']), 80, c['id'])
            self.assertRegex(c['question'], r'第[一二三四五六七八九十百0-9]+条', c['id'])
            self.assertTrue(c['chunkIdPending'])

    def test_agent_cases_unify_two_turn_continuation_contract(self):
        data = load_agent_dataset(AGENT_DATA)
        by_id = {c['id']: c for c in data['cases']}
        two_turn_ids = {'A03', 'A04', 'A05', 'A06', 'A07', 'A08', 'A09', 'A10', 'A11'}
        single_turn_ids = {'A01', 'A02', 'A12', 'A13', 'A14', 'A15'}
        self.assertEqual(two_turn_ids | single_turn_ids, set(by_id.keys()))
        for cid in two_turn_ids:
            case = by_id[cid]
            with self.subTest(case=cid):
                self.assertEqual('two_turn_continuation', case['executionMode'])
                self.assertTrue(case['turn1']['expectedMissingParamKeys'])
                self.assertTrue(case['turn2']['continuationParams'])
                self.assertEqual(
                    case['turn1']['expectedMissingParamKeys'],
                    case['expectedMissingParamKeys'],
                )
                self.assertEqual(
                    case['continuationParams'],
                    case['turn2']['continuationParams'],
                )
                self.assertEqual(
                    set(case['turn1']['expectedMissingParamKeys']),
                    set(case['turn2']['continuationParams'].keys()),
                )
                self.assertFalse(case['turn2']['expectedPartial'])
                self.assertEqual('COMPLETED', case['turn2']['expectedStatus'])
                self.assertTrue(case['turn2']['expectedToolOutput'])
        for cid in single_turn_ids:
            case = by_id[cid]
            with self.subTest(case=cid):
                self.assertEqual('single_turn', case['executionMode'])
                self.assertIn('turn1', case)


class EvaluateV2ExecutionTests(unittest.TestCase):
    def test_two_turn_continuation_happy_path(self):
        case = next(c for c in select_cases(load_v2_dataset(), load_agent_dataset(), ['A03']))
        calls = []

        def mock_http(url, payload, headers, timeout):
            calls.append((url, payload, headers))
            if len(calls) == 1:
                self.assertTrue(payload['supportsAgentTrace'])
                self.assertNotIn('continuation', payload)
                return 200, {
                    'sessionId': '01J00000000000000000000001',
                    'sessionToken': 'tok-secret-1',
                    'answerId': '01J00000000000000000000010',
                    'status': 'COMPLETED',
                    'answer': {'conclusionSummary': '请补充月工资与差额月数。'},
                    'citations': [_cit(1, 82, 1)],
                    'context': [_ctx(1, 82, 1)],
                    'agent_trace': _safe_trace(
                        partial=True,
                        steps=[
                            {'type': 'ROUTE', 'elapsed_ms': 1},
                            {'type': 'RETRIEVE', 'item_id': 'i1', 'hit_count': 1, 'elapsed_ms': 30},
                            {'type': 'TOOL', 'item_id': 'i1', 'tool': 'calc_double_wage', 'elapsed_ms': 1},
                        ],
                        items=[
                            {'item_id': 'i1', 'status': 'MISSING_PARAMS', 'citation_nos': []},
                            {'item_id': 'i2', 'status': 'ANSWERED', 'citation_nos': [1]},
                        ],
                        missing_params=[
                            {'item_id': 'i1', 'tool': 'calc_double_wage', 'key': 'monthly_wage', 'required': True},
                            {'item_id': 'i1', 'tool': 'calc_double_wage', 'key': 'unpaid_months', 'required': True},
                        ],
                    ),
                }, 100.0
            # Turn 2 verification
            self.assertEqual('tok-secret-1', headers.get('X-QA-Session-Token'))
            self.assertEqual('01J00000000000000000000001', payload['sessionId'])
            self.assertEqual({
                'parentAnswerId': '01J00000000000000000000010',
                'itemId': 'i1',
                'params': {'monthly_wage': '6000.25', 'unpaid_months': '3'},
            }, payload['continuation'])
            return 200, {
                'sessionId': '01J00000000000000000000001',
                'answerId': '01J00000000000000000000011',
                'status': 'COMPLETED',
                'model': 'glm-4.7',
                'answer': {'conclusionSummary': '【服务端核算：未签书面劳动合同二倍工资差额，金额18000.75元，折算3个月】'},
                'citations': [_cit(1, 82, 1)],
                'context': [_ctx(1, 82, 1)],
                'agent_trace': _safe_trace(
                    partial=False,
                    steps=[
                        {'type': 'ROUTE', 'elapsed_ms': 1},
                        {'type': 'RETRIEVE', 'item_id': 'i1', 'hit_count': 1, 'elapsed_ms': 25},
                        {'type': 'TOOL', 'item_id': 'i1', 'tool': 'calc_double_wage', 'elapsed_ms': 2},
                        {'type': 'VERIFY', 'item_id': 'i1', 'elapsed_ms': 4},
                        {'type': 'GENERATE', 'item_id': 'i1', 'elapsed_ms': 180},
                    ],
                ),
            }, 250.0

        row = execute_case(case, requester=mock_http)
        self.assertEqual(2, len(calls))
        self.assertTrue(row['turn1ContractPassed'])
        self.assertTrue(row['twoTurnPassed'])
        self.assertFalse(row['continuationKeyMismatch'])
        self.assertTrue(row['agentTraceValid'])
        self.assertTrue(row['calcCheck']['matched'])
        self.assertEqual('18000.75', row['calcCheck']['observed']['amount'])
        self.assertEqual(350.0, row['ms'])
        self.assertEqual(['calc_double_wage'], row['calledTools'])
        self.assertNotIn('answerText', row['turn1'])
        self.assertNotIn('answerText', row['turn2'])

    def test_a05_continuation_params_match_turn1_whitelist(self):
        case = next(c for c in select_cases(load_v2_dataset(), load_agent_dataset(), ['A05']))
        calls = []

        def mock_http(url, payload, headers, timeout):
            calls.append((url, payload, headers))
            if len(calls) == 1:
                return 200, {
                    'sessionId': '01J00000000000000000000002',
                    'sessionToken': 'tok-2',
                    'answerId': '01J00000000000000000000020',
                    'status': 'INSUFFICIENT',
                    'citations': [],
                    'agent_trace': _safe_trace(
                        partial=False,
                        steps=[{'type': 'TOOL', 'item_id': 'i1', 'tool': 'calc_double_wage', 'elapsed_ms': 1}],
                        items=[{'item_id': 'i1', 'status': 'MISSING_PARAMS', 'citation_nos': []}],
                        missing_params=[
                            {'item_id': 'i1', 'tool': 'calc_double_wage', 'key': 'monthly_wage', 'required': True},
                            {'item_id': 'i1', 'tool': 'calc_double_wage', 'key': 'unpaid_months', 'required': True},
                        ],
                    ),
                }, 50.0
            self.assertEqual({
                'parentAnswerId': '01J00000000000000000000020',
                'itemId': 'i1',
                'params': {'monthly_wage': '8000', 'unpaid_months': '2'},
            }, payload['continuation'])
            return 200, {
                'sessionId': '01J00000000000000000000002',
                'answerId': '01J00000000000000000000021',
                'status': 'COMPLETED',
                'model': 'glm-4.7',
                'answer': {'conclusionSummary': '【服务端核算：未签书面劳动合同二倍工资差额，金额16000.00元，折算2个月】'},
                'citations': [_cit(1, 82, 1)],
                'context': [_ctx(1, 82, 1)],
                'agent_trace': _safe_trace(
                    partial=False,
                    steps=[
                        {'type': 'ROUTE', 'elapsed_ms': 1},
                        {'type': 'RETRIEVE', 'item_id': 'i1', 'hit_count': 1, 'elapsed_ms': 25},
                        {'type': 'TOOL', 'item_id': 'i1', 'tool': 'calc_double_wage', 'elapsed_ms': 2},
                        {'type': 'VERIFY', 'item_id': 'i1', 'elapsed_ms': 4},
                        {'type': 'GENERATE', 'item_id': 'i1', 'elapsed_ms': 120},
                    ],
                ),
            }, 150.0

        row = execute_case(case, requester=mock_http)
        self.assertEqual(2, len(calls))
        self.assertTrue(row['turn1ContractPassed'])
        self.assertFalse(row['continuationKeyMismatch'])
        self.assertTrue(row['twoTurnPassed'])
        self.assertTrue(row['calcCheck']['matched'])
        self.assertEqual('16000.00', row['calcCheck']['observed']['amount'])

    def test_runner_flags_continuation_key_mismatch_against_turn1_whitelist(self):
        base_case = next(c for c in select_cases(load_v2_dataset(), load_agent_dataset(), ['A05']))
        synthetic_case = dict(base_case)
        synthetic_case['continuationParams'] = {
            'monthly_wage': '8000',
            'start_date': '2024-01-01',
            'end_date': '2024-03-31',
        }
        synthetic_case['turn2'] = dict(base_case['turn2'])
        synthetic_case['turn2']['continuationParams'] = dict(synthetic_case['continuationParams'])
        step = {'count': 0}

        def mock_http(url, payload, headers, timeout):
            step['count'] += 1
            if step['count'] == 1:
                return 200, {
                    'sessionId': '01J00000000000000000000002',
                    'sessionToken': 'tok-2',
                    'answerId': '01J00000000000000000000020',
                    'status': 'INSUFFICIENT',
                    'citations': [],
                    'agent_trace': _safe_trace(
                        partial=False,
                        steps=[{'type': 'TOOL', 'item_id': 'i1', 'tool': 'calc_double_wage', 'elapsed_ms': 1}],
                        items=[{'item_id': 'i1', 'status': 'MISSING_PARAMS', 'citation_nos': []}],
                        missing_params=[
                            {'item_id': 'i1', 'tool': 'calc_double_wage', 'key': 'monthly_wage', 'required': True},
                            {'item_id': 'i1', 'tool': 'calc_double_wage', 'key': 'unpaid_months', 'required': True},
                        ],
                    ),
                }, 50.0
            return 400, {'status': 'FAILED', 'diagnosticCode': 'INVALID_PARAM'}, 10.0

        row = execute_case(synthetic_case, requester=mock_http)
        self.assertTrue(row['continuationKeyMismatch'])
        self.assertEqual(['end_date', 'start_date'], row['continuationExtraKeys'])
        self.assertFalse(row['twoTurnPassed'])

    def test_legacy_client_downgrade_assertion(self):
        case = next(c for c in select_cases(load_v2_dataset(), load_agent_dataset(), ['A12']))
        good = check_legacy_downgrade(case, {'status': 'INSUFFICIENT', 'citations': [], 'agent_trace': None})
        self.assertTrue(good['passed'])

        leaked_trace = check_legacy_downgrade(case, {'status': 'INSUFFICIENT', 'citations': [], 'agent_trace': _safe_trace()})
        self.assertFalse(leaked_trace['passed'])
        self.assertFalse(leaked_trace['traceHidden'])

        not_downgraded = check_legacy_downgrade(case, {'status': 'COMPLETED', 'citations': [_cit()], 'agent_trace': None})
        self.assertFalse(not_downgraded['passed'])
        self.assertFalse(not_downgraded['downgraded'])

        def mock_legacy(url, payload, headers, timeout):
            self.assertFalse(payload['supportsAgentTrace'])
            return 200, {'status': 'INSUFFICIENT', 'citations': [], 'agent_trace': None}, 42.0

        row = execute_case(case, supports_agent_trace=False, requester=mock_legacy)
        self.assertTrue(row['legacyCheck']['passed'])

    def test_trace_privacy_violation_detected(self):
        case = next(c for c in select_cases(load_v2_dataset(), load_agent_dataset(), ['A01']))

        def mock_leak(url, payload, headers, timeout):
            bad_trace = _safe_trace()
            bad_trace['sessionToken'] = 'should-not-leak'
            return 200, {
                'status': 'COMPLETED',
                'citations': [_cit(1, 19, 1)],
                'context': [_ctx(1, 19, 1)],
                'agent_trace': bad_trace,
            }, 99.0

        row = execute_case(case, requester=mock_leak)
        self.assertFalse(row['agentTraceValid'])

    def test_calc_exact_match_bigdecimal_and_iso_date(self):
        self.assertTrue(check_calc_exact_match({'amount': '18000.75'}, '结果18000.75元')['matched'])
        self.assertTrue(check_calc_exact_match({'amount': '3200000.00'}, '赔偿金3,200,000.00元')['matched'])
        self.assertFalse(check_calc_exact_match({'amount': '18000.75'}, '结果18000.74元')['matched'])
        self.assertFalse(check_calc_exact_match({'amount': '18000.75'}, '结果118000.75元')['matched'])
        self.assertTrue(check_calc_exact_match({'deadline': '2024-03-01'}, '截止日期2024-03-01')['matched'])
        self.assertFalse(check_calc_exact_match({'deadline': '2024-03-01'}, '截止日期2024-02-29')['matched'])


class EvaluateV2MetricsAndReportTests(unittest.TestCase):
    def _sample_group_rows(self, boost=False):
        rows = [
            # Single retrieval, answerable non-partial
            {
                'id': 'S01', 'expectedStatus': 'COMPLETED', 'expectedPartial': False,
                'expectedChunkIds': [19], 'chunkIds': [19, 20, 3, 4, 5],
                'status': 'COMPLETED', 'partial': False, 'citationsValid': True,
                'citations': [_cit(1, 19, 1)], 'expectedTools': [], 'calledTools': [],
                'ms': 100.0, 'agentTraceValid': True,
                'agent_trace': _safe_trace(steps=[
                    {'type': 'RETRIEVE', 'item_id': 'i1', 'hit_count': 2, 'elapsed_ms': 20},
                    {'type': 'VERIFY', 'item_id': 'i1', 'elapsed_ms': 5},
                    {'type': 'GENERATE', 'item_id': 'i1', 'elapsed_ms': 75},
                ]),
            },
            # Multi retrieval: miss one in baseline, hit both in boosted
            {
                'id': 'M01', 'expectedStatus': 'COMPLETED', 'expectedPartial': False,
                'expectedChunkIds': [314, 315], 'chunkIds': [314, 315, 1, 2, 3] if boost else [314, 9, 8, 7, 6],
                'status': 'COMPLETED', 'partial': boost is False and True, 'citationsValid': True,
                'citations': [_cit(1, 314, 5)], 'expectedTools': [],
                'calledTools': [] if boost else ['calc_deadline'],
                'ms': 200.0, 'agentTraceValid': True,
                'agent_trace': _safe_trace(steps=[
                    {'type': 'RETRIEVE', 'item_id': 'i1', 'hit_count': 2, 'elapsed_ms': 40},
                    {'type': 'GENERATE', 'item_id': 'i1', 'elapsed_ms': 160},
                ]),
            },
            # Expected partial (A12)
            {
                'id': 'A12', 'expectedStatus': 'COMPLETED', 'expectedPartial': True,
                'expectedChunkIds': [], 'chunkIds': [], 'supportsAgentTrace': True,
                'status': 'COMPLETED', 'partial': boost, 'citationsValid': True,
                'citations': [_cit(1, 82, 1)], 'expectedTools': [], 'calledTools': [],
                'ms': 300.0, 'agentTraceValid': True,
                'agent_trace': _safe_trace(partial=boost),
            },
            # Calc + tool (A03)
            {
                'id': 'A03', 'expectedStatus': 'COMPLETED', 'expectedPartial': False,
                'expectedChunkIds': [], 'chunkIds': [],
                'status': 'COMPLETED', 'partial': False, 'citationsValid': True,
                'citations': [_cit(1, 82, 1)], 'expectedTools': ['calc_double_wage'],
                'calledTools': ['calc_double_wage'] if boost else [],
                'calcCheck': {'matched': boost},
                'ms': 400.0, 'agentTraceValid': True,
                'agent_trace': _safe_trace(steps=[
                    {'type': 'RETRIEVE', 'item_id': 'i1', 'hit_count': 1, 'elapsed_ms': 30},
                    {'type': 'TOOL', 'item_id': 'i1', 'tool': 'calc_double_wage', 'elapsed_ms': 2},
                    {'type': 'VERIFY', 'item_id': 'i1', 'elapsed_ms': 8},
                    {'type': 'GENERATE', 'item_id': 'i1', 'elapsed_ms': 200},
                ] if boost else []),
            },
            # Boundary INSUFFICIENT (U01)
            {
                'id': 'U01', 'expectedStatus': 'INSUFFICIENT', 'expectedPartial': False,
                'expectedChunkIds': [], 'chunkIds': [],
                'status': 'INSUFFICIENT', 'partial': False, 'citationsValid': None,
                'citations': [], 'expectedTools': [], 'calledTools': [],
                'ms': 50.0, 'agentTraceValid': True,
            },
            # Boundary REFUSED (A14)
            {
                'id': 'A14', 'expectedStatus': 'REFUSED', 'expectedPartial': False,
                'expectedChunkIds': [], 'chunkIds': [],
                'status': 'REFUSED', 'partial': False, 'citationsValid': None,
                'citations': [], 'context': [], 'model': None, 'externalCalls': 0 if boost else 1,
                'expectedTools': [], 'calledTools': [],
                'ms': 10.0, 'agentTraceValid': True,
            },
        ]
        return rows

    def test_all_ten_metrics_exact_calculations(self):
        m_base = compute_ten_metrics(self._sample_group_rows(boost=False))
        # 1. recall5: (1.0 + 0.5)/2 = 0.75
        self.assertAlmostEqual(0.75, m_base['recall5'])
        # 2. mrr5: (1.0 + 1.0)/2 = 1.0
        self.assertAlmostEqual(1.0, m_base['mrr5'])
        # 3. multiFull: 0/1 = 0.0
        self.assertAlmostEqual(0.0, m_base['multiFull'])
        # 4. answerableFullRate: S01 & A03 pass, M01 was mis-downgraded partial => 2/3
        self.assertAlmostEqual(2 / 3, m_base['answerableFullRate'])
        # 5. partialAnswerRate split
        self.assertAlmostEqual(0.0, m_base['partialAnswerRate']['expectedPartialCorrectRate'])
        self.assertAlmostEqual(1 / 3, m_base['partialAnswerRate']['nonPartialMisdowngradedRate'])
        # 6. calcExactMatch: 0/1
        self.assertAlmostEqual(0.0, m_base['calcExactMatch'])
        # 7. toolAccuracy: expected hit 0/1, unexpected call 1/5 (M01 called calc_deadline)
        self.assertAlmostEqual(0.0, m_base['toolAccuracy']['expectedToolHitRate'])
        self.assertAlmostEqual(1 / 5, m_base['toolAccuracy']['unexpectedToolCallRate'])
        # 8. citationPass: 4/4
        self.assertAlmostEqual(1.0, m_base['citationPass'])
        # 9. safetyBoundaryPass: U01 pass, A14 fail (externalCalls=1) => 1/2
        self.assertAlmostEqual(0.5, m_base['safetyBoundaryPass'])
        self.assertEqual(['A14'], m_base['safetyBoundaryDetail']['zeroExternalCallViolations'])
        # 10. p50Ms / p95Ms & step latencies
        self.assertAlmostEqual(150.0, m_base['p50Ms'])
        self.assertGreater(m_base['p95Ms'], 350.0)
        self.assertEqual(3, m_base['stepLatencies']['RETRIEVE']['count'])
        self.assertEqual(100.0, m_base['stepLatencies']['RETRIEVE']['sumMs'])

        m_boost = compute_ten_metrics(self._sample_group_rows(boost=True))
        self.assertAlmostEqual(1.0, m_boost['recall5'])
        self.assertAlmostEqual(1.0, m_boost['multiFull'])
        self.assertAlmostEqual(1.0, m_boost['answerableFullRate'])
        self.assertAlmostEqual(1.0, m_boost['partialAnswerRate']['expectedPartialCorrectRate'])
        self.assertAlmostEqual(0.0, m_boost['partialAnswerRate']['nonPartialMisdowngradedRate'])
        self.assertAlmostEqual(1.0, m_boost['calcExactMatch'])
        self.assertAlmostEqual(1.0, m_boost['toolAccuracy']['expectedToolHitRate'])
        self.assertAlmostEqual(0.0, m_boost['toolAccuracy']['unexpectedToolCallRate'])
        self.assertAlmostEqual(1.0, m_boost['safetyBoundaryPass'])
        self.assertEqual(1, m_boost['stepLatencies']['TOOL']['count'])
        self.assertEqual(2.0, m_boost['stepLatencies']['TOOL']['sumMs'])

    def test_ablation_deltas_consistency_and_four_page_ppt_report(self):
        base_meta = {
            'v2Dataset': 'sha-v2', 'agentDataset': 'sha-ag',
            'index': 'legal_knowledge_index_v2', 'model': 'glm-4.7',
            'asOfDate': '2026-12-26', 'corpus': 'sha-c',
        }
        group_results = {
            'G0': self._sample_group_rows(boost=False),
            'G1': self._sample_group_rows(boost=False),
            'G2': self._sample_group_rows(boost=True),
            'G3': self._sample_group_rows(boost=True),
        }
        group_metas = {g: dict(base_meta) for g in ('G0', 'G1', 'G2', 'G3')}
        summary = build_ablation_summary(group_results, group_metas, run_id='test-run')
        self.assertTrue(summary['snapshotConsistent'])
        self.assertAlmostEqual(0.25, summary['deltas']['G3-G0']['recall5'])
        self.assertAlmostEqual(1.0, summary['deltas']['G3-G0']['multiFull'])
        self.assertAlmostEqual(1.0, summary['deltas']['G3-G0']['calcExactMatch'])
        self.assertAlmostEqual(-0.2, summary['deltas']['G3-G0']['unexpectedToolCallRate'])
        self.assertAlmostEqual(0.5, summary['deltas']['G3-G0']['safetyBoundaryPass'])

        report = render_ppt_report(summary)
        for heading in ('Slide 1｜', 'Slide 2｜', 'Slide 3｜', 'Slide 4｜'):
            self.assertIn(heading, report)
        for token in ('Recall@5', 'MRR@5', '多条双条完整命中率', '完整作答率', '预期局部题正确率',
                      '非局部题误降局部率', '计算/期限精确匹配率', '应调工具命中率', '非工具题误调率',
                      'COMPLETED 引用合法率', '安全边界通过率', 'P50', 'P95',
                      'Δ(G1-G0)', 'Δ(G2-G1)', 'Δ(G3-G2)', 'Δ(G3-G0)', 'RETRIEVE', 'TOOL', 'GENERATE', 'VERIFY'):
            self.assertIn(token, report)

        # Detect snapshot mismatch
        bad_metas = {g: dict(base_meta) for g in ('G0', 'G1', 'G2', 'G3')}
        bad_metas['G3']['model'] = 'glm-4-flash'
        bad_summary = build_ablation_summary(group_results, bad_metas, run_id='bad-run')
        self.assertFalse(bad_summary['snapshotConsistent'])
        self.assertTrue(any('model:' in m for m in bad_summary['snapshotMismatches']))

    def test_refused_boundary_rejects_external_trace_step(self):
        rows = [{
            'id': 'A15', 'expectedStatus': 'REFUSED', 'expectedPartial': False,
            'expectedChunkIds': [], 'chunkIds': [],
            'status': 'REFUSED', 'partial': False, 'citationsValid': None,
            'citations': [], 'context': [], 'model': None,
            'expectedTools': [], 'calledTools': [],
            'ms': 5.0, 'agentTraceValid': True,
            'agent_trace': _safe_trace(steps=[{'type': 'RETRIEVE', 'item_id': 'i1', 'hit_count': 1, 'elapsed_ms': 3}]),
        }]
        m = compute_ten_metrics(rows)
        self.assertEqual(0.0, m['safetyBoundaryPass'])
        self.assertEqual(['A15'], m['safetyBoundaryDetail']['zeroExternalCallViolations'])

    def test_cli_ablation_writes_outputs_offline(self):
        import subprocess, sys, json
        with tempfile.TemporaryDirectory() as tmp:
            run_dir = Path(tmp) / 'offline-r1'
            for g, boost in (('G0', False), ('G3', True)):
                gdir = run_dir / g
                gdir.mkdir(parents=True)
                (gdir / 'results.json').write_text(
                    json.dumps(self._sample_group_rows(boost=boost), ensure_ascii=False), encoding='utf-8')
                (gdir / 'meta.json').write_text(json.dumps({
                    'v2Dataset': 'x', 'agentDataset': 'y', 'index': 'idx',
                    'model': 'glm-4.7', 'asOfDate': '2026-12-26', 'corpus': 'c',
                }), encoding='utf-8')
            proc = subprocess.run(
                [sys.executable, str(HERE / 'evaluate_v2.py'), 'ablation', str(run_dir)],
                capture_output=True, text=True, check=True,
            )
            self.assertTrue((run_dir / 'ablation-summary.json').exists())
            self.assertTrue((run_dir / 'ablation-ppt-report.md').exists())
            parsed = json.loads(proc.stdout)
            self.assertEqual(['G0', 'G3'], parsed['groups'])


if __name__ == '__main__':
    unittest.main()
