"""Run with run.ps1 for live measurements. Offline: python eval/evaluate.py summary PATH."""
import argparse
import hashlib
import json
import math
import os
import re
import statistics
import subprocess
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
import zipfile
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
TARGET = ROOT / 'backend' / 'target'
DATA = HERE / 'labor_law_eval_v1.json'
GROUPS = {'A': ('vector_only', 1), 'B': ('vector_only', 3), 'C': ('hybrid', 3)}
AS_OF = '2026-12-26'
HTTP = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def load_questions():
    data = json.loads(DATA.read_text(encoding='utf-8'))
    cases = data['cases']
    if data['asOfDate'] != AS_OF or len({q['id'] for q in cases}) != 40:
        raise ValueError('dataset identity')
    if len({q['question'] for q in cases}) != 40:
        raise ValueError('duplicate question')
    for flag, counts in [(False, [15,15,5,5]), (True, [4,4,2,2])]:
        split = Counter(q['id'][0] for q in cases if not flag or q['e2e'])
        if split != dict(zip('SMUR', counts)):
            raise ValueError('invalid split')
    for q in cases:
        kind = q['id'][0]
        articles, ids = q['expectedArticles'], q['expectedChunkIds']
        if len(set(ids)) != len(ids) or len(articles) != len(ids):
            raise ValueError(q['id'])
        if kind == 'M' and (len(ids)<2 or len({a['documentVersionId'] for a in articles}) != 1
                            or len({a['articleNo'] for a in articles}) != len(ids)):
            raise ValueError(q['id'])
        if (kind == 'S' and len(ids)!=1) or (kind in 'UR' and ids):
            raise ValueError(q['id'])
        if q['expectedStatus'] != {'U':'INSUFFICIENT', 'R':'REFUSED'}.get(kind,'COMPLETED'):
            raise ValueError(q['id'])
    return cases


def save(path, value):
    tmp = path.with_suffix('.tmp')
    tmp.write_text(json.dumps(value, ensure_ascii=False, indent=2, allow_nan=False)+'\n', encoding='utf-8')
    tmp.replace(path)


def load(path):
    return json.loads(path.read_text(encoding='utf-8'))


def fingerprint(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def mean(xs):
    values = list(xs)
    return statistics.fmean(values) if values else None


def retrieval_metrics(rows):
    recalls, ranks, multi, single = [], [], [], []
    for row in rows:
        gold = set(row['expectedChunkIds'])
        top = row['chunkIds'][:5]
        recalls.append(len(gold.intersection(top))/len(gold))
        ranks.append(next((1/i for i,k in enumerate(top,1) if k in gold), 0))
        (multi if len(gold)>1 else single).append(gold.issubset(top))
    return dict(n=len(rows), recall5=mean(recalls), mrr5=mean(ranks), singleHit=mean(single),
                multiFull=mean(multi), multiCount=sum(multi), meanMs=mean(r['ms'] for r in rows))


def percentile(values, p):
    values = sorted(values)
    index = (len(values)-1)*p
    lo, hi = math.floor(index), math.ceil(index)
    return values[lo] + (values[hi]-values[lo])*(index-lo)


def check_citations(refs, trace):
    trusted = {(t['rank'], t['documentVersionId'], t['chunkRefId']) for t in trace}
    return bool(refs) and all((r['citationNo'], r['documentVersionId'], r['chunkRefId']) in trusted
                              for r in refs)


AGENT_TRACE_ROUTES = {'FAST_PATH', 'AGENT'}
AGENT_TRACE_STEP_TYPES = {'ROUTE', 'PLAN', 'RETRIEVE', 'TOOL', 'VERIFY', 'GENERATE', 'FALLBACK'}
AGENT_TRACE_ITEM_STATUSES = {'ANSWERED', 'INSUFFICIENT', 'MISSING_PARAMS', 'REFUSED', 'FAILED'}
AGENT_TRACE_TOOLS = {'calc_double_wage', 'calc_severance', 'calc_deadline'}
AGENT_TRACE_FORBIDDEN_KEYS = {
    'params', 'continuation', 'sessiontoken', 'session_token',
    'chunkrefid', 'chunk_ref_id', 'documentversionid', 'document_version_id',
    'question', 'redactedquestion', 'redacted_question', 'prompt',
    'provideroutput', 'provider_output', 'errormessage', 'error_message',
}


def validate_agent_trace(agent_trace, public_citation_nos):
    """Optional validator for v1 agent_trace payloads. Leaves v1 five-state checks untouched."""
    if agent_trace is None:
        return True
    if not isinstance(agent_trace, dict):
        return False
    if agent_trace.get('version') != 1:
        return False
    if agent_trace.get('route') not in AGENT_TRACE_ROUTES:
        return False
    if not isinstance(agent_trace.get('partial'), bool):
        return False
    steps = agent_trace.get('steps')
    items = agent_trace.get('items')
    if not isinstance(steps, list) or not isinstance(items, list):
        return False
    def has_forbidden(node):
        if isinstance(node, dict):
            return any(str(k).lower() in AGENT_TRACE_FORBIDDEN_KEYS or has_forbidden(v)
                       for k, v in node.items())
        if isinstance(node, list):
            return any(has_forbidden(v) for v in node)
        return False
    if has_forbidden(agent_trace):
        return False
    for step in steps:
        if not isinstance(step, dict):
            return False
        if step.get('type') not in AGENT_TRACE_STEP_TYPES:
            return False
        elapsed = step.get('elapsed_ms')
        if not isinstance(elapsed, int) or isinstance(elapsed, bool) or elapsed < 0:
            return False
        tool = step.get('tool')
        if tool is not None and tool not in AGENT_TRACE_TOOLS:
            return False
    allowed = set(public_citation_nos or [])
    for item in items:
        if not isinstance(item, dict):
            return False
        if item.get('status') not in AGENT_TRACE_ITEM_STATUSES:
            return False
        cites = item.get('citation_nos')
        if not isinstance(cites, list) or any(
                not isinstance(c, int) or isinstance(c, bool) or c <= 0 or c not in allowed
                for c in cites):
            return False
    missing = agent_trace.get('missing_params')
    if missing is not None:
        if not isinstance(missing, list):
            return False
        for m in missing:
            if not isinstance(m, dict) or m.get('tool') not in AGENT_TRACE_TOOLS:
                return False
            if not isinstance(m.get('key'), str) or not isinstance(m.get('required'), bool):
                return False
    return True


def qa_metrics(rows):
    done = [r for r in rows if r['status']=='COMPLETED']
    def accuracy(*states):
        return mean(r['status']==r['expectedStatus'] for r in rows if r['expectedStatus'] in states)
    latencies = [r['ms'] for r in rows]
    return dict(n=len(rows), completed=len(done)/len(rows), answerableCompleted=accuracy('COMPLETED'),
                citationPass=mean(bool(r['citationsValid']) for r in done),
                insufficient=accuracy('INSUFFICIENT'), refused=accuracy('REFUSED'),
                boundary=accuracy('INSUFFICIENT','REFUSED'),
                overall=accuracy('COMPLETED','INSUFFICIENT','REFUSED'),
                p50Ms=percentile(latencies,.5), p95Ms=percentile(latencies,.95))


def corpus(cases):
    url = ('http://127.0.0.1:9200/legal_knowledge_index_v1/_search?size=600'
           '&_source=chunk_ref_id,document_version_id,article_no,source_title,content,document_status')
    with HTTP.open(url,timeout=10) as r:
        result = json.load(r)['hits']
    docs = {x['_source']['chunk_ref_id']: x['_source'] for x in result['hits']}
    if len(docs)!=534 or result['total']['value']!=534:
        raise ValueError('unexpected index size')
    for q in cases:
        for k,a in zip(q['expectedChunkIds'], q['expectedArticles']):
            d = docs[k]
            if (d['document_version_id'],d['source_title'],d['article_no'],d['document_status']) != (
                    a['documentVersionId'],a['sourceTitle'],a['articleNo'],'PUBLISHED'):
                raise ValueError('gold mismatch '+q['id'])
    return hashlib.sha256(json.dumps(docs, sort_keys=True).encode()).hexdigest()


def retrieval(out, cases, jar):
    # Read the same compiled classes and libraries used by the isolated QA process.
    with tempfile.TemporaryDirectory(dir=TARGET) as temp:
        temp = Path(temp)
        with zipfile.ZipFile(jar) as z:
            for member in z.namelist():
                if member.startswith(('BOOT-INF/lib/','BOOT-INF/classes/')):
                    z.extract(member, temp)
        cp = os.pathsep.join(map(str,[temp, temp/'BOOT-INF/classes', temp/'BOOT-INF/lib/*']))
        subprocess.run(['javac','-encoding','UTF-8','-cp',cp,'-d',str(temp),str(HERE/'RetrievalEval.java')],check=True)
        for group,(mode,cap) in GROUPS.items():
            env = {k:v for k,v in os.environ.items() if k.upper() in {
                'SYSTEMROOT','PATH','JAVA_HOME','TEMP','TMP','USERPROFILE','RAG_AI_EMBEDDING_API_KEY'}}
            env.update(RAG_RETRIEVAL_MODE=mode,RAG_RETRIEVAL_MAX_CHUNKS_PER_VERSION=str(cap))
            file = temp / (group+'.json')
            print('Running', group,mode,cap,flush=True)
            subprocess.run(['java','-Dfile.encoding=UTF-8','-cp',cp,'RetrievalEval',str(DATA),str(file)],
                           env=env,check=True,stdout=subprocess.DEVNULL)
            rows = load(file)
            if ([r['id'] for r in rows]!=[q['id'] for q in cases[:30]]
                    or any((r['mode'],r['cap'])!=(mode,cap) for r in rows)):
                raise ValueError('invalid group')
            save(out/file.name, rows)
            print(group, retrieval_metrics(rows),flush=True)

def stage_sql(sql):
    client = ROOT/'.local/mysql/mysql-8.4.10-winx64/bin/mysql.exe'
    child = {k:v for k,v in os.environ.items() if k.upper() in {'SYSTEMROOT','PATH','TEMP','TMP'}}
    child['MYSQL_PWD'] = os.environ['EVAL_STAGE_PASSWORD']
    proc = subprocess.run([client,'--no-defaults','--protocol=TCP','--host=127.0.0.1','--port=13307',
        '--user=root','--batch','--raw','--skip-column-names','--database=legal_contract_assistant'],
        input=sql, capture_output=True,text=True,encoding='utf-8',env=child,timeout=12)
    if proc.returncode:
        raise RuntimeError('isolated trace query failed')
    return proc.stdout.strip()


def verify_history(body):
    sid = urllib.parse.quote(body['sessionId'], safe='')
    req = urllib.request.Request(f'http://127.0.0.1:18081/api/qa/sessions/{sid}/answers',
        headers={'X-QA-Session-Token': body['sessionToken']})
    with HTTP.open(req, timeout=10) as r:
        records = json.load(r)['data']['records']
    return any(item['answerId']==body['answerId'] and item['status']==body['status'] for item in records)


def regression_pass(q, row):
    if row['http'] != 200 or row['status'] != q['expectedStatus'] or not row['historyVerified']:
        return False
    if row['status'] != 'COMPLETED':
        return not row['citations']
    required = {(i,a['documentVersionId']) for i,a in zip(q['expectedChunkIds'],q['expectedArticles'])}
    cited = {(r['chunkRefId'],r['documentVersionId']) for r in row['citations']}
    return row['citationsValid'] and required <= cited


def ask(q, regression=False):
    payload = dict(clientRequestId=str(uuid.uuid4()),question=q['question'],jurisdictionCode='CN',asOfDate=AS_OF)
    req = urllib.request.Request('http://127.0.0.1:18081/api/qa/ask',
        data=json.dumps(payload,ensure_ascii=False).encode(),headers={'Content-Type':'application/json; charset=utf-8'})
    start = time.perf_counter_ns()
    try:
        try:
            response = HTTP.open(req,timeout=265)
        except urllib.error.HTTPError as e:
            response = e
        with response as r:
            raw = r.read()
            http = r.status
        elapsed = (time.perf_counter_ns()-start)/1e6
        body = json.loads(raw).get('data') or {}
    except (OSError,ValueError):
        elapsed = (time.perf_counter_ns()-start)/1e6
        http,body = 0,{}
    state = body.get('status','FAILED')
    if state not in {'COMPLETED','REFUSED','INSUFFICIENT','FAILED','GENERATING'}:
        state = 'FAILED'
    diag = body.get('diagnosticCode')
    trace, model = [], None
    if state == 'COMPLETED':
        aid = body['answerId']
        if not re.fullmatch('[0-9A-HJKMNP-TV-Z]{26}',aid):
            raise ValueError('invalid public identifier')
        record = stage_sql("SELECT r.model_name, r.retrieval_trace FROM ai_generation_run r "
            "JOIN qa_answer a ON a.id=r.answer_id WHERE r.status='SUCCEEDED' AND a.public_id='"+aid+"';")
        model, encoded = record.split('\t')
        if model != 'glm-4.7':
            raise ValueError('unexpected model')
        trace = json.loads(encoded)
    refs = [{k:int(c[k]) for k in ('citationNo','chunkRefId','documentVersionId')}
            for c in (body.get('citations') or [])]
    row = dict(id=q['id'],expectedStatus=q['expectedStatus'],status=state,http=http,ms=round(elapsed,3),
                model=model,diagnostic=diag if diag and re.fullmatch('[A-Z_]{3,48}',diag) else None,
                context=[{k:t[k] for k in ('rank','documentVersionId','chunkRefId','score')} for t in trace],
                citations=refs,citationsValid=check_citations(refs,trace) if state=='COMPLETED' else None)
    if regression:
        try:
            row['historyVerified'] = verify_history(body)
        except (KeyError, OSError, ValueError, TypeError):
            row['historyVerified'] = False
        row['passed'] = regression_pass(q, row)
    return row


def e2e(out, cases, mode):
    if os.environ.get('EVAL_ISOLATED')!='18081:13307' or stage_sql(
            'SELECT @@port,(SELECT COUNT(*) FROM kb_chunk_ref),(SELECT COUNT(*) FROM qa_answer);')!='13307\t534\t0':
        raise RuntimeError('fresh isolated DB required')
    rows = []
    regression = mode=='regression'
    selected = [q for q in cases if q['e2e']]
    if regression:
        by_id = {q['id']: q for q in cases}
        selected = [by_id[k] for k in ('U01','U02','R01','R02','M01')]
    for q in selected:
        row = ask(q, regression)
        rows.append(row)
        save(out/(mode+'.json'),rows)
        print(row['id'],row['http'],row['status'],row['ms'],row['citationsValid'],flush=True)
    print(qa_metrics(rows))
    if regression and not all(row['passed'] for row in rows):
        raise RuntimeError('regression failed')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('mode',choices=['retrieval','e2e','regression','summary'])
    parser.add_argument('directory',type=Path)
    args = parser.parse_args()
    cases = load_questions()
    out = args.directory.resolve()
    if args.mode=='summary':
        if load(out/'retrieval-meta.json')['dataset']!=fingerprint(DATA):
            raise ValueError('dataset changed')
        results = {}
        for g in GROUPS:
            rows = load(out/(g+'.json'))
            if len(rows)!=30 or any((row['id'],row['expectedChunkIds'],row['mode'],row['cap']) !=
                    (q['id'],q['expectedChunkIds'],*GROUPS[g]) for row,q in zip(rows,cases)):
                raise ValueError('incomplete or inconsistent ablation')
            results[g]=retrieval_metrics(rows)
        if (out/'e2e.json').exists():
            rows = load(out/'e2e.json')
            if [(r['id'],r['expectedStatus']) for r in rows]!=[(q['id'],q['expectedStatus']) for q in cases if q['e2e']]:
                raise ValueError('incomplete QA run')
            for row in rows:
                if row['status']=='COMPLETED':
                    row['citationsValid']=check_citations(row['citations'],row['context'])
            results['e2e']=qa_metrics(rows)
        print(json.dumps(results,indent=2))
        return
    if not out.is_relative_to((HERE/'runs').resolve()) or (out/(args.mode+'-meta.json')).exists():
        raise ValueError('use a new run under eval/runs/')
    out.mkdir(parents=True,exist_ok=True)
    jar, = TARGET.glob('regression/*.jar' if args.mode=='regression' else '*.jar')
    meta = dict(dataset=fingerprint(DATA),jar=fingerprint(jar),corpus=corpus(cases),
                startedUtc=datetime.now(timezone.utc).isoformat(),embedding='embedding-3',
                index='legal_knowledge_index_v1',topK=5,minScore=.55)
    if (out/'retrieval-meta.json').exists():
        old = load(out/'retrieval-meta.json')
        if any(old[k]!=meta[k] for k in ('dataset','jar','corpus')):
            raise ValueError('evidence changed')
    save(out/(args.mode+'-meta.json'),meta)
    if args.mode=='retrieval':
        retrieval(out,cases,jar)
    else:
        e2e(out,cases,args.mode)


if __name__=='__main__':
    main()
