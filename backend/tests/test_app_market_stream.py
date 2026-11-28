import asyncio
import json
import time

import pytest
from fastapi.testclient import TestClient

from rovexquant.auth import AppAuthError, issue_app_session, verify_app_session
from rovexquant.api.routers import market as market_routes
from rovexquant.api.main import app
from rovexquant.market_data import upstox_market_data_pb2
from rovexquant.market_data.streaming import _INSTRUMENT_KEY, decode_feed_message


def configure(monkeypatch):
    monkeypatch.setenv("QUANT_APP_USERNAME", "quant-user")
    monkeypatch.setenv("QUANT_APP_PASSWORD", "long-test-password")
    monkeypatch.setenv("QUANT_APP_SESSION_SIGNING_KEY", "s" * 48)


def test_app_session_is_signed_and_expires(monkeypatch):
    configure(monkeypatch)
    token, lifetime = issue_app_session("quant-user", "long-test-password")
    assert 300 <= lifetime <= 86400
    assert verify_app_session(token)["sub"] == "quant-user"


def test_app_session_rejects_wrong_password_and_tampering(monkeypatch):
    configure(monkeypatch)
    with pytest.raises(AppAuthError):
        issue_app_session("quant-user", "wrong-password")
    token, _ = issue_app_session("quant-user", "long-test-password")
    with pytest.raises(AppAuthError):
        verify_app_session(token[:-1] + ("A" if token[-1] != "A" else "B"))


def test_app_login_and_protected_market_providers(monkeypatch):
    configure(monkeypatch)
    client = TestClient(app)
    denied = client.get("/api/v1/app/market/providers")
    assert denied.status_code == 401
    login = client.post("/api/v1/auth/session", json={
        "username": "quant-user", "password": "long-test-password"
    })
    assert login.status_code == 200
    token = login.json()["access_token"]
    response = client.get("/api/v1/app/market/providers", headers={
        "Authorization": f"Bearer {token}"
    })
    assert response.status_code == 200
    assert "token" not in response.text.lower()


def test_protobuf_market_feed_decodes_to_normalized_json():
    response = upstox_market_data_pb2.FeedResponse()
    response.type = upstox_market_data_pb2.live_feed
    response.currentTs = int(time.time() * 1000)
    feed = response.feeds["NSE_INDEX|Nifty 50"]
    feed.fullFeed.indexFF.ltpc.ltp = 24100.5
    feed.fullFeed.indexFF.ltpc.cp = 24000.0
    feed.fullFeed.indexFF.ltpc.ltt = int(time.time() * 1000)
    feed.fullFeed.indexFF.ltpc.ltq = 0
    decoded = decode_feed_message(response.SerializeToString())
    assert decoded["type"] == "live_feed"
    quote = decoded["quotes"][0]
    assert quote["instrument_key"] == "NSE_INDEX|Nifty 50"
    assert quote["last_price"] == 24100.5
    assert quote["net_change"] == 100.5
    assert quote["quality"] == "VALID"



def test_app_index_master_requires_session_and_returns_verified_keys(monkeypatch):
    configure(monkeypatch)

    async def fake_master():
        return [{
            "instrument_key": "NSE_INDEX|Nifty 50",
            "name": "Nifty 50",
            "trading_symbol": "Nifty 50",
        }]

    monkeypatch.setattr(market_routes, "get_nse_index_instruments", fake_master)
    client = TestClient(app)
    assert client.get("/api/v1/app/market/index-instruments").status_code == 401
    token, _ = issue_app_session("quant-user", "long-test-password")
    response = client.get("/api/v1/app/market/index-instruments", headers={
        "Authorization": f"Bearer {token}"
    })
    assert response.status_code == 200
    assert response.json()["instruments"][0]["instrument_key"] == "NSE_INDEX|Nifty 50"


def test_websocket_route_authenticates_and_forwards_market_ticks(monkeypatch):
    configure(monkeypatch)
    token, _ = issue_app_session("quant-user", "long-test-password")

    async def fake_stream(websocket, keys, mode):
        assert keys == ["NSE_INDEX|Nifty 50"]
        assert mode == "full"
        await websocket.send_json({"type": "live_feed", "quotes": [{
            "instrument_key": "NSE_INDEX|Nifty 50", "last_price": 24000.0
        }]})
        await websocket.close(code=1000)

    monkeypatch.setattr(market_routes, "stream_upstox_market_data", fake_stream)
    client = TestClient(app)
    with client.websocket_connect(
        "/api/v1/app/market/stream",
        headers={"Authorization": f"Bearer {token}"},
    ) as websocket:
        websocket.send_json({"instrument_keys": ["NSE_INDEX|Nifty 50"], "mode": "full"})
        message = websocket.receive_json()
        assert message["type"] == "live_feed"
        assert message["quotes"][0]["last_price"] == 24000.0


def test_websocket_route_rejects_missing_session():
    client = TestClient(app)
    with pytest.raises(Exception):
        with client.websocket_connect("/api/v1/app/market/stream"):
            pass


def test_stream_bridge_performs_authorized_v3_subscription_and_decodes_tick(monkeypatch):
    from rovexquant.market_data import streaming
    from rovexquant.market_data import upstox_credentials

    response = upstox_market_data_pb2.FeedResponse()
    response.type = upstox_market_data_pb2.live_feed
    response.currentTs = int(time.time() * 1000)
    ltpc = response.feeds["NSE_INDEX|Nifty 50"].fullFeed.indexFF.ltpc
    ltpc.ltp = 24000.0
    ltpc.cp = 23900.0
    ltpc.ltt = int(time.time() * 1000)
    equity_ltpc = response.feeds["NSE_EQ|INE002A01018"].ltpc
    equity_ltpc.ltp = 1500.0
    equity_ltpc.cp = 1490.0
    equity_ltpc.ltt = int(time.time() * 1000)
    payload = response.SerializeToString()

    class FakeHttpResponse:
        status_code = 200
        def json(self):
            return {"data": {"authorized_redirect_uri": "wss://stream.upstox.test/one-time"}}

    class FakeHttpClient:
        async def __aenter__(self):
            return self
        async def __aexit__(self, *_args):
            return None
        async def get(self, url, headers):
            assert url.endswith("/v3/feed/market-data-feed/authorize")
            assert headers["Authorization"] == "Bearer fake-analytics-token"
            assert headers["Accept"] == "application/json"
            return FakeHttpResponse()

    class FakeUpstream:
        def __init__(self):
            self.sent = []
        async def send(self, message):
            self.sent.append(message)
        def __aiter__(self):
            async def messages():
                yield payload
            return messages()

    class FakeUpstreamContext:
        def __init__(self):
            self.connection = FakeUpstream()
        async def __aenter__(self):
            return self.connection
        async def __aexit__(self, *_args):
            return None

    class FakeClientWebSocket:
        def __init__(self):
            self.messages = []
        async def send_json(self, message):
            self.messages.append(message)
        async def receive(self):
            await asyncio.Future()

    context = FakeUpstreamContext()
    monkeypatch.setattr(upstox_credentials, "get_upstox_analytics_token", lambda: "fake-analytics-token")
    monkeypatch.setattr(streaming.httpx, "AsyncClient", lambda **_kwargs: FakeHttpClient())
    monkeypatch.setattr(streaming.websockets, "connect", lambda *_args, **_kwargs: context)
    client_socket = FakeClientWebSocket()

    asyncio.run(streaming.stream_upstox_market_data(
        client_socket, ["NSE_INDEX|Nifty 50", "NSE_EQ|INE002A01018"], "ltpc"
    ))
    assert isinstance(context.connection.sent[0], bytes), "Upstox V3 control messages must use a binary WebSocket frame"
    subscription = json.loads(context.connection.sent[0].decode("utf-8"))
    assert subscription["method"] == "sub"
    assert subscription["data"] == {
        "mode": "ltpc",
        "instrumentKeys": ["NSE_INDEX|Nifty 50", "NSE_EQ|INE002A01018"],
    }
    quotes_by_key = {
        quote["instrument_key"]: quote for quote in client_socket.messages[0]["quotes"]
    }
    assert quotes_by_key["NSE_INDEX|Nifty 50"]["last_price"] == 24000.0
    assert quotes_by_key["NSE_EQ|INE002A01018"]["last_price"] == 1500.0


def test_stream_bridge_rejects_unapproved_instrument_keys_before_network(monkeypatch):
    from rovexquant.market_data import upstox_credentials
    from rovexquant.market_data.streaming import StreamError, stream_upstox_market_data

    monkeypatch.setattr(upstox_credentials, "get_upstox_analytics_token", lambda: "fake-analytics-token")
    with pytest.raises(StreamError, match="Only verified NSE index or equity"):
        asyncio.run(stream_upstox_market_data(object(), ["BSE_INDEX|SENSEX"], "full"))



def test_mobile_session_validation_endpoint(monkeypatch):
    configure(monkeypatch)
    client = TestClient(app)
    assert client.get("/api/v1/app/auth/session").status_code == 401
    token, _ = issue_app_session("quant-user", "long-test-password")
    response = client.get("/api/v1/app/auth/session", headers={
        "Authorization": f"Bearer {token}"
    })
    assert response.status_code == 200
    assert response.json()["authenticated"] is True
    assert isinstance(response.json()["expires_at"], int)
    assert "access_token" not in response.text


def test_mobile_session_validation_rejects_expired_token(monkeypatch):
    configure(monkeypatch)
    import base64
    import hashlib
    import hmac
    import json

    header = base64.urlsafe_b64encode(b'{"alg":"HS256","typ":"JWT"}').rstrip(b"=").decode()
    payload_data = {
        "iss": "quant-api", "aud": "quant-mobile", "sub": "quant-user",
        "iat": int(time.time()) - 600, "exp": int(time.time()) - 1,
    }
    payload = base64.urlsafe_b64encode(
        json.dumps(payload_data, separators=(",", ":"), sort_keys=True).encode()
    ).rstrip(b"=").decode()
    signing_input = f"{header}.{payload}".encode()
    signature = base64.urlsafe_b64encode(
        hmac.new(b"s" * 48, signing_input, hashlib.sha256).digest()
    ).rstrip(b"=").decode()
    response = TestClient(app).get(
        "/api/v1/app/auth/session",
        headers={"Authorization": f"Bearer {header}.{payload}.{signature}"},
    )
    assert response.status_code == 401



def test_app_equity_master_requires_session_and_returns_verified_nse_equities(monkeypatch):
    configure(monkeypatch)

    async def fake_master():
        return [{
            "instrument_key": "NSE_EQ|INE002A01018",
            "name": "RELIANCE INDUSTRIES LTD",
            "trading_symbol": "RELIANCE",
            "isin": "INE002A01018",
        }]

    monkeypatch.setattr(market_routes, "get_nse_equity_instruments", fake_master)
    client = TestClient(app)
    assert client.get("/api/v1/app/market/equity-instruments").status_code == 401
    token, _ = issue_app_session("quant-user", "long-test-password")
    response = client.get(
        "/api/v1/app/market/equity-instruments",
        headers={"Authorization": f"Bearer {token}"},
    )
    assert response.status_code == 200
    assert response.json()["data_mode"] == "INSTRUMENT_REFERENCE"
    assert response.json()["instruments"][0]["instrument_key"] == "NSE_EQ|INE002A01018"


def test_upstox_stream_authorization_classifies_transient_upstream_failures(monkeypatch):
    from rovexquant.market_data import streaming, upstox_credentials
    from rovexquant.market_data.streaming import StreamError

    class FakeResponse:
        status_code = 503

    class FakeHttpClient:
        async def __aenter__(self):
            return self
        async def __aexit__(self, *_args):
            return None
        async def get(self, *_args, **_kwargs):
            return FakeResponse()

    monkeypatch.setattr(upstox_credentials, "get_upstox_analytics_token", lambda: "fake-analytics-token")
    monkeypatch.setattr(streaming.httpx, "AsyncClient", lambda **_kwargs: FakeHttpClient())
    with pytest.raises(StreamError) as failure:
        asyncio.run(streaming.stream_upstox_market_data(
            object(), ["NSE_INDEX|Nifty 50"], "ltpc"
        ))
    assert failure.value.retryable is True


def test_upstox_stream_authorization_does_not_retry_rejected_credentials(monkeypatch):
    from rovexquant.market_data import streaming, upstox_credentials
    from rovexquant.market_data.streaming import StreamError

    class FakeResponse:
        status_code = 401

    class FakeHttpClient:
        async def __aenter__(self):
            return self
        async def __aexit__(self, *_args):
            return None
        async def get(self, *_args, **_kwargs):
            return FakeResponse()

    monkeypatch.setattr(upstox_credentials, "get_upstox_analytics_token", lambda: "fake-analytics-token")
    monkeypatch.setattr(streaming.httpx, "AsyncClient", lambda **_kwargs: FakeHttpClient())
    with pytest.raises(StreamError) as failure:
        asyncio.run(streaming.stream_upstox_market_data(
            object(), ["NSE_INDEX|Nifty 50"], "ltpc"
        ))
    assert failure.value.retryable is False


def test_market_websocket_uses_retryable_close_for_temporary_provider_failure(monkeypatch):
    from starlette.websockets import WebSocketDisconnect
    from rovexquant.market_data.streaming import StreamError

    configure(monkeypatch)
    token, _ = issue_app_session("quant-user", "long-test-password")

    async def temporary_failure(*_args, **_kwargs):
        raise StreamError("Upstox temporarily unavailable", retryable=True)

    monkeypatch.setattr(market_routes, "stream_upstox_market_data", temporary_failure)
    client = TestClient(app)
    with client.websocket_connect(
        "/api/v1/app/market/stream",
        headers={"Authorization": f"Bearer {token}"},
    ) as websocket:
        websocket.send_json({"instrument_keys": ["NSE_INDEX|Nifty 50"], "mode": "ltpc"})
        message = websocket.receive_json()
        assert message["type"] == "error"
        assert message["retryable"] is True
        with pytest.raises(WebSocketDisconnect) as closed:
            websocket.receive_json()
        assert closed.value.code == 1013

def _signed_test_token(header: object, payload: object, secret: bytes = b"s" * 48) -> str:
    import base64
    import hashlib
    import hmac

    def segment(value: object) -> str:
        return base64.urlsafe_b64encode(
            json.dumps(value, separators=(",", ":"), sort_keys=True).encode()
        ).rstrip(b"=").decode()

    header_part = segment(header)
    payload_part = segment(payload)
    signing_input = f"{header_part}.{payload_part}".encode("ascii")
    signature = base64.urlsafe_b64encode(
        hmac.new(secret, signing_input, hashlib.sha256).digest()
    ).rstrip(b"=").decode()
    return f"{header_part}.{payload_part}.{signature}"


def test_app_session_rejects_malformed_and_non_object_claims(monkeypatch):
    configure(monkeypatch)
    for token in ("", "one.segment", "one.two.three.four", "a.%!.c"):
        with pytest.raises(AppAuthError):
            verify_app_session(token)

    valid_header = {"alg": "HS256", "typ": "JWT"}
    for payload in ([], "not-an-object", None):
        with pytest.raises(AppAuthError):
            verify_app_session(_signed_test_token(valid_header, payload))


def test_app_session_rejects_wrong_header_and_boolean_timestamps(monkeypatch):
    configure(monkeypatch)
    now = int(time.time())
    base_claims = {
        "iss": "quant-api", "aud": "quant-mobile", "sub": "quant-user",
        "iat": now, "exp": now + 600,
    }
    with pytest.raises(AppAuthError):
        verify_app_session(_signed_test_token(
            {"alg": "none", "typ": "JWT"}, base_claims
        ))
    for field in ("iat", "exp"):
        claims = dict(base_claims)
        claims[field] = True
        with pytest.raises(AppAuthError):
            verify_app_session(_signed_test_token(
                {"alg": "HS256", "typ": "JWT"}, claims
            ))


def test_app_session_rejects_not_before_and_excessive_lifetime(monkeypatch):
    configure(monkeypatch)
    now = int(time.time())
    header = {"alg": "HS256", "typ": "JWT"}
    claims = {
        "iss": "quant-api", "aud": "quant-mobile", "sub": "quant-user",
        "iat": now, "exp": now + 600, "nbf": now + 120,
    }
    with pytest.raises(AppAuthError):
        verify_app_session(_signed_test_token(header, claims))
    claims["nbf"] = now
    claims["exp"] = now + 86401
    with pytest.raises(AppAuthError):
        verify_app_session(_signed_test_token(header, claims))


def test_app_session_signing_key_requires_at_least_32_utf8_bytes(monkeypatch):
    configure(monkeypatch)
    monkeypatch.setenv("QUANT_APP_SESSION_SIGNING_KEY", "short")
    with pytest.raises(AppAuthError) as error:
        issue_app_session("quant-user", "long-test-password")
    assert error.value.status_code == 503

    # The policy is byte-based, not a count of Unicode code points.
    monkeypatch.setenv("QUANT_APP_SESSION_SIGNING_KEY", "é" * 16)
    token, _ = issue_app_session("quant-user", "long-test-password")
    assert verify_app_session(token)["sub"] == "quant-user"


def test_login_rate_limit_throttles_failed_attempts_even_with_spoofed_forwarded_ips(monkeypatch):
    from rovexquant.security.request_controls import rate_limiter

    configure(monkeypatch)
    rate_limiter.clear()
    client = TestClient(app)
    try:
        responses = [
            client.post(
                "/api/v1/auth/session",
                json={"username": "quant-user", "password": "incorrect-password"},
                headers={"X-Forwarded-For": f"198.51.100.{index}"},
            )
            for index in range(6)
        ]
        assert [response.status_code for response in responses[:5]] == [401] * 5
        assert responses[5].status_code == 429
        assert int(responses[5].headers["Retry-After"]) >= 1
    finally:
        rate_limiter.clear()


def test_full_feed_decodes_depth_ohlc_volume_oi_and_greeks():
    response = upstox_market_data_pb2.FeedResponse()
    response.type = upstox_market_data_pb2.live_feed
    response.currentTs = int(time.time() * 1000)
    market = response.feeds["NSE_EQ|INE002A01018"].fullFeed.marketFF
    market.ltpc.ltp = 1505.0
    market.ltpc.cp = 1490.0
    market.ltpc.ltt = int(time.time() * 1000)
    market.ltpc.ltq = 12
    market.atp = 1498.25
    market.vtt = 987654
    market.oi = 120000.0
    market.iv = 18.5
    market.tbq = 45600
    market.tsq = 32100
    market.iep = 1501.0
    market.rp = 1490.0
    market.ieq = 250
    market.iiqTotal = -75
    market.iiqM = -20
    market.casEligible = True
    level = market.marketLevel.bidAskQuote.add()
    level.bidP = 1504.5
    level.bidQ = 100
    level.askP = 1505.5
    level.askQ = 200
    candle = market.marketOHLC.ohlc.add()
    candle.interval = "1d"
    candle.open = 1492.0
    candle.high = 1510.0
    candle.low = 1488.0
    candle.close = 1505.0
    candle.vol = 987654
    candle.ts = int(time.time() * 1000)
    market.optionGreeks.delta = 0.52
    market.optionGreeks.theta = -4.2
    market.optionGreeks.gamma = 0.0
    market.optionGreeks.vega = 8.1
    market.optionGreeks.rho = 0.7

    quote = decode_feed_message(response.SerializeToString())["quotes"][0]
    assert quote["feed_mode"] == "fullFeed"
    assert quote["last_trade_quantity"] == 12
    assert quote["average_traded_price"] == 1498.25
    assert quote["volume_traded_today"] == 987654
    assert quote["open_interest"] == 120000.0
    assert quote["implied_volatility"] == 18.5
    assert quote["total_buy_quantity"] == 45600
    assert quote["total_sell_quantity"] == 32100
    assert quote["indicative_equilibrium_price"] == 1501.0
    assert quote["total_imbalance_quantity"] == -75
    assert quote["cas_eligible"] is True
    assert quote["market_depth"] == [{
        "bid_price": 1504.5, "bid_quantity": 100,
        "ask_price": 1505.5, "ask_quantity": 200,
    }]
    assert quote["ohlc"][0]["interval"] == "1d"
    assert quote["ohlc"][0]["volume"] == 987654
    assert quote["option_greeks"]["delta"] == 0.52
    assert quote["option_greeks"]["theta"] == -4.2
    assert quote["option_greeks"]["gamma"] == 0.0


def test_index_full_feed_decodes_intraday_ohlc_without_equity_depth():
    response = upstox_market_data_pb2.FeedResponse()
    response.type = upstox_market_data_pb2.initial_feed
    index = response.feeds["NSE_INDEX|Nifty 50"].fullFeed.indexFF
    index.ltpc.ltp = 24500.0
    index.ltpc.cp = 24400.0
    index.ltpc.ltt = int(time.time() * 1000)
    candle = index.marketOHLC.ohlc.add()
    candle.interval = "I1"
    candle.open = 24495.0
    candle.high = 24502.0
    candle.low = 24493.0
    candle.close = 24500.0
    candle.vol = 0
    candle.ts = int(time.time() * 1000)

    quote = decode_feed_message(response.SerializeToString())["quotes"][0]
    assert quote["ohlc"][0]["interval"] == "I1"
    assert quote["ohlc"][0]["volume"] == 0
    assert "market_depth" not in quote


def test_market_info_message_preserves_segment_and_cas_status():
    response = upstox_market_data_pb2.FeedResponse()
    response.type = upstox_market_data_pb2.market_info
    response.currentTs = int(time.time() * 1000)
    response.marketInfo.segmentStatus["NSE_EQ"] = upstox_market_data_pb2.NORMAL_OPEN
    response.marketInfo.casMarketStatus["NSE_EQ"].status = "OPEN"
    response.marketInfo.casMarketStatus["NSE_EQ"].updatedTime = int(time.time() * 1000)

    decoded = decode_feed_message(response.SerializeToString())
    assert decoded["type"] == "market_info"
    assert decoded["market_info"]["segment_status"]["NSE_EQ"] == "NORMAL_OPEN"
    assert decoded["market_info"]["cas_market_status"]["NSE_EQ"]["status"] == "OPEN"
    assert decoded["quotes"] == []

def test_decoder_rejects_non_finite_ltp_and_filters_non_finite_greeks():
    response = upstox_market_data_pb2.FeedResponse()
    response.type = upstox_market_data_pb2.live_feed
    bad = response.feeds["NSE_EQ|INE002A01018"].ltpc
    bad.ltp = float("nan")
    bad.ltt = int(time.time() * 1000)

    good = response.feeds["NSE_EQ|INE040A01034"].fullFeed.marketFF
    good.ltpc.ltp = 2500.0
    good.ltpc.cp = 2490.0
    good.ltpc.ltt = int(time.time() * 1000)
    good.optionGreeks.delta = float("nan")
    good.optionGreeks.gamma = 0.0

    decoded = decode_feed_message(response.SerializeToString())
    assert len(decoded["quotes"]) == 1
    assert decoded["quotes"][0]["instrument_key"] == "NSE_EQ|INE040A01034"
    assert decoded["quotes"][0]["option_greeks"] == {
        "theta": 0.0, "gamma": 0.0, "vega": 0.0, "rho": 0.0
    }

def test_market_stream_accepts_equity_and_etf_isin_prefixes():
    assert _INSTRUMENT_KEY.fullmatch("NSE_EQ|INE002A01018")
    assert _INSTRUMENT_KEY.fullmatch("NSE_EQ|INF204KB17I5")
    assert _INSTRUMENT_KEY.fullmatch("NSE_INDEX|Nifty 50")
    assert not _INSTRUMENT_KEY.fullmatch("NSE_EQ|INF204KB17I")

def test_sparse_full_feed_preserves_protobuf_presence_for_depth_and_ohlc():
    response = upstox_market_data_pb2.FeedResponse()
    response.type = upstox_market_data_pb2.live_feed
    market = response.feeds["NSE_EQ|INE002A01018"].fullFeed.marketFF
    market.ltpc.ltp = 1505.0
    market.ltpc.cp = 1490.0
    market.ltpc.ltt = int(time.time() * 1000)

    sparse = decode_feed_message(response.SerializeToString())["quotes"][0]
    assert "market_depth" not in sparse
    assert "ohlc" not in sparse

    market.marketLevel.SetInParent()
    market.marketOHLC.SetInParent()
    explicit_empty = decode_feed_message(response.SerializeToString())["quotes"][0]
    assert explicit_empty["market_depth"] == []
    assert explicit_empty["ohlc"] == []

