#!/usr/bin/env python3
"""Resolve and audit labor_law_eval_v2.json chunkRefId/documentVersionId anchors against ES v2.

Dry-run by default. Pass --write to persist resolved anchors (only when there are zero
missing and zero ambiguous matches).
"""
from __future__ import annotations

import argparse
import copy
import json
import sys
import urllib.request
from pathlib import Path
from typing import Any


def extract_published_docs(payload: Any) -> list[dict[str, Any]]:
    """Accept either an ES _search JSON response or a plain list of _source dicts."""
    if isinstance(payload, dict) and 'hits' in payload:
        hits = payload['hits'].get('hits', [])
        raw_docs = [h.get('_source', {}) for h in hits]
    elif isinstance(payload, list):
        raw_docs = payload
    else:
        raise ValueError('Expected ES _search response dict or list of document dicts')

    docs: list[dict[str, Any]] = []
    for doc in raw_docs:
        if doc.get('document_status') != 'PUBLISHED':
            continue
        docs.append(doc)
    return docs


def fetch_published_docs(es_url: str, index_name: str, size: int = 1000, timeout: int = 15) -> list[dict[str, Any]]:
    endpoint = f"{es_url.rstrip('/')}/{index_name}/_search"
    body = {
        'size': size,
        '_source': ['chunk_ref_id', 'document_version_id', 'article_no', 'source_title', 'document_status'],
        'query': {'term': {'document_status': 'PUBLISHED'}},
    }
    req = urllib.request.Request(
        endpoint,
        data=json.dumps(body).encode('utf-8'),
        headers={'Content-Type': 'application/json; charset=utf-8'},
        method='POST',
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        payload = json.loads(resp.read().decode('utf-8'))
    return extract_published_docs(payload)


def resolve_v2_anchors(dataset: dict[str, Any], published_docs: list[dict[str, Any]]) -> tuple[dict[str, Any], dict[str, Any]]:
    """Resolve expectedChunkIds and documentVersionId by (sourceTitle, articleNo)."""
    docs_by_id: dict[int, dict[str, Any]] = {}
    docs_by_key: dict[tuple[str, str], list[dict[str, Any]]] = {}
    for doc in published_docs:
        if doc.get('document_status') != 'PUBLISHED':
            continue
        cid = int(doc['chunk_ref_id'])
        ver = int(doc['document_version_id'])
        title = str(doc['source_title'])
        article = str(doc['article_no'])
        normalized = {
            'chunk_ref_id': cid,
            'document_version_id': ver,
            'source_title': title,
            'article_no': article,
            'document_status': 'PUBLISHED',
        }
        docs_by_id[cid] = normalized
        docs_by_key.setdefault((title, article), []).append(normalized)

    for cands in docs_by_key.values():
        cands.sort(key=lambda d: (d['document_version_id'], d['chunk_ref_id']))

    updated = copy.deepcopy(dataset)
    changes: list[dict[str, Any]] = []
    missing: list[dict[str, Any]] = []
    ambiguous: list[dict[str, Any]] = []
    unchanged_labels = 0
    verified_cases = 0

    for case in updated.get('cases', []):
        case_id = case.get('id')
        expected_articles = case.get('expectedArticles') or []
        old_ids = case.get('expectedChunkIds') or []
        if not expected_articles:
            if case.get('chunkIdPending'):
                case['chunkIdPending'] = False
            continue

        new_ids: list[int] = []
        case_changed = False
        case_ok = True

        for idx, art in enumerate(expected_articles):
            title = str(art['sourceTitle'])
            article_no = str(art['articleNo'])
            old_id = int(old_ids[idx]) if idx < len(old_ids) and old_ids[idx] is not None else None
            old_ver = int(art['documentVersionId']) if art.get('documentVersionId') is not None else None

            existing = docs_by_id.get(old_id) if old_id is not None else None
            if (
                existing is not None
                and existing['source_title'] == title
                and existing['article_no'] == article_no
                and existing['document_version_id'] == old_ver
            ):
                new_ids.append(old_id)
                unchanged_labels += 1
                continue

            cands = docs_by_key.get((title, article_no), [])
            if len(cands) == 0:
                missing.append({
                    'caseId': case_id,
                    'sourceTitle': title,
                    'articleNo': article_no,
                    'oldChunkId': old_id,
                    'oldDocumentVersionId': old_ver,
                })
                case_ok = False
                continue
            if len(cands) > 1:
                ambiguous.append({
                    'caseId': case_id,
                    'sourceTitle': title,
                    'articleNo': article_no,
                    'oldChunkId': old_id,
                    'oldDocumentVersionId': old_ver,
                    'candidates': [
                        {'chunkRefId': c['chunk_ref_id'], 'documentVersionId': c['document_version_id']}
                        for c in cands
                    ],
                })
                case_ok = False
                continue

            match = cands[0]
            new_id = match['chunk_ref_id']
            new_ver = match['document_version_id']
            new_ids.append(new_id)
            art['documentVersionId'] = new_ver
            case_changed = True
            changes.append({
                'caseId': case_id,
                'sourceTitle': title,
                'articleNo': article_no,
                'oldChunkId': old_id,
                'oldDocumentVersionId': old_ver,
                'newChunkId': new_id,
                'newDocumentVersionId': new_ver,
            })

        if case_ok and len(new_ids) == len(expected_articles):
            if old_ids and case_changed and 'v1ReferenceChunkIds' not in case and case.get('sourceDataset') == 'v1':
                case['v1ReferenceChunkIds'] = list(old_ids)
            case['expectedChunkIds'] = new_ids
            if case.get('chunkIdPending'):
                case['chunkIdPending'] = False
            verified_cases += 1

    if not missing and not ambiguous:
        updated['mappingStatus'] = 'VERIFIED'

    report = {
        'publishedCount': len(docs_by_id),
        'totalCases': len(updated.get('cases', [])),
        'verifiedCases': verified_cases,
        'unchangedLabels': unchanged_labels,
        'changes': changes,
        'missing': missing,
        'ambiguous': ambiguous,
        'mappingStatusAfter': updated.get('mappingStatus'),
    }
    return updated, report


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description='Resolve and verify labor_law_eval_v2.json anchors against ES v2.')
    parser.add_argument('--dataset', default='eval/labor_law_eval_v2.json', help='Path to eval v2 JSON dataset.')
    parser.add_argument('--index', default='legal_knowledge_index_v2', help='Target ES index name.')
    parser.add_argument('--es-url', default='http://127.0.0.1:9200', help='Elasticsearch base URL.')
    parser.add_argument('--es-dump', default='', help='Optional local JSON file with ES _search payload or doc list.')
    parser.add_argument('--write', action='store_true', help='Write resolved anchors back to --dataset (default: dry-run).')
    args = parser.parse_args(argv)

    dataset_path = Path(args.dataset)
    with dataset_path.open('r', encoding='utf-8') as f:
        dataset = json.load(f)

    if args.es_dump:
        with Path(args.es_dump).open('r', encoding='utf-8') as f:
            published_docs = extract_published_docs(json.load(f))
    else:
        published_docs = fetch_published_docs(args.es_url, args.index)

    updated, report = resolve_v2_anchors(dataset, published_docs)
    print(json.dumps(report, ensure_ascii=False, indent=2))

    if report['missing'] or report['ambiguous']:
        print('ERROR: unresolved or ambiguous anchors found; refusing to write.', file=sys.stderr)
        return 1

    if args.write:
        with dataset_path.open('w', encoding='utf-8', newline='\n') as f:
            json.dump(updated, f, ensure_ascii=False, indent=2)
            f.write('\n')
        print(f"WROTE verified anchors to {dataset_path}")
    else:
        print('DRY-RUN: no files modified. Pass --write to persist changes.')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
