"""Server tests. Run: .venv/bin/python -m pytest -q"""
from __future__ import annotations

import json
import sys
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import server.app as appmod  # noqa: E402
from server import chatgpt_plan as cp  # noqa: E402
from server.suggest import build_user_text, parse_line  # noqa: E402

SECRETS = {"access-passcode": "open-sesame", "soniox-api-key": "sk-test"}


@pytest.fixture()
def client(monkeypatch):
    monkeypatch.setattr(appmod, "read_secret", lambda account: SECRETS[account])
    appmod._failures.clear()
    appmod._model_cache.clear()
    return TestClient(appmod.app)


def login(client):
    r = client.post("/api/login", json={"passcode": "open-sesame"})
    assert r.status_code == 200
    return r


def sse_events(text: str) -> list[dict]:
    return [json.loads(chunk[5:]) for chunk in text.split("\n\n") if chunk.startswith("data:")]


def test_index_and_health(client):
    assert client.get("/healthz").json() == {"ok": True}
    r = client.get("/")
    assert r.status_code == 200 and "EasyTalk" in r.text
    assert "/static/app.js?v=" in r.text and "/static/style.css?v=" in r.text
    version = str(appmod._asset_version())
    assert f'<meta name="asset-version" content="{version}">' in r.text
    assert f"/static/app.js?v={version}" in r.text
    assert r.headers["cache-control"] == "no-store"
    assert "/static/apple-touch-icon.png?v=" in r.text
    fav = client.get("/favicon.ico")
    assert fav.status_code == 200 and fav.headers["content-type"] == "image/png"
    assert r.headers["permissions-policy"] == "microphone=(self)"


def test_login_flow(client):
    assert client.get("/api/status").json()["authed"] is False
    assert client.post("/api/login", json={"passcode": "nope"}).status_code == 401
    r = login(client)
    cookie = r.headers["set-cookie"]
    assert "HttpOnly" in cookie and "SameSite=strict" in cookie
    assert client.get("/api/status").json()["authed"] is True
    client.post("/api/logout")
    client.cookies.clear()
    assert client.get("/api/status").json()["authed"] is False


def test_secure_cookie_behind_tunnel(client):
    r = client.post("/api/login", json={"passcode": "open-sesame"},
                    headers={"x-forwarded-proto": "https"})
    assert "Secure" in r.headers["set-cookie"]


def test_login_throttle(client):
    for _ in range(appmod._FAIL_LIMIT):
        assert client.post("/api/login", json={"passcode": "x"}).status_code == 401
    assert client.post("/api/login", json={"passcode": "open-sesame"}).status_code == 429


def test_passcode_change_logs_out(client, monkeypatch):
    login(client)
    monkeypatch.setattr(appmod, "read_secret", lambda a: "new-passcode" if a == "access-passcode" else "k")
    assert client.get("/api/status").json()["authed"] is False


def test_protected_endpoints_need_login(client):
    assert client.post("/api/soniox-key").status_code == 401
    assert client.post("/api/suggest", json={}).status_code == 401


def test_soniox_key(client, monkeypatch):
    async def fake():
        return {"api_key": "snx_temp_abc", "expires_at": "2026-10-28T23:00:00Z"}
    monkeypatch.setattr(appmod, "_create_soniox_temp_key", fake)
    login(client)
    assert client.post("/api/soniox-key").json()["api_key"] == "snx_temp_abc"


def test_soniox_request_shape(client, monkeypatch):
    seen = {}

    class FakeResp:
        status_code = 201  # Soniox answers 201 Created
        def json(self):
            return {"api_key": "snx_temp_x", "expires_at": "t"}

    class FakeClient:
        def __init__(self, *a, **k): pass
        async def __aenter__(self): return self
        async def __aexit__(self, *a): return False
        async def post(self, url, headers=None, json=None):
            seen.update(url=url, headers=headers, json=json)
            return FakeResp()

    monkeypatch.setattr(appmod.httpx, "AsyncClient", FakeClient)
    login(client)
    assert client.post("/api/soniox-key").json()["api_key"] == "snx_temp_x"
    assert seen["url"] == "https://api.soniox.com/v1/auth/temporary-api-key"
    assert seen["headers"]["Authorization"] == "Bearer sk-test"
    assert seen["json"]["usage_type"] == "transcribe_websocket"
    assert seen["json"]["single_use"] is True
    assert seen["json"]["expires_in_seconds"] == 60


def test_suggest_streams_parsed_lines(client, monkeypatch):
    captured = {}

    def fake_stream(*, model, instructions, user_text, **kw):
        captured.update(model=model, user_text=user_text)
        yield "1. Sure, I can do"
        yield " that before my break. ||| 好的，我休息前做。\n2. Can I do it after"
        yield " my break? ||| 我休息后做可以吗？\n"
        yield "Which products? ||| 哪些商品？"

    monkeypatch.setattr(appmod.cp, "stream_text", fake_stream)
    monkeypatch.setattr(appmod, "_suggest_model", lambda: "gpt-test")
    login(client)
    r = client.post("/api/suggest", json={"scene": "work", "turns": [
        {"who": "them", "text": "Could you move these to aisle five?"}]})
    events = sse_events(r.text)
    sugs = [e for e in events if e["type"] == "suggestion"]
    assert [s["en"] for s in sugs] == [
        "Sure, I can do that before my break.", "Can I do it after my break?", "Which products?"]
    assert sugs[1]["zh"] == "我休息后做可以吗？"
    assert events[-1]["type"] == "done" and events[-1]["model"] == "gpt-test"
    assert "THEM: Could you move these to aisle five?" in captured["user_text"]
    assert "supermarket" in captured["user_text"]


def test_suggest_sign_in_error_is_friendly(client, monkeypatch):
    def boom(**kw):
        raise cp.SignInRequired("HTTP 401")
        yield  # pragma: no cover
    monkeypatch.setattr(appmod.cp, "stream_text", boom)
    monkeypatch.setattr(appmod, "_suggest_model", lambda: "gpt-test")
    login(client)
    events = sse_events(client.post("/api/suggest", json={"turns": []}).text)
    assert events[-1]["type"] == "error"
    assert "chatgpt_signin.py" in events[-1]["message"]


def test_parse_line_and_prompt():
    assert parse_line("1. Sure! ||| 当然！") == {"en": "Sure!", "zh": "当然！"}
    assert parse_line("- \"Okay\" ||| 好") == {"en": "Okay", "zh": "好"}
    assert parse_line("no separator") is None
    assert parse_line("   ") is None
    text = build_user_text("unknown-scene", [{"who": "me", "text": "Hi"}, {"who": "x", "text": "  Hello   there "}])
    assert "ME: Hi" in text and "THEM: Hello there" in text
    long_turns = [{"who": "them", "text": f"t{i}"} for i in range(30)]
    assert "t17" not in build_user_text("work", long_turns) and "t29" in build_user_text("work", long_turns)


def test_stream_text_parses_sse(monkeypatch):
    class FakeResp:
        def __init__(self, lines): self.lines = lines
        def __enter__(self): return self
        def __exit__(self, *a): return False
        def __iter__(self): return iter(self.lines)

    lines = [b'event: x\n',
             b'data: {"type":"response.output_text.delta","delta":"Hi"}\n',
             b'data: {"type":"response.output_text.delta","delta":" there"}\n',
             b'data: {"type":"response.completed","response":{}}\n']
    monkeypatch.setattr(cp, "valid_access_token", lambda store=None, rejected_token=None: "tok")
    monkeypatch.setattr(cp.urllib.request, "urlopen", lambda req, timeout=60: FakeResp(lines))
    assert "".join(cp.stream_text(model="m", instructions="i", user_text="u")) == "Hi there"


def test_soniox_error_does_not_echo_body(client, monkeypatch):
    class FakeResp:
        status_code = 401
        text = '{"api_key":"should-not-leak","message":"Incorrect API key provided."}'
        def json(self):
            return {"api_key": "should-not-leak", "message": "Incorrect API key provided."}

    class FakeClient:
        def __init__(self, *a, **k): pass
        async def __aenter__(self): return self
        async def __aexit__(self, *a): return False
        async def post(self, *a, **k): return FakeResp()

    monkeypatch.setattr(appmod.httpx, "AsyncClient", FakeClient)
    login(client)
    r = client.post("/api/soniox-key")
    assert r.status_code == 502
    assert "Incorrect API key" in r.json()["detail"]
    assert "should-not-leak" not in r.text


def test_tts_proxy_and_cache(client, monkeypatch):
    calls = []

    class FakeResp:
        status_code = 200
        content = b"ID3fake-mp3"

    class FakeClient:
        def __init__(self, *a, **k): pass
        async def __aenter__(self): return self
        async def __aexit__(self, *a): return False
        async def post(self, url, headers=None, json=None):
            calls.append((url, headers, json))
            return FakeResp()

    monkeypatch.setattr(appmod.httpx, "AsyncClient", FakeClient)
    appmod._tts_cache.clear()
    assert client.post("/api/tts", json={"text": "Hi"}).status_code == 401
    login(client)
    r = client.post("/api/tts", json={"text": "  Sure,   I can.  "})
    assert r.status_code == 200 and r.content == b"ID3fake-mp3"
    assert r.headers["content-type"] == "audio/mpeg"
    url, headers, body = calls[0]
    assert url == "https://tts-rt.soniox.com/tts"
    assert headers["Authorization"] == "Bearer sk-test"
    assert body["model"] == "tts-rt-v2" and body["text"] == "Sure, I can." and body["audio_format"] == "mp3"
    client.post("/api/tts", json={"text": "Sure, I can."})
    assert len(calls) == 1  # served from cache
    assert client.post("/api/tts", json={"text": "   "}).status_code == 400


def test_suggest_language_pair(client, monkeypatch):
    seen = {}

    def fake_stream(*, model, instructions, user_text, **kw):
        seen["instructions"] = instructions
        yield "Oui, d'accord. ||| 好的。"

    monkeypatch.setattr(appmod.cp, "stream_text", fake_stream)
    monkeypatch.setattr(appmod, "_suggest_model", lambda: "gpt-test")
    login(client)
    r = client.post("/api/suggest", json={"mine": "zh", "theirs": "fr",
                                          "turns": [{"who": "them", "text": "Vous restez ce soir ?"}]})
    assert "in Canadian French" in seen["instructions"]
    assert sse_events(r.text)[0]["en"] == "Oui, d'accord."
    # Mandarin + Cantonese cannot be paired
    client.post("/api/suggest", json={"mine": "zh", "theirs": "yue", "turns": []})
    assert "in Canadian English" in seen["instructions"]
    client.post("/api/suggest", json={"mine": "zh", "theirs": "ja", "turns": []})
    assert "in Japanese" in seen["instructions"]
    # bad codes fall back to zh / en
    client.post("/api/suggest", json={"mine": "xx", "theirs": "xx", "turns": []})
    assert "Write exactly 3 replies ME could say next, in Canadian English" in seen["instructions"]


def test_polish(client, monkeypatch):
    seen = {}

    def fake_stream(*, model, instructions, user_text, **kw):
        seen.update(instructions=instructions, user_text=user_text)
        yield "我们沿着海滩散步的时候，"
        yield "开始起风了。"

    monkeypatch.setattr(appmod.cp, "stream_text", fake_stream)
    monkeypatch.setattr(appmod, "_suggest_model", lambda: "gpt-test")
    assert client.post("/api/polish", json={"text": "x"}).status_code == 401
    login(client)
    r = client.post("/api/polish", json={
        "text": "It started getting windy when we were walking along the beach.",
        "source": "en", "target": "zh", "setting": "Small talk",
        "context": ["We went to the beach."], "glossary": [{"source": "OHIP", "target": "安省医保"}]})
    assert r.status_code == 200 and r.json()["text"] == "我们沿着海滩散步的时候，开始起风了。"
    assert "into natural, fluent Simplified Chinese" in seen["instructions"]
    assert "TRANSLATE:\nIt started getting windy" in seen["user_text"]
    assert "OHIP = 安省医保" in seen["user_text"] and "We went to the beach." in seen["user_text"]
    assert client.post("/api/polish", json={"text": "hi", "source": "en", "target": "en"}).status_code == 400
    r = client.post("/api/polish", json={"text": "Bonjour", "source": "fr", "target": "yue"})
    assert r.status_code == 200 and "Cantonese" in seen["instructions"]


def test_correct(client, monkeypatch):
    seen = {}
    reply = {"out": "Yesterday I went to the store to buy some garlic."}

    def fake_stream(*, model, instructions, user_text, **kw):
        seen.update(instructions=instructions, user_text=user_text)
        yield reply["out"]

    monkeypatch.setattr(appmod.cp, "stream_text", fake_stream)
    monkeypatch.setattr(appmod, "_suggest_model", lambda: "gpt-test")
    assert client.post("/api/correct", json={"text": "x"}).status_code == 401
    login(client)
    r = client.post("/api/correct", json={"text": "Yesterday I go to store for buy got it.",
                                          "setting": "Grocery store", "context": ["Do you need anything?"]})
    assert r.status_code == 200 and r.json()["text"] == "Yesterday I went to the store to buy some garlic."
    assert "English editor" in seen["instructions"]
    assert "FIX:\nYesterday I go to store" in seen["user_text"] and "Do you need anything?" in seen["user_text"]
    reply["out"] = "OK"
    assert client.post("/api/correct", json={"text": "Thank you."}).json()["text"] is None
    reply["out"] = "thank you!"   # only case/punctuation differ
    assert client.post("/api/correct", json={"text": "Thank you."}).json()["text"] is None
    assert client.post("/api/correct", json={"text": "  "}).status_code == 400


def test_tts_language(client, monkeypatch):
    calls = []

    class FakeResp:
        status_code = 200
        content = b"ID3"

    class FakeClient:
        def __init__(self, *a, **k): pass
        async def __aenter__(self): return self
        async def __aexit__(self, *a): return False
        async def post(self, url, headers=None, json=None):
            calls.append(json)
            return FakeResp()

    monkeypatch.setattr(appmod.httpx, "AsyncClient", FakeClient)
    appmod._tts_cache.clear()
    login(client)
    client.post("/api/tts", json={"text": "Merci", "lang": "fr"})
    client.post("/api/tts", json={"text": "Merci", "lang": "en"})
    client.post("/api/tts", json={"text": "سلام", "lang": "fa"})
    client.post("/api/tts", json={"text": "Xin chào", "lang": "vi"})
    assert [c["language"] for c in calls] == ["fr", "en", "fa", "vi"]


def test_spanish_and_catalog(client, monkeypatch):
    seen = {}

    def fake_stream(*, model, instructions, user_text, **kw):
        seen["instructions"] = instructions
        yield "Sí, claro. ||| 好的，当然。"

    monkeypatch.setattr(appmod.cp, "stream_text", fake_stream)
    monkeypatch.setattr(appmod, "_suggest_model", lambda: "gpt-test")
    login(client)
    client.post("/api/suggest", json={"mine": "zh", "theirs": "es", "turns": []})
    assert "in Spanish (Latin American)" in seen["instructions"]
    client.post("/api/suggest", json={"mine": "zh", "theirs": "sw", "turns": []})
    assert "in Swahili" in seen["instructions"]
    assert len(appmod.LANGS) == 61


def test_phrases(client, monkeypatch):
    calls = []

    def fake_stream(*, model, instructions, user_text, **kw):
        calls.append((instructions, user_text))
        for i in range(6):
            yield f"Lebel {i} ||| Sentensi {i}\n"

    monkeypatch.setattr(appmod.cp, "stream_text", fake_stream)
    monkeypatch.setattr(appmod, "_suggest_model", lambda: "gpt-test")
    appmod._phrase_cache.clear()
    assert client.post("/api/phrases", json={"lang": "sw"}).status_code == 401
    login(client)
    r = client.post("/api/phrases", json={"lang": "es"})
    assert r.json()["phrases"][0][0] == "Repetir" and not calls  # built-in, no ChatGPT
    r = client.post("/api/phrases", json={"lang": "sw"})
    assert r.status_code == 200 and len(r.json()["phrases"]) == 6
    assert "my Swahili isn't great" in calls[0][1]
    client.post("/api/phrases", json={"lang": "sw"})
    assert len(calls) == 1  # cached
    assert client.post("/api/phrases", json={"lang": "xx"}).status_code == 400


def test_ask(client, monkeypatch):
    seen = {}

    def fake_stream(*, model, instructions, user_text, **kw):
        seen.update(instructions=instructions, user_text=user_text)
        yield "酸甜辣椒酱是"
        yield "一种泰式蘸酱。"

    monkeypatch.setattr(appmod.cp, "stream_text", fake_stream)
    monkeypatch.setattr(appmod, "_suggest_model", lambda: "gpt-test")
    assert client.post("/api/ask", json={"original": "x"}).status_code == 401
    login(client)
    r = client.post("/api/ask", json={
        "original": "What is the sour sweet chili sauce?", "translation": "什么是酸甜辣椒酱？",
        "mine": "zh", "setting": "Shopping", "context": ["THEM: Hoisin."],
        "history": [{"q": "What is the sour sweet chili sauce?", "a": "一种蘸酱。"}],
        "follow_up": "T&T 有卖吗？"})
    events = sse_events(r.text)
    assert "".join(e["text"] for e in events if e["type"] == "delta") == "酸甜辣椒酱是一种泰式蘸酱。"
    assert events[-1]["type"] == "done"
    assert "Reply in Simplified Chinese" in seen["instructions"]
    for part in ["THEM: Hoisin.", "sour sweet chili sauce", "什么是酸甜辣椒酱", "You: 一种蘸酱。", "User follow-up: T&T 有卖吗？"]:
        assert part in seen["user_text"], part
    assert client.post("/api/ask", json={"original": "  "}).status_code == 400



def test_minutes(client, monkeypatch):
    seen = {}

    def fake_stream(*, model, instructions, user_text, **kw):
        seen.update(instructions=instructions, user_text=user_text)
        yield "# 排班会议\n"
        yield "## 摘要\n下周加开晚班。"

    monkeypatch.setattr(appmod.cp, "stream_text", fake_stream)
    monkeypatch.setattr(appmod, "_suggest_model", lambda: "gpt-test")
    body = {"mine": "zh", "topic": "Schedule", "date": "2026-11-15 10:00",
            "lines": [{"speaker": "发言人 1", "text": "We need an evening shift next week.",
                       "translation": "下周我们需要加一个晚班。"},
                      {"speaker": "发言人 2", "text": "I can do Tuesday."}, {"speaker": "x", "text": "  "}]}
    assert client.post("/api/minutes", json=body).status_code == 401
    login(client)
    events = sse_events(client.post("/api/minutes", json=body).text)
    assert "".join(e["text"] for e in events if e["type"] == "delta") == "# 排班会议\n## 摘要\n下周加开晚班。"
    assert events[-1]["type"] == "done"
    assert "minutes in Simplified Chinese" in seen["instructions"]
    for part in ["Meeting topic (given by the user): Schedule", "Date: 2026-11-15 10:00",
                 "[发言人 1] We need an evening shift next week.", "(下周我们需要加一个晚班。)", "[发言人 2] I can do Tuesday."]:
        assert part in seen["user_text"], part
    assert "[x]" not in seen["user_text"]
    assert client.post("/api/minutes", json={"lines": []}).status_code == 400


def test_translate_typed(client, monkeypatch):
    seen = {}
    replies = iter(["en\nI have another task right now.", "zh\n我明白了。", "nonsense", "en\nPara one.\n\n\nPara two\nline two."])

    def fake_stream(*, model, instructions, user_text, **kw):
        seen.update(instructions=instructions, user_text=user_text)
        yield next(replies)

    monkeypatch.setattr(appmod.cp, "stream_text", fake_stream)
    monkeypatch.setattr(appmod, "_suggest_model", lambda: "gpt-test")
    assert client.post("/api/translate", json={"text": "x"}).status_code == 401
    login(client)
    r = client.post("/api/translate", json={"text": "我现在手头还有别的活。", "mine": "zh", "theirs": "en"})
    assert r.json() == {"target": "en", "text": "I have another task right now."}
    assert "user's language is Simplified Chinese" in seen["instructions"]
    assert "TRANSLATE:\n我现在手头还有别的活。" in seen["user_text"]
    r = client.post("/api/translate", json={"text": "Got it.", "mine": "zh", "theirs": "en"})
    assert r.json()["target"] == "zh"
    assert client.post("/api/translate", json={"text": "?", "mine": "zh", "theirs": "en"}).status_code == 502
    assert client.post("/api/translate", json={"text": "  "}).status_code == 400
    long_text = "第一段。" * 300 + "\n" + "最后一句。"
    r_long = client.post("/api/translate", json={"text": long_text, "mine": "zh", "theirs": "en"})
    assert seen["user_text"].endswith("最后一句。")
    assert r_long.json()["text"] == "Para one.\nPara two\nline two."
    assert "Never shorten" in seen["instructions"]
