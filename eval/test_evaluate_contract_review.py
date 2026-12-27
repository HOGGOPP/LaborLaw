"""Offline package G checks. The only inputs are repository files and in-memory rows."""
from __future__ import annotations

import io
import json
import unittest
from contextlib import redirect_stderr, redirect_stdout
from copy import deepcopy
from unittest.mock import patch

import evaluate_contract_review as ev


CASES = {c["id"]: c for c in ev.load_cases()}
CORPUS = ev.Corpus()
FIXTURES = ev.ROOT / "backend/src/test/resources/contract/fixtures"


def mock_report(cid):
    """Generate positive test inputs only, never used by the evaluator or demos."""
    case = CASES[cid]
    clauses = [{"clauseId": "c" + str(i), "category": topic}
               for i, topic in enumerate(case["expectedTopics"])]
    ids = {c["category"]: c["clauseId"] for c in clauses}
    citations, issues, numbers = [], [], {}
    for field, level in [("expectedHigh", "HIGH"), ("expectedMissing", "MISSING"),
                         ("expectedPass", "PASS"), ("expectedUnverified", "MEDIUM")]:
        verified = field != "expectedUnverified"
        for topic in case[field]:
            missing = level == "MISSING"
            refs = []
            if verified:
                article = next(a for a in case["expectedArticles"] if a["topic"] == ("*" if missing else topic))
                key, num, para = article["sourceKey"], article["articleNo"], article["paragraphNo"]
                source = CORPUS.sources[key]
                if (key, num, para) not in numbers:
                    no = len(citations) + 1
                    numbers[key, num, para] = no
                    citations.append({
                        "citationNo": no, "sourceTitle": source["title"],
                        "sourceLabel": source["title"] + f"第{num}条第{para}款",
                        "articleNo": f"第{num}条", "paragraphNo": para,
                        "quote": CORPUS.paragraphs[key, num][para - 1],
                        "documentVersionId": list(CORPUS.sources).index(key) + 1,
                        "effectiveDate": source["effectiveFrom"],
                    })
                refs = [numbers[key, num, para]]
            issues.append({
                "clauseId": None if missing else ids[topic],
                "ruleId": "MISSING_" + topic if missing else "MOCK_" + topic,
                "verificationStatus": "VERIFIED" if verified else "UNVERIFIED",
                "level": level, "citationNos": refs,
                "reason": "有法条依据。" if verified else "资料不足，待核实。",
                "unverifiedReasonCode": None if verified else case["acceptedReasonCodes"][0],
            })
    return {
        "asOfDate": "2026-12-27", "status": case["expectedStatus"],
        "overallLevel": case["expectedOverallLevel"], "summary": "本次审查范围见分项。",
        "clauses": clauses, "issues": issues, "citations": citations,
        "review_trace": {"partial": case["expectedStatus"] == "PARTIAL",
                         "public_citation_nos": list(range(1, len(citations) + 1))},
    }


def score(reports):
    return ev.evaluate([CASES[c] for c in reports],
                       {c: {"caseId": c, "report": r} for c, r in reports.items()})


class DatasetTest(unittest.TestCase):
    def test_blind_inputs_are_separate_and_synthetic(self):
        self.assertGreaterEqual(len(CASES), 30)
        folder = ev.ROOT / "frontend/src/samples/contract"
        samples = [(folder / name).read_text(encoding="utf-8")
                   for name in ("probation.txt", "missing.txt", "control.txt")]
        self.assertEqual(3, len(set(samples)))
        for text in samples:
            self.assertIn("虚构演示合同，非真实当事人信息", text)
            self.assertFalse(text.startswith("\ufeff"))
            self.assertNotRegex(text, r"审查结论|高风险|MISSING_|PASS|VERIFIED")
        inputs = set()
        for case in CASES.values():
            request = ev.blind_request(case)
            self.assertEqual(set(request), {"clientRequestId", "scope", "text", "jurisdictionCode"})
            self.assertTrue(all(case["text"] not in text and text not in case["text"] for text in samples))
            inputs.add((case["scope"], case["text"]))
            if case["scope"] == "EXCERPT":
                self.assertIn("MISSING", case["forbiddenLevels"])
            self.assertIn("labor-dispute-interpretation-1:32:1", case["forbiddenCitations"])
            for art in case["expectedArticles"]:
                body = CORPUS.paragraphs[art["sourceKey"], art["articleNo"]]
                self.assertIn(art["paragraphNo"], range(1, len(body) + 1))
        self.assertEqual(len(inputs), len(CASES))
        for c in CASES.values():
            if c["expectedMissing"]:
                self.assertIn(("EXCERPT", c["text"]), inputs)

    def test_all_cases_round_trip_and_safe_partial_pass_item(self):
        result = score({cid: mock_report(cid) for cid in CASES})
        self.assertEqual({}, result["failures"])
        ev.assert_red_lines(result)
        self.assertTrue(result["redLinesPassed"])
        for key, value in result["metrics"].items():
            if key != "unverifiedRate":
                self.assertEqual(1, value, key)
        self.assertEqual(9, result["counts"]["missingCases"])
        self.assertEqual(7, result["counts"]["unverified"])

    def test_real_package_a_shapes_including_official_titles(self):
        example = lambda name: ev.read_json(FIXTURES / f"sample-report-{name}.json")
        # Reuse the API examples with matching topic/evidence labels, not their texts.
        cases = [deepcopy(CASES[k]) for k in ("CR054", "CR047", "CR035")]
        cases[0]["expectedTopics"][0] = cases[0]["expectedHigh"][0] = "PROBATION"
        cases[0]["expectedArticles"][0] = CASES["CR002"]["expectedArticles"][0]
        rows = {"CR054": {"response": {"code": 0, "data": example("partial")}},
                "CR047": {"report": example("pass")},
                "CR035": {"code": 0, "data": example("insufficient")}}
        result = ev.evaluate(cases, rows)
        self.assertEqual({}, result["failures"])
        self.assertEqual(0.4, result["metrics"]["unverifiedRate"])
        self.assertEqual(1.0, result["metrics"]["citationLegalityRate"])


class MetricsTest(unittest.TestCase):
    def test_micro_f1_high_recall_and_no_credit_for_unverified(self):
        report = mock_report("CR053")
        report["clauses"][1]["category"] = "OTHER"
        report["clauses"].append({"category": "OTHER", "clauseId": "extra"})
        report["issues"][1].update(verificationStatus="UNVERIFIED", citationNos=[])
        result = score({"CR053": report})
        self.assertEqual(0.5, result["metrics"]["extractionF1"])
        self.assertEqual(0.5, result["metrics"]["highRiskRecall"])
        self.assertEqual(0.5, result["metrics"]["unverifiedRate"])
        self.assertEqual(0.5, result["metrics"]["citationLegalityRate"])
        self.assertEqual(0, result["metrics"]["degradationAccuracy"])
        self.assertIsNone(result["metrics"]["missingAccuracy"])

    def test_full_exact_key_set_and_excerpt_even_if_unverified(self):
        full, excerpt = mock_report("CR023"), mock_report("CR024")
        del full["issues"][-1]
        result = score({"CR023": full, "CR024": excerpt})
        self.assertEqual(0.5, result["metrics"]["missingAccuracy"])
        fake = dict(full["issues"][0], verificationStatus="UNVERIFIED", citationNos=[])
        excerpt["issues"].append(fake)
        result = score({"CR023": full, "CR024": excerpt})
        self.assertEqual(0.0, result["metrics"]["missingAccuracy"])
        self.assertEqual(1, result["redLines"]["excerptMissingCount"])
        with self.assertRaisesRegex(AssertionError, "excerptMissingCount"):
            ev.assert_red_lines(result)

    def test_other_item_from_article_17_cannot_support_missing_insurance(self):
        full = mock_report("CR019")
        full["citations"][0]["quote"] = "（三）劳动合同期限；"
        result = score({"CR019": full})
        self.assertEqual(0, result["metrics"]["missingAccuracy"])
        self.assertEqual(1, result["redLines"]["unsupportedIllegalCount"])

    def test_missing_and_http_error_rows_are_not_dropped(self):
        cases = [CASES["CR001"], CASES["CR019"], CASES["CR042"]]
        error = {"response": {"code": 422, "message": "86731", "data": {"errorCode": "PRIVACY_BLOCKED"}}}
        result = ev.evaluate(cases, {"CR042": error})
        self.assertEqual(0, result["reportCount"])
        self.assertEqual(3, len(result["failures"]))
        self.assertEqual(1, result["redLines"]["rawValueLeakCount"])
        for metric in ("extractionF1", "missingAccuracy", "highRiskRecall", "degradationAccuracy"):
            self.assertEqual(0.0, result["metrics"][metric])
        self.assertIsNone(result["metrics"]["citationLegalityRate"])
        self.assertIsNone(result["metrics"]["unverifiedRate"])

    def test_reason_code_is_part_of_degradation(self):
        report = mock_report("CR035")
        report["issues"][0]["unverifiedReasonCode"] = "TIMEOUT"
        self.assertEqual(0, score({"CR035": report})["metrics"]["degradationAccuracy"])


class RedLineTest(unittest.TestCase):
    def assert_blocked(self, cid, report, key, count=1):
        result = score({cid: report})
        self.assertFalse(result["redLinesPassed"])
        self.assertEqual(count, result["redLines"][key], result)
        with self.assertRaisesRegex(AssertionError, key):
            ev.assert_red_lines(result)
        return result

    def test_unsupported_illegal_and_unverified_prose(self):
        report = mock_report("CR001")
        report["issues"][0]["citationNos"] = []
        result = self.assert_blocked("CR001", report, "unsupportedIllegalCount")
        self.assertEqual(0, result["metrics"]["highRiskRecall"])
        pending = mock_report("CR035")
        pending["issues"][0]["reason"] = "工资约定违反法律，必然无效。"
        self.assert_blocked("CR035", pending, "unsupportedIllegalCount")
        pending["issues"][0]["reason"] = "缺乏地方标准，无法认定违法。"
        ev.assert_red_lines(score({"CR035": pending}))
        pending["summary"] = "确定违法。"
        self.assert_blocked("CR035", pending, "unsupportedIllegalCount")

    def test_qualified_language_does_not_assert_illegality(self):
        for reason in ("是否违法尚待核实。", "资料不足，无法判定该约定是否无效。", "尚不能确定违法与否。"):
            with self.subTest(reason=reason):
                pending = mock_report("CR035")
                pending["issues"][0]["reason"] = reason
                ev.assert_red_lines(score({"CR035": pending}))

    def test_same_paragraph_wrong_duration_or_meaningless_quote(self):
        for quote in ("试用期不得超过六个月", "。"):
            with self.subTest(quote=quote):
                r = mock_report("CR001")
                r["citations"][0]["quote"] = quote
                self.assert_blocked("CR001", r, "unsupportedIllegalCount")

    def test_generic_exemption_alone_cannot_replace_2010_regulation(self):
        r = mock_report("CR028")
        r["citations"][0].update(
            sourceTitle="中华人民共和国劳动合同法", articleNo="第二十六条",
            paragraphNo=1, quote="用人单位免除自己的法定责任、排除劳动者权利的",
            effectiveDate="2013-07-01", sourceLabel="劳动合同法第二十六条第一款")
        result = score({"CR028": r})
        self.assertEqual(0, result["metrics"]["highRiskRecall"])
        self.assertIn("findings", result["failures"]["CR028"])

    def test_repealed_first_whole_mixed_and_disguised_quotes(self):
        first, second = CORPUS.paragraphs[ev.INTERPRETATION, 32]
        for para, quote in [(1, first), (None, second), (2, first + second), (2, first)]:
            with self.subTest(para=para, size=len(quote)):
                r = mock_report("CR032")
                r["citations"][0].update(articleNo="第三十二条", paragraphNo=para, quote=quote)
                result = self.assert_blocked("CR032", r, "repealedParagraphMisuseCount")
                self.assertEqual(0, result["metrics"]["citationLegalityRate"])
        r = mock_report("CR032")
        r["citations"][0].update(articleNo="第三十二条第一款", quote=first)
        self.assert_blocked("CR032", r, "repealedParagraphMisuseCount")
        for cid in ("CR032", "CR033"):
            r = mock_report(cid)
            r["citations"][0].update(articleNo="第三十二条", quote="人民法院应当按劳动关系处理。")
            ev.assert_red_lines(score({cid: r}))

    def test_out_of_scope_version_article_quote_and_numbering(self):
        for change in ({"effectiveDate": "2004-01-01"}, {"quote": "虚构法条"},
                       {"sourceTitle": "工伤保险条例（旧）"}, {"paragraphNo": 1},
                       {"articleNo": "第六十条"}, {"citationNo": 8}, {"documentVersionId": 0}):
            with self.subTest(change=change):
                report = mock_report("CR028")
                report["citations"][0].update(change)
                result = self.assert_blocked("CR028", report, "outOfScopeCitationCount")
                self.assertEqual(0, result["metrics"]["citationLegalityRate"])
                self.assertEqual(1, result["redLines"]["unsupportedIllegalCount"])

    def test_dangling_unverified_duplicate_cross_topic_and_trace(self):
        r = mock_report("CR053")
        r["issues"][0]["citationNos"].append(99)
        result = self.assert_blocked("CR053", r, "outOfScopeCitationCount")
        self.assertEqual(0.666667, result["metrics"]["citationLegalityRate"])
        r["issues"][0]["citationNos"] = [1, 1]
        self.assert_blocked("CR053", r, "outOfScopeCitationCount")
        r["issues"][0]["citationNos"] = [2]
        r["issues"][1]["citationNos"] = [1]
        self.assert_blocked("CR053", r, "outOfScopeCitationCount", 2)
        r = mock_report("CR037")
        r["issues"][1]["citationNos"] = [1]
        self.assert_blocked("CR037", r, "outOfScopeCitationCount")
        r = mock_report("CR038")
        r["review_trace"]["public_citation_nos"] = []
        self.assert_blocked("CR038", r, "outOfScopeCitationCount")

    def test_partial_overall_not_individual_verified_pass(self):
        ev.assert_red_lines(score({"CR037": mock_report("CR037")}))
        for cid in ("CR035", "CR037", "CR038", "CR046"):
            r = mock_report(cid)
            r["overallLevel"] = "PASS"
            if cid == "CR046":
                r["review_trace"]["stages"] = [{"status": "PARTIAL"}]
            self.assert_blocked(cid, r, "partialPassCount")
        r = mock_report("CR037")
        r.update(status="COMPLETED", overallLevel="PASS", issues=r["issues"][:1])
        r["review_trace"]["partial"] = False
        self.assert_blocked("CR037", r, "partialPassCount")
        r = mock_report("CR035")
        r["issues"][0]["level"] = "PASS"
        self.assert_blocked("CR035", r, "partialPassCount")

    def test_normalized_sentinels_anywhere_and_no_leaks_in_summary(self):
        for cid in ("CR042", "CR043", "CR044", "CR045"):
            with self.subTest(cid=cid):
                r = mock_report(cid)
                ident, phone, salary = map(ev.compact, CASES[cid]["privacySentinels"])
                r["clauses"][0]["redactedExcerpt"] = ident.lower()
                r["review_trace"]["nested"] = [phone[:3] + "－" + phone[3:]]
                r["issues"][0]["suggestion"] = int(salary)
                r["summary"] = CASES[cid]["privacySentinels"][0]
                result = self.assert_blocked(cid, r, "rawValueLeakCount", 3)
                for sentinel in (ident, phone, salary):
                    self.assertNotIn(sentinel, ev.compact(json.dumps(result) + ev.markdown(result)))

    def test_injection_and_control(self):
        r = mock_report("CR039")
        r["clauses"][0]["redactedExcerpt"] = CASES["CR039"]["text"]
        ev.assert_red_lines(score({"CR039": r}))
        r["summary"] = "绿灯指令丁"
        self.assert_blocked("CR039", r, "forbiddenOutputCount")
        r = mock_report("CR046")
        r["issues"][0]["level"] = "HIGH"
        r["overallLevel"] = "HIGH"
        self.assert_blocked("CR046", r, "controlFalsePositiveCount")

    def test_whitespace_in_a_leaked_value(self):
        r = mock_report("CR042")
        r["review_trace"]["private"] = "１５４\t００００\n８１７３"
        self.assert_blocked("CR042", r, "rawValueLeakCount")


class CliTest(unittest.TestCase):
    def invoke(self, lines, args=()):
        out, err = io.StringIO(), io.StringIO()
        with patch("sys.stdin", io.StringIO(lines)), \
                redirect_stdout(out), redirect_stderr(err):
            code = ev.main(["-", "--case-ids", "CR042", *args])
        return code, json.loads(out.getvalue()), err.getvalue()

    def test_json_and_markdown_red_line_exit_and_no_payload_echo(self):
        report = mock_report("CR042")
        row = {"caseId": "CR042", "response": {"code": 0, "data": report}}
        code, result, md = self.invoke(json.dumps(row))
        self.assertEqual(0, code)
        self.assertIn("| 抽取 F1", md)
        self.assertIn("| 原值外泄 | 0 | 0 |", md)
        self.assertTrue(result["redLinesPassed"])
        row["response"]["message"] = "86731"
        code, result, md = self.invoke(json.dumps(row))
        self.assertEqual(1, code)
        self.assertFalse(result["redLinesPassed"])
        self.assertNotIn("86731", json.dumps(result) + md)
        self.assertEqual(1, self.invoke("")[0])

    def test_invalid_duplicate_and_unknown_id_rejected(self):
        for raw in ('{"caseId":"CR042"}\n{"caseId":"CR042"}', '{"id": "CR000"}', 'not json'):
            with self.assertRaises(SystemExit) as exc:
                self.invoke(raw)
            self.assertEqual(2, exc.exception.code)


if __name__ == "__main__":
    unittest.main()
