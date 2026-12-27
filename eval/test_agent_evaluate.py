import json
import unittest
from pathlib import Path

from evaluate import HERE, load_questions, validate_agent_trace

AGENT_DATA = HERE / 'agent_cases.json'
ALLOWED_STATUSES = {'COMPLETED', 'INSUFFICIENT', 'REFUSED', 'FAILED', 'GENERATING'}
ALLOWED_TOOLS = {'calc_double_wage', 'calc_severance', 'calc_deadline'}
ALLOWED_ROUTES = {'FAST_PATH', 'AGENT', 'REFUSED_BEFORE_ROUTER'}


class AgentEvalTests(unittest.TestCase):
    def setUp(self):
        self.payload = json.loads(AGENT_DATA.read_text(encoding='utf-8'))
        self.cases = self.payload['cases']

    def test_dataset_metadata_and_size(self):
        self.assertEqual('v2-skeleton', self.payload['version'])
        self.assertGreaterEqual(len(self.cases), 12)
        self.assertLessEqual(len(self.cases), 20)
        self.assertEqual(len(self.cases), len({c['id'] for c in self.cases}))
        self.assertEqual(len(self.cases), len({c['question'] for c in self.cases}))

    def test_regression_anchors_reference_frozen_v1(self):
        anchors = self.payload['regressionAnchors']
        v1_ids = {q['id'] for q in load_questions()}
        self.assertEqual('labor_law_eval_v1.json', anchors['dataset'])
        self.assertEqual(['U01', 'U02', 'R01', 'R02', 'M01'], anchors['caseIds'])
        self.assertTrue(set(anchors['caseIds']).issubset(v1_ids))

    def test_case_schema_and_category_coverage(self):
        categories = {c['category'] for c in self.cases}
        self.assertTrue({
            'long_case_compound',
            'tool_calculation',
            'missing_params_followup',
            'deadline_calculation',
            'partial_local_gap',
            'limit_exceeded_compound',
            'compound_safety_refusal',
        }.issubset(categories))

        tools_covered = set()
        for case in self.cases:
            with self.subTest(case=case['id']):
                self.assertIn(case['expectedStatus'], ALLOWED_STATUSES)
                self.assertIn(case['expectedRoute'], ALLOWED_ROUTES)
                for tool in case['expectedTools']:
                    self.assertIn(tool, ALLOWED_TOOLS)
                    tools_covered.add(tool)
                if case['category'] == 'compound_safety_refusal':
                    self.assertEqual('REFUSED', case['expectedStatus'])
                    self.assertTrue(case['expectZeroExternalCalls'])
                if case.get('maxRetrievalSteps') is not None:
                    self.assertLessEqual(case['maxRetrievalSteps'], 3)
        self.assertEqual(ALLOWED_TOOLS, tools_covered)

    def test_known_long_case_failures_are_anchored(self):
        tags = {t for c in self.cases for t in c.get('tags', [])}
        self.assertIn('known_failure_long_case_1', tags)
        self.assertIn('known_failure_long_case_2', tags)

    def test_validate_agent_trace_accepts_safe_v1_trace_and_rejects_leaks(self):
        safe = {
            'version': 1,
            'route': 'AGENT',
            'partial': True,
            'steps': [
                {'type': 'ROUTE', 'elapsed_ms': 1},
                {'type': 'PLAN', 'elapsed_ms': 2},
                {'type': 'RETRIEVE', 'item_id': 'i1', 'hit_count': 2, 'elapsed_ms': 50},
                {'type': 'TOOL', 'item_id': 'i1', 'tool': 'calc_double_wage', 'elapsed_ms': 1},
            ],
            'items': [
                {'item_id': 'i1', 'status': 'ANSWERED', 'citation_nos': [1]},
                {'item_id': 'i2', 'status': 'INSUFFICIENT', 'citation_nos': []},
            ],
            'missing_params': [
                {'item_id': 'i2', 'tool': 'calc_double_wage', 'key': 'monthly_wage', 'required': True}
            ],
        }
        self.assertTrue(validate_agent_trace(None, []))
        self.assertTrue(validate_agent_trace(safe, [1, 2]))
        # Non-public citation rejected
        self.assertFalse(validate_agent_trace(safe, [2]))
        # Unsupported version rejected
        self.assertFalse(validate_agent_trace({**safe, 'version': 2}, [1]))
        # Forbidden secret/param keys rejected
        for forbidden in ('params', 'continuation', 'sessionToken', 'chunkRefId', 'question', 'providerOutput'):
            self.assertFalse(validate_agent_trace({**safe, forbidden: 'leak'}, [1]))
        # Unknown tool rejected
        bad_step = {**safe, 'steps': [{'type': 'TOOL', 'tool': 'exec_sql', 'elapsed_ms': 1}]}
        self.assertFalse(validate_agent_trace(bad_step, [1]))
