import unittest

from evaluate import (
    DATA, HERE, check_citations, fingerprint, load, load_questions,
    qa_metrics, regression_pass, retrieval_metrics,
)


class EvalTests(unittest.TestCase):
    def test_archived_phase4_regression(self):
        folder = HERE / 'results' / 'phase4'
        self.assertEqual(fingerprint(DATA), load(folder / 'regression-meta.json')['dataset'])
        questions = {q['id']: q for q in load_questions()}
        rows = load(folder / 'regression.json')
        self.assertCountEqual(['U01', 'U02', 'R01', 'R02', 'M01'], [r['id'] for r in rows])
        for row in rows:
            with self.subTest(case=row['id']):
                question = questions[row['id']]
                self.assertEqual(question['expectedStatus'], row['expectedStatus'])
                if row['status'] == 'COMPLETED':
                    self.assertTrue(check_citations(row['citations'], row['context']))
                self.assertTrue(regression_pass(question, row))

    def test_regression_requires_both_articles_in_citations_not_just_context(self):
        gold = next(q for q in load_questions() if q['id']=='M01')
        refs = [dict(chunkRefId=i, documentVersionId=5) for i in (314,315)]
        row = dict(http=200, status='COMPLETED', citationsValid=True, citations=refs,
                   context=refs, historyVerified=True)
        self.assertTrue(regression_pass(gold, row))
        self.assertFalse(regression_pass(gold, dict(row, citations=refs[:1])))
        self.assertFalse(regression_pass(gold, dict(row, citationsValid=False)))
        self.assertFalse(regression_pass(gold, dict(row, status='INSUFFICIENT')))

    def test_boundaries_require_success_without_citations(self):
        gold = next(q for q in load_questions() if q['id']=='U02')
        row = dict(http=200, status='INSUFFICIENT', citations=[], historyVerified=True)
        self.assertTrue(regression_pass(gold, row))
        self.assertFalse(regression_pass(gold, dict(row, citations=[{}])))
        self.assertFalse(regression_pass(gold, dict(row, http=503)))

    def test_frozen_split(self):
        cases = load_questions()
        self.assertEqual(40, len(cases))
        self.assertEqual(45, sum(len(c["expectedChunkIds"]) for c in cases))
        self.assertEqual(12, sum(c["e2e"] for c in cases))
        self.assertEqual(8, len({a["documentVersionId"] for c in cases for a in c["expectedArticles"]}))

    def test_recall_is_macro_and_first_hit_is_capped_at_five(self):
        rows = [
            dict(expectedChunkIds=[1], chunkIds=[7, 8, 9, 5, 6, 1], ms=100),
            dict(expectedChunkIds=[2, 3], chunkIds=[9, 2, 2], ms=200),
            dict(expectedChunkIds=[4, 5], chunkIds=[5, 4], ms=300)]
        m = retrieval_metrics(rows)
        self.assertEqual((.5, .5, .5, 200), (m["recall5"], m["mrr5"], m["multiFull"], m["meanMs"]))

    def test_provenance_requires_nonempty_citations_and_correct_version(self):
        trace = [{"rank":1, "chunkRefId":20, "documentVersionId":3}]
        ok = {"citationNo":1, "chunkRefId":20, "documentVersionId":3}
        self.assertTrue(check_citations([ok], trace))
        self.assertFalse(check_citations([], trace))
        for k in ok:
            self.assertFalse(check_citations([ok, {**ok, k:99}], trace))

    def test_status_denominators_and_interpolation(self):
        rows = [dict(status=s, expectedStatus=e, ms=ms, citationsValid=v)
                for s,e,ms,v in [('COMPLETED','COMPLETED',1,True),
                                 ('COMPLETED','INSUFFICIENT',2,False),
                                 ('REFUSED','REFUSED',3,None),
                                 ('FAILED','COMPLETED',4,None)]]
        m = qa_metrics(rows)
        self.assertEqual((.5,.5,0,1,.5,2.5), (m['completed'], m['citationPass'],
                         m['insufficient'],m['refused'],m['boundary'],m['p50Ms']))
        self.assertAlmostEqual(3.85, m['p95Ms'])
