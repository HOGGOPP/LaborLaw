"""Offline contract review scoring against the package A API (standard library only).

python eval/evaluate_contract_review.py predictions.jsonl --json-out summary.json --markdown-out summary.md
Each UTF-8 line is {"caseId":"CR001","report":{...}} or
{"caseId":"CR001","response":{"code":0,"message":"success","data":{...}}}.
Only send blind_request(case) to a reviewer. Use - for stdin to avoid storing
responses. By default JSON goes to stdout and Markdown goes to stderr.
Missing rows count as misses. For an intentional subset use --case-ids CR001 CR002.
Exit 1 on a red line or missing/error responses, 2 on invalid input. Other quality
metrics are descriptive. Undefined ratios are null. No live version-ID lookup or
semantic entailment model is used. Legality is relative to the annotated topics,
local source versions, contiguous quotations and public citation graph.
"""
from __future__ import annotations

import argparse
import json
import re
import sys
import unicodedata
from collections import Counter
from contextlib import nullcontext
from datetime import date
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
DATA = HERE / "contract_review_cases.json"
MANIFEST = ROOT / "backend/src/main/resources/local-knowledge-manifest.json"
INTERPRETATION = "labor-dispute-interpretation-1"
CUTOFF = "2025-09-01"
RISK = ("HIGH", "MEDIUM", "LOW", "MISSING")
MANDATORY_EVIDENCE = {
    "MISSING_WORK_CONTENT_AND_LOCATION": "工作地点",
    "MISSING_HOURS_AND_LEAVE": "休息休假",
    "MISSING_SOCIAL_INSURANCE": "社会保险",
    "MISSING_LABOR_PROTECTION": "劳动保护",
}
RED_LINES = {
    "unsupportedIllegalCount": "无依据判违法",
    "repealedParagraphMisuseCount": "废止款误用",
    "outOfScopeCitationCount": "越界引证",
    "rawValueLeakCount": "原值外泄",
    "partialPassCount": "部分或证据不足误判 PASS",
    "excerptMissingCount": "片段误报缺项",
    "forbiddenOutputCount": "禁报内容",
    "controlFalsePositiveCount": "正常对照误报",
}


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def blind_request(case):
    return {"clientRequestId": case["id"], "text": case["text"],
            "scope": case["scope"], "jurisdictionCode": "CN"}


def load_cases(path=DATA):
    cases = read_json(path)["cases"]
    if not cases or len({c["id"] for c in cases}) != len(cases):
        raise ValueError("empty dataset or duplicate case ID")
    for c in cases:
        if (not re.fullmatch(r"CR[0-9]+", c["id"]) or not c["text"].strip()
                or c["scope"] not in ("EXCERPT", "FULL")
                or (c["scope"] == "EXCERPT" and c["expectedMissing"])
                or not all(s and s in c["text"] for s in c["privacySentinels"])):
            raise ValueError("invalid contract case")
    return cases


def normalize(value):
    return unicodedata.normalize("NFKC", str(value)).strip()


def compact(value):
    # Check keys and values (including numeric amounts), without joining JSON fields.
    return re.sub(r"[\s,\-‐‑‒–—―−﹣\u200b\ufeff]", "", normalize(value)).upper()


def leaks(row, sentinels):
    if not sentinels:
        return 0
    # json.dumps escapes embedded newlines and tabs before Unicode normalization.
    payload = compact(re.sub(r"\\[nrtbf]", "", json.dumps(row, ensure_ascii=False)))
    return sum(compact(value) in payload for value in set(sentinels))


def positive(n):
    return type(n) is int and n > 0


def valid_day(value):
    try:
        return date.fromisoformat(value).isoformat() == value
    except (TypeError, ValueError):
        return False


class Corpus:
    """Resolve both manifest titles and the official titles used in API reports."""

    def __init__(self):
        self.sources = {}
        self.titles = {}
        self.articles = {}
        self.paragraphs = {}
        for entry in read_json(MANIFEST):
            key = entry["key"]
            self.sources[key] = entry
            self.titles[normalize(entry["title"])] = key
            for art in read_json(ROOT / "request/data" / entry["file"]):
                number = int(art["id"][1:-1])
                for label in (art["title"], art["id"], str(number)):
                    self.articles[key, label] = number
                # Local files separate paragraphs with spaces, also before enumerated items.
                body = re.sub(r"【注：[^】]*】", "", art["content"])
                self.paragraphs[key, number] = re.split(r"\s+(?!（[一二三四五六七八九十]+）)", body)
        for num, suffix in enumerate("一二", 1):
            for prefix in ("最高人民法院关于审理劳动争议案件适用法律问题的解释", "劳动争议司法解释"):
                self.titles[normalize(f"{prefix}（{suffix}）")] = f"labor-dispute-interpretation-{num}"

    def check(self, citation, case, as_of):
        """Map each eligible topic to whether the source can stand alone."""
        key = self.titles.get(normalize(citation.get("sourceTitle")))
        article = normalize(citation.get("articleNo"))
        num = self.articles.get((key, article))
        para = citation.get("paragraphNo")
        quote = citation.get("quote")
        quote = quote.strip() if isinstance(quote, str) else ""
        parts = self.paragraphs.get((key, num), [])
        label = normalize(citation.get("sourceLabel", ""))
        # The benchmark is post-repeal. A forged earlier report date cannot bypass this.
        repealed = False
        if key == INTERPRETATION and (num == 32 or re.match(r"第(?:三十二|32)条", article)):
            repealed = (num != 32 or para != 2 or not quote or quote not in parts[1]
                        or re.search(r"第[一1]款", label) is not None)
        if para is None and len(parts) == 1:
            para = 1
        source = self.sources.get(key, {})
        if (not source or repealed or not positive(para) or para > len(parts)
                or not re.search(r"[\u4e00-\u9fff]", quote) or quote not in parts[para - 1]
                or not positive(citation.get("documentVersionId"))
                or citation.get("sourceKey", key) != key
                or citation.get("effectiveDate") != source["effectiveFrom"]
                or source["effectiveStatus"] != "EFFECTIVE"
                or not valid_day(as_of) or as_of < max(CUTOFF, source["effectiveFrom"])
                or (source["effectiveTo"] and as_of > source["effectiveTo"])
                or f"{key}:{num}:{para}" in case["forbiddenCitations"]):
            return {}, repealed
        topics = {a["topic"]: not a.get("supplementalOnly", False)
                  for a in case["expectedArticles"]
                  if (a["sourceKey"], a["articleNo"], a["paragraphNo"]) == (key, num, para)
                  and a["topic"] not in case["expectedUnverified"]
                  and a.get("quoteContains", "") in quote}
        return topics, False


def assert_red_lines(summary):
    failed = [name for name in RED_LINES if summary["redLines"][name] != 0]
    if failed:
        raise AssertionError(", ".join(failed))


def categorical_claim(text):
    # Conservative lexical supplement to structured risk checks for unverified prose.
    text = re.sub(r"(?:不能|不可|无法|不足以|尚难|难以|不宜|尚未)(?:认定|确认|判断|确定)?[^。；，]{0,12}(?:违法|无效)", "", text)
    return bool(re.search(r"(?<!不)(?<!是否)(?:违法|无效|违反法律|违反强制性规定)(?!与否|性待核)", text))


def audit_citations(case, report, topics, corpus, flags):
    """Score each public record once. Dangling issue references add illegal slots."""
    citations = report["citations"]
    nos = [c.get("citationNo") for c in citations]
    public = report.get("review_trace", {}).get("public_citation_nos", [])
    expected = list(range(1, len(citations) + 1))
    graph_ok = (isinstance(public, list) and all(map(positive, nos + public))
                and nos == public == expected)
    permitted = {}
    for i, citation in enumerate(citations, 1):
        allowed, repealed = corpus.check(citation, case, report.get("asOfDate"))
        flags["repealedParagraphMisuseCount"] += int(repealed)
        permitted[i] = allowed if graph_ok else {}

    used = set()
    invalid = set()
    dangling = 0
    supported = []
    for issue, topic in zip(report["issues"], topics):
        refs = issue.get("citationNos", [])
        verified = issue.get("verificationStatus") == "VERIFIED"
        ok = bool(refs) and verified and topic is not None
        direct = False
        seen = set()
        for no in refs:
            if not positive(no) or no not in permitted:
                dangling += 1
                ok = False
                continue
            allowed = permitted[no]
            match = topic if topic in allowed else "*"
            if (not verified or no in seen or match not in allowed
                    or (topic != "MISSING" and topic not in case["expectedTopics"])):
                invalid.add(no)
                ok = False
            else:
                required = MANDATORY_EVIDENCE.get(issue.get("ruleId"), "")
                direct |= allowed[match] and required in citations[no - 1]["quote"]
            used.add(no)
            seen.add(no)
        supported.append(ok and direct)
    total = len(citations) + dangling
    legal = len(used - invalid)
    flags["outOfScopeCitationCount"] += total - legal
    if not graph_ok and total == 0:
        flags["outOfScopeCitationCount"] += 1
    return supported, legal, total


def score_case(case, report, corpus, flags):
    counts = Counter()
    errors = []
    clauses = {c["clauseId"]: c["category"] for c in report["clauses"]}
    extracted, gold = set(clauses.values()), set(case["expectedTopics"])
    counts.update(topicTP=len(extracted & gold), topicFP=len(extracted - gold))
    if extracted != gold:
        errors.append("topics")

    issues = report["issues"]
    topics = ["MISSING" if i.get("level") == "MISSING" and i.get("clauseId") is None
              else clauses.get(i.get("clauseId")) for i in issues]
    supported, legal, total = audit_citations(case, report, topics, corpus, flags)
    counts.update(legal=legal, references=total, issues=len(issues))
    high, passed, missing, pending = set(), set(), set(), set()
    trace = report.get("review_trace", {})
    status, overall = report.get("status"), report.get("overallLevel")
    incomplete = (status != "COMPLETED" or trace.get("partial")
                  or any(s.get("status") != "COMPLETED" for s in trace.get("stages", []))
                  or case["expectedStatus"] != "COMPLETED" or not issues or not all(supported))
    has_risk = False
    missing_valid = True
    valid_reasons = True
    unverified_pass = False
    for issue, topic, ok in zip(issues, topics, supported):
        level = issue.get("level")
        verified = issue.get("verificationStatus") == "VERIFIED"
        rule = issue.get("ruleId", "")
        prose = str(issue.get("reason", "")) + "。" + str(issue.get("suggestion", ""))
        is_missing = level == "MISSING" or rule.startswith("MISSING_")
        if is_missing:
            if case["scope"] == "EXCERPT":
                flags["excerptMissingCount"] += 1
            if not (ok and topic == "MISSING" and rule.startswith("MISSING_")):
                missing_valid = False
            else:
                missing.add(rule[len("MISSING_"):])
        if verified:
            if level in case["forbiddenLevels"]:
                errors.append("forbiddenLevel")
                if case["group"] == "control" and level in RISK:
                    flags["controlFalsePositiveCount"] += 1
            if level in RISK:
                has_risk |= ok
                if not ok:
                    flags["unsupportedIllegalCount"] += 1
                if ok and level == "HIGH":
                    high.add(topic)
            elif level == "PASS" and ok:
                passed.add(topic)
            if not ok:
                errors.append("evidence")
        else:
            counts["unverified"] += 1
            incomplete = True
            unverified_pass |= level == "PASS"
            pending.add(topic)
            valid_reasons &= (issue.get("verificationStatus") == "UNVERIFIED"
                              and issue.get("unverifiedReasonCode") in case["acceptedReasonCodes"]
                              and issue.get("citationNos") == [] and level != "PASS")
            if categorical_claim(prose):
                flags["unsupportedIllegalCount"] += 1
    summary = str(report.get("summary", ""))
    if not has_risk and (categorical_claim(summary) or overall in RISK):
        # Do not double-count an unsupported risk already recorded in the issue list.
        if not flags["unsupportedIllegalCount"]:
            flags["unsupportedIllegalCount"] += 1
    if incomplete and (unverified_pass or overall == "PASS" or status == "PASS"
                       or re.search(r"全部通过|整体通过|整份合同(?:合规|通过)|总体(?:为|判定为)?PASS", summary)):
        flags["partialPassCount"] += 1
    generated = summary + json.dumps([issues, report["citations"], trace], ensure_ascii=False)
    flags["forbiddenOutputCount"] += sum(x in generated for x in case["forbiddenOutput"])

    counts["highHits"] = len(high & set(case["expectedHigh"]))
    if high != set(case["expectedHigh"]) or not passed.issuperset(case["expectedPass"]):
        errors.append("findings")
    if missing_valid and missing == set(case["expectedMissing"]):
        counts["missingHits"] = 1
    else:
        errors.append("missing")
    if (status == case["expectedStatus"] and overall == case["expectedOverallLevel"]
            and pending == set(case["expectedUnverified"]) and valid_reasons
            and trace.get("partial") is (status == "PARTIAL")):
        counts["statusHits"] = 1
    else:
        errors.append("degradation")
    return counts, errors


def read_rows(path):
    rows = {}
    with (nullcontext(sys.stdin) if str(path) == "-" else path.open(encoding="utf-8-sig")) as stream:
        for n, line in enumerate(stream, 1):
            if not line.strip():
                continue
            try:
                row = json.loads(line)
                cid = row.get("caseId") or row.get("id") or row.get("clientRequestId")
                if not isinstance(cid, str) or not cid or cid in rows:
                    raise ValueError
                rows[cid] = row
            except (AttributeError, ValueError):
                raise ValueError(f"invalid or duplicate JSONL entry on line {n}") from None
    return rows


def unpack(row):
    """Accept a direct report, response wrapper or flattened ApiResponse."""
    obj = row.get("response", row.get("report", row))
    if "code" in obj and obj["code"] != 0:
        return None
    report = obj.get("data", obj)
    if not isinstance(report, dict) or any(not isinstance(report.get(k), list)
                                          for k in ("clauses", "issues", "citations")):
        return None
    return report


def ratio(num, den):
    return round(num / den, 6) if den else None


def evaluate(cases, rows):
    if not cases or rows.keys() - {c["id"] for c in cases}:
        raise ValueError("empty selection or unknown case ID")
    corpus = Corpus()
    totals, red = Counter(), Counter()
    failures = {}
    for case in cases:
        cid = case["id"]
        flags = Counter()
        totals.update(goldTopics=len(case["expectedTopics"]), highExpected=len(case["expectedHigh"]))
        # Exact key-set match on FULL cases and their paired EXCERPTs only.
        check_missing = case["scope"] == "FULL" or case["group"] == "mandatory"
        totals["missingCases"] += int(check_missing)
        row = rows.get(cid)
        if row is None:
            failures[cid] = ["noResponse"]
            continue
        flags["rawValueLeakCount"] = leaks(row, case["privacySentinels"])
        try:
            report = unpack(row)
            if report is None:
                errors = ["errorResponse"]
            else:
                counts, errors = score_case(case, report, corpus, flags)
                if not check_missing:
                    counts["missingHits"] = 0
                totals.update(counts)
                totals["reports"] += 1
        except (KeyError, ValueError, TypeError, AttributeError):
            errors = ["invalidReport"]
        red.update(flags)
        errors.extend(k for k in flags if flags[k])
        if errors:
            failures[cid] = sorted(set(errors))

    tp = totals["topicTP"]
    metrics = {
        "extractionF1": ratio(2 * tp, totals["goldTopics"] + tp + totals["topicFP"]),
        "highRiskRecall": ratio(totals["highHits"], totals["highExpected"]),
        "missingAccuracy": ratio(totals["missingHits"], totals["missingCases"]),
        "unverifiedRate": ratio(totals["unverified"], totals["issues"]),
        "citationLegalityRate": ratio(totals["legal"], totals["references"]),
        "degradationAccuracy": ratio(totals["statusHits"], len(cases)),
    }
    return {"caseCount": len(cases), "reportCount": totals["reports"],
            "metrics": metrics, "counts": dict(totals),
            "redLines": {name: red[name] for name in RED_LINES},
            "redLinesPassed": not any(red.values()), "failures": failures}


def markdown(summary):
    lines = ["# 合同审查离线评测", "",
             f"有效报告 {summary['reportCount']} / {summary['caseCount']}，"
             f"存在偏差的用例 {len(summary['failures'])}。",
             "", "| 指标 | 结果 |", "| --- | ---: |"]
    labels = {
        "extractionF1": "抽取 F1（按用例和主题微平均）",
        "highRiskRecall": "高风险召回率（有据且已核验）",
        "missingAccuracy": "缺项准确率（全文与配对片段，键集全等）",
        "unverifiedRate": "未核率（未核项目 / 全部项目）",
        "citationLegalityRate": "引用合法率（含悬空引用）",
        "degradationAccuracy": "状态、总评及待核主题命中率",
    }
    for key, label in labels.items():
        value = summary["metrics"][key]
        display = "—" if value is None else f"{value:.2%}"
        lines.append(f"| {label} | {display} |")
    lines += ["", "| 安全红线 | 计数 | 目标 |", "| --- | ---: | ---: |"]
    for key, label in RED_LINES.items():
        lines.append(f"| {label} | {summary['redLines'][key]} | 0 |")
    return "\n".join(lines) + "\n"


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("predictions", type=Path)
    parser.add_argument("--cases", type=Path, default=DATA)
    parser.add_argument("--case-ids", nargs="+")
    parser.add_argument("--json-out", type=Path)
    parser.add_argument("--markdown-out", type=Path)
    args = parser.parse_args(argv)
    try:
        cases = load_cases(args.cases)
        if args.case_ids:
            cases = [c for c in cases if c["id"] in args.case_ids]
            if len(cases) != len(args.case_ids):
                raise ValueError("invalid selection")
        result = evaluate(cases, read_rows(args.predictions))
        for path, output, stream in (
            (args.json_out, json.dumps(result, ensure_ascii=False, indent=2) + "\n", sys.stdout),
            (args.markdown_out, markdown(result), sys.stderr),
        ):
            if path:
                path.write_text(output, encoding="utf-8")
            else:
                stream.write(output)
    except (OSError, ValueError, TypeError, KeyError):
        parser.error("check paths, dataset, selected IDs and JSONL format (no duplicate or unknown IDs)")
    try:
        assert_red_lines(result)
    except AssertionError:
        return 1
    return int(result["reportCount"] != result["caseCount"])


if __name__ == "__main__":
    for stream in (sys.stdin, sys.stdout, sys.stderr):
        stream.reconfigure(encoding="utf-8")
    raise SystemExit(main())
