import httpx
import pytest

from eventhub_notifications.keycloak import KeycloakClient, ResolutionError


def client(handler):
    http = httpx.AsyncClient(transport=httpx.MockTransport(handler), follow_redirects=False)
    return KeycloakClient(http, "http://keycloak:8080/auth", "eventhub", "notifications-service", "sentinel")


async def test_resolves_only_from_admin_api():
    requests = []

    def handler(request):
        requests.append(request)
        if request.url.path.endswith("/token"):
            assert b"grant_type=client_credentials" in request.content
            return httpx.Response(200, json={"access_token": "opaque"})
        assert request.headers["Authorization"] == "Bearer opaque"
        return httpx.Response(200, json={"email": "user@example.invalid"})

    kc = client(handler)
    async with kc.http:
        assert await kc.resolve("00000000-0000-4000-8000-000000000001") == "user@example.invalid"
    assert requests[1].url.path.endswith("/admin/realms/eventhub/users/00000000-0000-4000-8000-000000000001")


@pytest.mark.parametrize(
    "status,body,code",
    [
        (404, {}, "RECIPIENT_NOT_FOUND"),
        (200, {}, "RECIPIENT_EMAIL_MISSING"),
        (200, {"email": "bad"}, "RECIPIENT_EMAIL_MISSING"),
        (503, {}, "KEYCLOAK_UNAVAILABLE"),
        (403, {}, "KEYCLOAK_AUTH_FAILED"),
    ],
)
async def test_sanitized_failure(status, body, code):
    def handler(request):
        if request.url.path.endswith("/token"):
            return httpx.Response(200, json={"access_token": "secret-token"})
        return httpx.Response(status, json=body)

    kc = client(handler)
    async with kc.http:
        with pytest.raises(ResolutionError) as exc:
            await kc.resolve("id")
    assert str(exc.value) == code
    assert "secret-token" not in str(exc.value)


async def test_token_timeout_is_sanitized():
    def handler(request):
        raise httpx.ReadTimeout("secret response")

    kc = client(handler)
    async with kc.http:
        with pytest.raises(ResolutionError, match="KEYCLOAK_UNAVAILABLE"):
            await kc.resolve("id")
