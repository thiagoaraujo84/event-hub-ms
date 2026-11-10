from urllib.parse import quote

import httpx


class ResolutionError(Exception):
    """Only controlled codes cross this boundary; never response bodies or credentials."""


class KeycloakClient:
    def __init__(self, http: httpx.AsyncClient, base_url: str, realm: str, client_id: str, secret: str):
        self.http = http
        self.base = base_url.rstrip("/")
        self.realm = quote(realm, safe="")
        self.client_id = client_id
        self.secret = secret

    async def resolve(self, participant_id: str) -> str:
        try:
            token = await self.http.post(
                f"{self.base}/realms/{self.realm}/protocol/openid-connect/token",
                data={
                    "grant_type": "client_credentials",
                    "client_id": self.client_id,
                    "client_secret": self.secret,
                },
            )
            if token.status_code in (400, 401, 403):
                raise ResolutionError("KEYCLOAK_AUTH_FAILED")
            if token.status_code != 200:
                raise ResolutionError("KEYCLOAK_UNAVAILABLE")
            access_token = token.json().get("access_token")
            if not isinstance(access_token, str) or not access_token:
                raise ResolutionError("KEYCLOAK_UNAVAILABLE")
            user = await self.http.get(
                f"{self.base}/admin/realms/{self.realm}/users/{quote(participant_id, safe='')}",
                headers={"Authorization": f"Bearer {access_token}"},
            )
            if user.status_code == 404:
                raise ResolutionError("RECIPIENT_NOT_FOUND")
            if user.status_code in (401, 403):
                raise ResolutionError("KEYCLOAK_AUTH_FAILED")
            if user.status_code != 200:
                raise ResolutionError("KEYCLOAK_UNAVAILABLE")
            email = user.json().get("email")
            if (
                not isinstance(email, str)
                or email.count("@") != 1
                or any(c.isspace() or ord(c) < 32 for c in email)
                or not all(email.split("@"))
            ):
                raise ResolutionError("RECIPIENT_EMAIL_MISSING")
            return email
        except (httpx.HTTPError, ValueError, AttributeError, TypeError):
            raise ResolutionError("KEYCLOAK_UNAVAILABLE") from None
