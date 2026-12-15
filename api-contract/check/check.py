"""실행 중인 스택에 시나리오를 돌리고, 모든 응답(상태 코드, 헤더, 본문)을 api-contract/openapi.yaml 과 대조한다.

환경 변수 (모두 선택)
  GATEWAY_URL   게이트웨이 주소 (기본 http://localhost:8080). 401(토큰 없음) 케이스는 게이트웨이를 거칠 때만 돈다.
  USER_URL / AUTH_URL / RUNNING_RECORD_URL / USER_RECAP_URL
                게이트웨이 없이 서비스 포트로 직접 칠 때 서비스별 주소를 덮어쓴다 (예: http://localhost:19003).
                리캡 서비스를 직접 칠 때는 토큰 대신 게이트웨이가 넣어 줄 X-User-Id / X-User-Role 헤더를 보낸다.
  CONTRACT      계약 파일 경로 (기본: 이 파일 옆의 ../openapi.yaml)

종료 코드 0 = 구현된 모든 operation이 계약대로 응답, 1 = 하나라도 어긋남.
"""
import os
import sys
import threading
import time
import uuid
from datetime import datetime
from pathlib import Path
from zoneinfo import ZoneInfo

import jsonschema  # openapi-core가 이미 의존한다
import requests
import yaml
from openapi_core import OpenAPI
from openapi_core.contrib.requests import RequestsOpenAPIRequest, RequestsOpenAPIResponse

GATEWAY = os.environ.get("GATEWAY_URL", "http://localhost:8080").rstrip("/")
USER = os.environ.get("USER_URL", GATEWAY).rstrip("/")
AUTH = os.environ.get("AUTH_URL", GATEWAY).rstrip("/")
RR = os.environ.get("RUNNING_RECORD_URL", GATEWAY).rstrip("/")
RECAP = os.environ.get("USER_RECAP_URL", GATEWAY).rstrip("/")
VIA_GATEWAY = RR == GATEWAY  # 서비스를 직접 치면 토큰 검증(401)이 없다
RECAP_VIA_GATEWAY = RECAP == GATEWAY
JOB_DONE = ("COMPLETED", "FAILED", "STOPPED", "ABANDONED")  # BatchStatus 중 더 이상 바뀌지 않는 것
CONTRACT = Path(os.environ.get("CONTRACT", Path(__file__).parent.parent / "openapi.yaml"))
SEOUL = ZoneInfo("Asia/Seoul")  # 서비스는 모두 서울 시간대. 대상 월도 서울 기준이다

spec = yaml.safe_load(CONTRACT.read_text(encoding="utf-8"))
validators = {}  # base URL -> OpenAPI. 계약의 servers 대신 실제로 친 주소를 서버로 보게 한다


def validator_for(base):
    if base not in validators:
        validators[base] = OpenAPI.from_dict({**spec, "servers": [{"url": base}]})
    return validators[base]


results = []  # (ok, label, detail)
covered = set()  # 시나리오가 호출한 operationId


def call(base, op_id, label, method, path, expect, headers=None, quiet=False, code=None, **kw):
    """요청을 보내고, 기대한 상태 코드인지 + 계약과 맞는지 확인한다. 응답을 돌려준다.
    code를 주면 오류 envelope의 code도 확인한다 (예: COM_012).
    quiet이면 통과한 결과는 목록에 남기지 않는다(폴링처럼 여러 번 치는 요청용. 실패는 항상 남긴다)."""
    req = requests.Request(method, base + path, headers=headers or {}, **kw)
    resp = requests.Session().send(req.prepare(), timeout=30)
    covered.add(op_id)
    problems = []
    if resp.status_code not in (expect if isinstance(expect, tuple) else (expect,)):
        problems.append(f"expected HTTP {expect}, got {resp.status_code}")
    if code is not None:
        body = resp.json() if resp.headers.get("Content-Type", "").startswith("application/json") else None
        if not isinstance(body, dict) or body.get("code") != code:
            problems.append(f"expected error code {code}, got {resp.text[:150]!r}")
    try:  # 계약에 없는 상태 코드/헤더/본문 모양이면 여기서 예외가 난다
        validator_for(base).validate_response(RequestsOpenAPIRequest(req), RequestsOpenAPIResponse(resp))
    except Exception as e:  # noqa: BLE001
        problems.append(f"contract: {type(e).__name__}")
        while e is not None:  # 사슬의 끝에 jsonschema가 알려 주는 구체적인 이유가 있다
            for se in getattr(e, "schema_errors", None) or []:
                problems.append(f"{'/'.join(map(str, se.absolute_path)) or '(root)'}: {se.message[:200]}")
            e = e.__cause__
    if problems or not quiet:
        results.append((not problems, f"{op_id}: {label} -> {resp.status_code}", "; ".join(problems)))
    return resp


def raw_error(label, method, path, status, code, headers=None, expect_headers=(), **kw):
    """계약에 operation이 없는 요청(잘못된 메서드, 없는 경로, 잘못된 Content-Type)이 envelope 오류로 응답하는지 확인한다.
    openapi-core는 계약에 없는 경로/메서드의 요청 자체를 거절하므로, 본문만 ApiErrorResponse 스키마로 검증한다."""
    resp = requests.request(method, RR + path, headers=headers or {}, timeout=30, **kw)
    problems = []
    if resp.status_code != status:
        problems.append(f"expected HTTP {status}, got {resp.status_code}")
    try:
        body = resp.json()
        jsonschema.validate(body, spec["components"]["schemas"]["ApiErrorResponse"])
        if body["code"] != code:
            problems.append(f"expected error code {code}, got {body['code']}")
        if body["status"] != status:
            problems.append(f"body.status {body['status']} != HTTP {status}")
    except ValueError:
        problems.append(f"body is not JSON: {resp.text[:150]!r}")
    except jsonschema.ValidationError as e:
        problems.append(f"not an ApiErrorResponse: {e.message[:150]}")
    for h in expect_headers:
        if h not in resp.headers:
            problems.append(f"missing response header {h}")
    results.append((not problems, f"{label} -> {resp.status_code}", "; ".join(problems)))
    return resp


def sign_up_and_log_in(role, name):
    """role 역할의 사용자를 가입시키고 로그인한다. {id, role, auth(Authorization 헤더)}를 돌려준다."""
    body = {"username": name, "password": "Test1234!", "email": f"{name}@example.com", "birth": "1995-01-01",
            "gender": "M", "role": role, "mediaId": "U000TEST", "phone": "010-0000-0000"}
    j = {"Content-Type": "application/json"}
    user = call(USER, "signup", f"ok ({role})", "POST", "/api/v1/users", 201, j, json=body).json()["data"]
    creds = {"username": name, "password": "Test1234!"}
    for _ in range(20):  # auth-service가 Kafka 이벤트로 유저를 받을 때까지 재시도
        r = requests.post(AUTH + "/api/v1/auth/login", json=creds, timeout=30)
        if r.status_code == 200:
            break
        time.sleep(1)
    login = call(AUTH, "login", f"ok ({role})", "POST", "/api/v1/auth/login", 200, j, json=creds)
    return {"id": user["id"], "role": role, "auth": {"Authorization": login.headers["Authorization"]}}


def ident(who):
    """리캡 요청의 신원: 게이트웨이를 거치면 토큰을, 직접 치면 게이트웨이가 넣어 줄 헤더를 보낸다."""
    if RECAP_VIA_GATEWAY:
        return who["auth"]
    return {"X-User-Id": who["id"], "X-User-Role": who["role"]}


def main():
    name = "contract" + uuid.uuid4().hex[:8]  # 다시 돌려도 중복 가입이 안 되게 매번 새 이름
    signup = {"username": name, "password": "Test1234!", "email": f"{name}@example.com", "birth": "1995-01-01",
              "gender": "M", "role": "NORMAL", "mediaId": "U000TEST", "phone": "010-0000-0000"}
    j = {"Content-Type": "application/json"}

    # ----- signup -----
    user = call(USER, "signup", "ok", "POST", "/api/v1/users", 201, j, json=signup).json()["data"]
    call(USER, "signup", "blank username + bad email (validation)", "POST", "/api/v1/users", 400, j,
         json={**signup, "username": "", "email": "bad"})
    call(USER, "signup", "duplicate username", "POST", "/api/v1/users", 400, j, json=signup)
    call(USER, "signup", "malformed JSON (COM_012)", "POST", "/api/v1/users", 400, j, code="COM_012", data="{bad")

    # ----- login (auth-service는 Kafka 이벤트로 유저를 받으므로 잠깐 404일 수 있다: 통과할 때까지 재시도) -----
    creds = {"username": name, "password": "Test1234!"}
    for _ in range(20):
        r = requests.post(AUTH + "/api/v1/auth/login", json=creds, timeout=30)
        if r.status_code == 200:
            break
        time.sleep(1)
    login = call(AUTH, "login", "ok", "POST", "/api/v1/auth/login", 200, j, json=creds)
    assert login.headers["Authorization"] == login.json()["data"]["accessToken"], "header and body token differ"
    assert login.headers["Refresh-Token"] == login.json()["data"]["refreshToken"], "header and body token differ"
    call(AUTH, "login", "wrong password", "POST", "/api/v1/auth/login", 400, j, json={**creds, "password": "nope"})
    call(AUTH, "login", "unknown user", "POST", "/api/v1/auth/login", 404, j, json={"username": "nobody-" + name, "password": "x"})
    call(AUTH, "login", "blank fields (validation)", "POST", "/api/v1/auth/login", 400, j, json={"username": "", "password": ""})
    auth = {"Authorization": login.headers["Authorization"]}  # "Bearer ..." 그대로 보낸다

    # ----- running records -----
    body = {"userId": user["id"], "distance": 5.2, "timer": "PT30M", "pace": 5.77}
    if VIA_GATEWAY:
        call(RR, "createRunningRecord", "no token (gateway 401)", "POST", "/api/v1/running-records", 401, j, json=body)
        call(RR, "createRunningRecord", "garbage token (gateway 401)", "POST", "/api/v1/running-records", 401,
             {**j, "Authorization": "Bearer garbage"}, json=body)
    rec = call(RR, "createRunningRecord", "ok (HTTP 200, body.status 201)", "POST", "/api/v1/running-records", 200,
               {**j, **auth}, json=body).json()["data"]
    call(RR, "createRunningRecord", "without userId (500 envelope)", "POST", "/api/v1/running-records", 500,
         {**j, **auth}, json={"distance": 1})
    call(RR, "createRunningRecord", "malformed JSON (COM_012)", "POST", "/api/v1/running-records", 400,
         {**j, **auth}, code="COM_012", data="{bad")

    rid = "/api/v1/running-records/"
    got = call(RR, "getRunningRecord", "ok", "GET", rid + rec["id"], 200, auth).json()["data"]
    assert got == rec, "get returned something else than create"
    call(RR, "getRunningRecord", "unknown id (500 envelope, no 404)", "GET", rid + str(uuid.uuid4()), 500, auth)
    call(RR, "getRunningRecord", "malformed id (COM_013)", "GET", rid + "not-a-uuid", 400, auth, code="COM_013")
    if VIA_GATEWAY:
        call(RR, "getRunningRecord", "no token (gateway 401)", "GET", rid + rec["id"], 401)

    call(RR, "listRunningRecords", "ok", "GET", "/api/v1/running-records?page=0&size=2", 200, auth)
    call(RR, "listRunningRecords", "page past the end (empty)", "GET", "/api/v1/running-records?page=9999", 200, auth)
    call(RR, "listRunningRecords", "size=0 (500 COM_099, no internals)", "GET", "/api/v1/running-records?size=0", 500, auth,
         code="COM_099")
    call(RR, "listRunningRecords", "page=abc (COM_013)", "GET", "/api/v1/running-records?page=abc", 400, auth, code="COM_013")
    if VIA_GATEWAY:
        call(RR, "listRunningRecords", "no token (gateway 401)", "GET", "/api/v1/running-records", 401)

    s = "/api/v1/running-records/search"
    call(RR, "searchRunningRecords", "ok with createdAt", "GET", f"{s}?userId={user['id']}&createdAt=2026-01-01T00:00:00&size=1", 200, auth)
    call(RR, "searchRunningRecords", "ok without createdAt", "GET", f"{s}?userId={user['id']}", 200, auth)
    call(RR, "searchRunningRecords", "missing userId (COM_014)", "GET", s, 400, auth, code="COM_014")
    call(RR, "searchRunningRecords", "createdAt without time (COM_013)", "GET", f"{s}?userId={user['id']}&createdAt=2026-01-01", 400, auth,
         code="COM_013")

    # ----- 계약에 operation이 없는 요청: 이것들도 envelope이어야 한다 (예전에는 Spring 기본 본문) -----
    raw_error("wrong method POST /running-records/search (COM_015)", "POST", s, 405, "COM_015", auth, ["Allow"])
    raw_error("unknown path under /running-records (COM_018)", "GET", "/api/v1/running-records/a/b/c", 404, "COM_018", auth)
    raw_error("unsupported Content-Type (COM_016)", "POST", "/api/v1/running-records", 415, "COM_016",
              {"Content-Type": "text/plain", **auth}, ["Accept"], data="x")
    raw_error("unacceptable Accept (COM_017)", "GET", rid + rec["id"], 406, "COM_017", {"Accept": "application/xml", **auth})
    if VIA_GATEWAY:
        call(RR, "searchRunningRecords", "no token (gateway 401)", "GET", f"{s}?userId={user['id']}", 401)

    recap_scenario({"id": user["id"], "role": "NORMAL", "auth": auth}, name)


def create_record(who, distance, pace):
    """러닝 기록을 만든다. createdAt은 서버가 "지금"으로 정하므로 기록은 항상 이번 달에 들어간다."""
    body = {"userId": who["id"], "distance": distance, "timer": "PT30M", "pace": pace}
    call(RR, "createRunningRecord", f"record {distance}km", "POST", "/api/v1/running-records", 200,
         {"Content-Type": "application/json", **who["auth"]}, json=body)


def run_job(master, month):
    """작업을 시작(202)하고 끝날 때까지 상태를 폴링한다. 끝난 실행 정보(data)를 돌려준다."""
    jobs = "/api/v1/app/userRecaps/jobs"
    started = call(RECAP, "startRecapJob", f"start {month}", "POST", jobs, 202,
                   {"Content-Type": "application/json", **ident(master)}, json={"targetMonth": month})
    job = started.json()["data"]
    assert started.headers["Location"] == f"{jobs}/{job['jobExecutionId']}", "Location is not the status URL"
    assert job["jobName"] == "recapJob" and job["targetMonth"] == month, "202 body does not echo the job"
    deadline = time.time() + 120
    polls = 0
    while True:
        polls += 1
        r = call(RECAP, "getRecapJobExecution", "poll", "GET", f"{jobs}/{job['jobExecutionId']}", 200,
                 ident(master), quiet=True)
        data = r.json()["data"]
        if data["status"] in JOB_DONE:
            break
        assert time.time() < deadline, f"job {job['jobExecutionId']} did not finish: {data['status']}"
        time.sleep(0.3)
    results.append((True, f"getRecapJobExecution: poll until {data['status']} ({polls} polls, all validated) -> 200", ""))
    assert data["status"] == "COMPLETED", f"job ended {data['status']}: {data.get('exitDescription', '')[:300]}"
    assert [st["stepName"] for st in data["steps"]] == ["apiCallStep", "recapSaveStep"], data["steps"]
    assert data["steps"][1]["commitCount"] == 1, "recapSaveStep should commit once"
    for field in ("createTime", "startTime", "endTime", "lastUpdated"):
        assert data[field].endswith("+09:00"), f"{field} is not a Seoul time with offset: {data[field]}"
    for st in data["steps"]:
        assert st["startTime"].endswith("+09:00") and st["endTime"].endswith("+09:00"), st
    assert data["readCount"] == data["steps"][0]["readCount"] == data["steps"][0]["writeCount"] == data["writeCount"], \
        "job counts should be the sum of the steps (apiCallStep reads == writes, recapSaveStep 0)"
    return data


def overlap_runs(master, month, attempts=3, burst=4):
    """같은 달의 시작 요청을 동시에 여러 개 보낸다. 서버는 "실행 중인지 확인 -> 시작"을 한 락 안에서 하므로
    하나만 202이고, 그 작업이 도는 동안 도착한 나머지는 409여야 한다(202와 409 외의 응답은 계약 위반).
    작업이 아주 빨리 끝나면 겹치지 않을 수 있어서 몇 번 다시 시도한다. 모든 응답을 계약과 대조하고, 시작된 실행 id를 돌려준다."""
    jobs = "/api/v1/app/userRecaps/jobs"
    started = []
    for attempt in range(1, attempts + 1):
        gate = threading.Barrier(burst)
        responses = []

        def fire():
            gate.wait()  # 모든 스레드가 준비되면 동시에 보낸다
            responses.append(call(RECAP, "startRecapJob", f"concurrent start {month} (attempt {attempt})", "POST", jobs,
                                  (202, 409), {"Content-Type": "application/json", **ident(master)},
                                  json={"targetMonth": month}))

        threads = [threading.Thread(target=fire) for _ in range(burst)]
        [t.start() for t in threads]
        [t.join() for t in threads]
        codes = sorted(r.status_code for r in responses)
        ids = [r.json()["data"]["jobExecutionId"] for r in responses if r.status_code == 202]
        started += ids
        for r in responses:
            if r.status_code == 409:
                assert r.json()["code"] == "RECAP_JOB_ALREADY_RUNNING", r.text
        # 끝날 때까지 기다린다 (다음 시도나 다음 단계가 이 작업과 겹치지 않게)
        for job_id in ids:
            wait_until_done(master, job_id)
        print(f"overlap attempt {attempt}: {codes}")
        if 409 in codes:
            return started
    results.append((False, "startRecapJob: no 409 seen", f"{attempts} bursts of {burst} never overlapped"))
    return started


def wait_until_done(master, job_id):
    for _ in range(400):
        data = call(RECAP, "getRecapJobExecution", "poll", "GET", f"/api/v1/app/userRecaps/jobs/{job_id}", 200,
                    ident(master), quiet=True).json()["data"]
        if data["status"] in JOB_DONE:
            return data
        time.sleep(0.3)
    raise AssertionError(f"job {job_id} did not finish")


def recap_scenario(normal, name):
    """리캡: 가입(MASTER, 다른 NORMAL) -> 기록 -> 작업 시작/폴링 -> 조회 -> 재실행(교체) + 오류 케이스."""
    master = sign_up_and_log_in("MASTER", "m" + name)
    other = sign_up_and_log_in("NORMAL", "o" + name)  # 러닝 기록이 없는 다른 사용자
    month = datetime.now(SEOUL).strftime("%Y-%m")  # 서버는 서울 시간대. 기록은 "지금" 만들어지므로 이번 달(서울 기준)
    j = {"Content-Type": "application/json"}
    jobs = "/api/v1/app/userRecaps/jobs"
    recap = "/api/v1/userRecaps/"

    # ----- 작업을 시작하기 전: 권한과 입력 오류 -----
    if RECAP_VIA_GATEWAY:
        call(RECAP, "startRecapJob", "no token (gateway 401)", "POST", jobs, 401, j, json={"targetMonth": month})
        call(RECAP, "getRecapJobExecution", "no token (gateway 401)", "GET", jobs + "/1", 401)
        call(RECAP, "getUserRecap", "no token (gateway 401)", "GET", f"{recap}{normal['id']}?targetMonth={month}", 401)
        call(RECAP, "listUserRecapMonths", "no token (gateway 401)", "GET", f"{recap}{normal['id']}/months", 401)
    call(RECAP, "startRecapJob", "NORMAL is forbidden (E_DIFFERNT_PERMISSION)", "POST", jobs, 403,
         {**j, **ident(normal)}, json={"targetMonth": month})
    for label, body in (("missing targetMonth", {}), ("month 13", {"targetMonth": "2026-13"}),
                        ("no zero padding", {"targetMonth": "2026-1"})):
        call(RECAP, "startRecapJob", f"{label} (400 envelope)", "POST", jobs, 400, {**j, **ident(master)}, json=body)
    call(RECAP, "startRecapJob", "malformed JSON (COM_012)", "POST", jobs, 400, {**j, **ident(master)}, code="COM_012",
         data="{bad")
    call(RECAP, "getRecapJobExecution", "unknown execution", "GET", jobs + "/999999999", 404, ident(master))
    call(RECAP, "getRecapJobExecution", "non-numeric id (COM_013)", "GET", jobs + "/abc", 400, ident(master), code="COM_013")
    call(RECAP, "getRecapJobExecution", "NORMAL is forbidden", "GET", jobs + "/1", 403, ident(normal))

    # ----- 기록 만들기. normal에게는 앞에서 만든 5.2km(pace 5.77)에 이어 3.1km(pace 7.0)를 더해 합계를 알고 있게 한다 -----
    create_record(normal, 3.1, 7.0)
    create_record(master, 10.0, 4.0)

    # ----- 작업 실행 -----
    first = run_job(master, month)
    assert first["steps"][0]["readCount"] >= 3, "apiCallStep should read at least the records created above"

    mine = call(RECAP, "getUserRecap", "own recap", "GET", f"{recap}{normal['id']}?targetMonth={month}", 200,
                ident(normal)).json()["data"]
    assert mine["userId"] == normal["id"] and mine["targetMonth"] == month
    assert mine["calculatedAt"].endswith("+09:00"), f"calculatedAt has no Seoul offset: {mine['calculatedAt']}"
    print("recap calculatedAt:", mine["calculatedAt"])
    by_type = {sm["type"]: sm for sm in mine["summaries"]}
    assert list(by_type) == ["MONTHLY_CUMULATIVE_DISTANCE", "MONTHLY_AVERAGE_PACE"], list(by_type)
    assert abs(by_type["MONTHLY_CUMULATIVE_DISTANCE"]["statistics"] - (5.2 + 3.1)) < 1e-6, by_type
    assert abs(by_type["MONTHLY_AVERAGE_PACE"]["statistics"] - (5.77 + 7.0) / 2) < 1e-6, by_type
    call(RECAP, "getUserRecap", "MASTER reads another user's recap", "GET", f"{recap}{normal['id']}?targetMonth={month}",
         200, ident(master))
    call(RECAP, "getUserRecap", "another NORMAL user (403 COM_011)", "GET", f"{recap}{normal['id']}?targetMonth={month}",
         403, ident(other))
    call(RECAP, "getUserRecap", "no records this month (404)", "GET", f"{recap}{other['id']}?targetMonth={month}", 404,
         ident(other))
    call(RECAP, "getUserRecap", "month without a job (404)", "GET", f"{recap}{normal['id']}?targetMonth=2020-01", 404,
         ident(normal))
    call(RECAP, "getUserRecap", "month 13 (400 envelope)", "GET", f"{recap}{normal['id']}?targetMonth=2026-13", 400,
         ident(normal))
    call(RECAP, "getUserRecap", "missing targetMonth (COM_014)", "GET", f"{recap}{normal['id']}", 400, ident(normal),
         code="COM_014")
    call(RECAP, "getUserRecap", "userId is not a UUID (COM_013)", "GET", f"{recap}not-a-uuid?targetMonth={month}",
         400, ident(normal), code="COM_013")

    months = call(RECAP, "listUserRecapMonths", "own months", "GET", f"{recap}{normal['id']}/months", 200,
                  ident(normal)).json()["data"]["months"]
    assert months.count(month) == 1 and months == sorted(months, reverse=True), months
    call(RECAP, "listUserRecapMonths", "MASTER reads another user's months", "GET", f"{recap}{normal['id']}/months", 200,
         ident(master))
    call(RECAP, "listUserRecapMonths", "another NORMAL user (403 COM_011)", "GET", f"{recap}{normal['id']}/months", 403,
         ident(other))
    empty = call(RECAP, "listUserRecapMonths", "no recap yet -> empty list", "GET", f"{recap}{other['id']}/months", 200,
                 ident(other)).json()["data"]["months"]
    assert empty == [], empty
    call(RECAP, "listUserRecapMonths", "userId is not a UUID (COM_013)", "GET", f"{recap}not-a-uuid/months", 400,
         ident(normal), code="COM_013")

    # ----- 같은 달 작업이 겹치면 409 (동시에 보내 본다) -----
    overlap_runs(master, month)

    # ----- 같은 달 재실행: 결과가 교체되고(새 합계), 사본이 늘지 않는다 -----
    create_record(normal, 1.9, 5.0)
    second = run_job(master, month)
    assert second["jobExecutionId"] != first["jobExecutionId"]
    again = call(RECAP, "getUserRecap", "after re-run", "GET", f"{recap}{normal['id']}?targetMonth={month}", 200,
                 ident(normal)).json()["data"]
    assert len(again["summaries"]) == 2, "re-run must replace, not append"
    assert abs(again["summaries"][0]["statistics"] - (5.2 + 3.1 + 1.9)) < 1e-6, again["summaries"][0]
    assert datetime.fromisoformat(again["calculatedAt"]) > datetime.fromisoformat(mine["calculatedAt"]), \
        (mine["calculatedAt"], again["calculatedAt"])
    months = call(RECAP, "listUserRecapMonths", "months after re-run", "GET", f"{recap}{normal['id']}/months", 200,
                  ident(normal)).json()["data"]["months"]
    assert months.count(month) == 1, f"month duplicated after re-run: {months}"

    # ----- 파일 작업(2단계) -----
    file_job_scenario(master, normal, month)


def file_job_scenario(master, normal, month):
    """파일 작업: 계산이 끝난 달에만 시작한다. 성공 경로는 userrecap-service가 S3에 접속할 수 있어야 한다."""
    j = {"Content-Type": "application/json"}
    jobs = "/api/v1/app/userRecaps/jobs"
    file_jobs = jobs + "/files"
    if RECAP_VIA_GATEWAY:
        call(RECAP, "startRecapFileJob", "no token (gateway 401)", "POST", file_jobs, 401, j, json={"targetMonth": month})
    call(RECAP, "startRecapFileJob", "NORMAL user (403)", "POST", file_jobs, 403, {**j, **ident(normal)},
         json={"targetMonth": month})
    call(RECAP, "startRecapFileJob", "month 13 (400 RECAP_INVALID_TARGET_MONTH)", "POST", file_jobs, 400,
         {**j, **ident(master)}, code="RECAP_INVALID_TARGET_MONTH", json={"targetMonth": "2026-13"})
    call(RECAP, "startRecapFileJob", "malformed JSON (COM_012)", "POST", file_jobs, 400, {**j, **ident(master)},
         code="COM_012", data="{bad")
    call(RECAP, "startRecapFileJob", "month never calculated (409 RECAP_NOT_CALCULATED)", "POST", file_jobs, 409,
         {**j, **ident(master)}, code="RECAP_NOT_CALCULATED", json={"targetMonth": "2020-01"})
    first_files = run_file_job(master, month)
    assert first_files["steps"][1]["readCount"] >= 1, "the month has at least the NORMAL user's recap"
    # 같은 달 다시: 모든 파일이 이미 올라갔으므로(FILES_READY) 올리는 것이 없다
    again_files = run_file_job(master, month)
    assert again_files["jobExecutionId"] != first_files["jobExecutionId"]
    assert again_files["steps"][1]["readCount"] == 0, "FILES_READY re-run must not upload again"


def run_file_job(master, month):
    """파일 작업을 시작(202)하고 끝날 때까지 상태 조회 API로 폴링한다. 끝난 실행 정보(data)를 돌려준다."""
    jobs = "/api/v1/app/userRecaps/jobs"
    started = call(RECAP, "startRecapFileJob", f"start {month}", "POST", jobs + "/files", 202,
                   {"Content-Type": "application/json", **ident(master)}, json={"targetMonth": month})
    job = started.json()["data"]
    assert started.json()["code"] == "RECAP_FILE_JOB_ACCEPTED", started.text
    assert started.headers["Location"] == f"{jobs}/{job['jobExecutionId']}", "Location is not the status URL"
    assert job["jobName"] == "recapFileJob" and job["targetMonth"] == month, "202 body does not echo the job"
    data = wait_until_done(master, job["jobExecutionId"])
    assert data["status"] == "COMPLETED", f"file job ended {data['status']}: {data.get('failureMessages')}"
    names = [st["stepName"] for st in data["steps"]]
    assert names[:2] == ["recapFilePrepareStep", "recapFileUploadStep"] and names[-1] == "recapFileCompleteStep", names
    assert all(n.startswith("recapFileWorkerStep:partition") for n in names[2:-1]), names
    upload = data["steps"][1]
    assert upload["readCount"] == upload["writeCount"], "every read recipient must be written (uploaded)"
    # 파티션 워커 step은 매니저 step이 합산하므로 job 합계는 매니저의 값과 같다 (두 번 세지 않는다)
    assert data["readCount"] == upload["readCount"] and data["writeCount"] == upload["writeCount"], data
    for field in ("createTime", "startTime", "endTime", "lastUpdated"):
        assert data[field].endswith("+09:00"), f"{field} is not a Seoul time with offset: {data[field]}"
    return data


def coverage():
    """계약의 operation과 시나리오를 맞춰 본다: 구현된 operation은 모두 시나리오가 있어야 한다."""
    ok = True
    for path, item in spec["paths"].items():
        for method, op in item.items():
            if method not in ("get", "post", "put", "patch", "delete"):
                continue
            op_id = op["operationId"]
            if op.get("x-implemented") is False:
                print(f"SKIP  {op_id} ({method.upper()} {path}): x-implemented: false")
            elif op_id not in covered:
                print(f"FAIL  {op_id} ({method.upper()} {path}): in the contract but not in the scenario")
                ok = False
    return ok


if __name__ == "__main__":
    print(f"contract {CONTRACT}\nuser={USER} auth={AUTH} running-record={RR} (401 cases: {'on' if VIA_GATEWAY else 'off, direct service ports'})")
    try:
        main()
    except (requests.RequestException, AssertionError) as e:
        results.append((False, "scenario aborted", f"{type(e).__name__}: {e}"))
    for ok, label, detail in results:
        print(("PASS  " if ok else "FAIL  ") + label + ("" if ok else f"\n        {detail}"))
    cov_ok = coverage()
    failed = sum(not ok for ok, _, _ in results)
    print(f"\n{len(results) - failed}/{len(results)} responses match the contract" + ("" if cov_ok else "; coverage gap"))
    sys.exit(0 if failed == 0 and cov_ok else 1)
