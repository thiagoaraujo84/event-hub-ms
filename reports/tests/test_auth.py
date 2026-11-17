import json
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from uuid import uuid4

import jwt
import pytest
from cryptography.hazmat.primitives.asymmetric import rsa

from eventhub_reports.auth import AuthenticationError, TokenVerifier


@pytest.fixture(scope="module")
def signing():
    private_key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    jwk = json.loads(jwt.algorithms.RSAAlgorithm.to_jwk(private_key.public_key()))
    jwk.update({"kid": "reports-test-key", "use": "sig", "alg": "RS256"})
    requests = []

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            requests.append(self.path)
            self.send_response(200 if self.path == "/jwks" else 503)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(json.dumps({"keys": [jwk]}).encode())

        def log_message(self, *args):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        yield private_key, f"http://127.0.0.1:{server.server_port}", requests
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=3)


def token(signing, **overrides):
    claims = {
        "iss": "https://issuer.example.invalid/realm",
        "sub": str(uuid4()),
        "exp": int(time.time()) + 300,
        "realm_access": {"roles": ["ORGANIZER"]},
    }
    claims.update(overrides)
    return jwt.encode(claims, signing[0], algorithm="RS256", headers={"kid": "reports-test-key"})


@pytest.mark.parametrize(
    "claims",
    [
        {"exp": 1},
        {"iss": "https://other.example.invalid"},
        {"sub": "not-a-uuid"},
        {"nbf": 4102444800},
        {"sub": None},
    ],
)
async def test_signed_invalid_claims_are_rejected(signing, claims):
    verifier = TokenVerifier("https://issuer.example.invalid/realm", signing[1] + "/jwks")
    with pytest.raises(AuthenticationError) as error:
        await verifier.verify(token(signing, **claims))
    assert error.value.status == 401


async def test_jwks_cache_avoids_a_request_for_every_call(signing):
    verifier = TokenVerifier("https://issuer.example.invalid/realm", signing[1] + "/jwks")
    before = len(signing[2])
    await verifier.verify(token(signing))
    await verifier.verify(token(signing))
    assert len(signing[2]) == before + 1


async def test_jwks_unavailable_is_503(signing):
    verifier = TokenVerifier("https://issuer.example.invalid/realm", signing[1] + "/unavailable")
    with pytest.raises(AuthenticationError) as error:
        await verifier.verify(token(signing))
    assert error.value.status == 503


async def test_wrong_signature_is_rejected(signing):
    other_key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    forged = jwt.encode(
        {"iss": "https://issuer.example.invalid/realm", "sub": str(uuid4()), "exp": int(time.time()) + 300},
        other_key,
        algorithm="RS256",
        headers={"kid": "reports-test-key"},
    )
    verifier = TokenVerifier("https://issuer.example.invalid/realm", signing[1] + "/jwks")
    with pytest.raises(AuthenticationError):
        await verifier.verify(forged)


async def test_symmetric_algorithm_is_rejected_before_jwks(signing):
    forged = jwt.encode({"sub": str(uuid4()), "exp": int(time.time()) + 300}, uuid4().hex, algorithm="HS256")
    verifier = TokenVerifier("https://issuer.example.invalid/realm", signing[1] + "/jwks")
    before = len(signing[2])
    with pytest.raises(AuthenticationError):
        await verifier.verify(forged)
    assert len(signing[2]) == before
