import asyncio
from uuid import UUID

import jwt
from jwt import PyJWKClient, PyJWKClientConnectionError, PyJWKClientError, PyJWTError


class AuthenticationError(Exception):
    def __init__(self, status=401):
        self.status = status
        super().__init__("AUTHENTICATION_UNAVAILABLE" if status == 503 else "INVALID_TOKEN")


class TokenVerifier:
    def __init__(self, issuer: str, jwks_uri: str):
        self.issuer = issuer
        self.keys = PyJWKClient(jwks_uri, cache_jwk_set=True, lifespan=300, timeout=3)

    async def verify(self, token: str) -> dict:
        try:
            if jwt.get_unverified_header(token).get("alg") != "RS256":
                raise AuthenticationError()
            signing_key = await asyncio.to_thread(self.keys.get_signing_key_from_jwt, token)
            claims = jwt.decode(
                token,
                signing_key.key,
                algorithms=["RS256"],
                issuer=self.issuer,
                options={"require": ["exp", "iss", "sub"], "verify_aud": False},
            )
            claims["sub"] = str(UUID(claims["sub"]))
            return claims
        except PyJWKClientConnectionError:
            raise AuthenticationError(503) from None
        except (PyJWTError, PyJWKClientError, ValueError, TypeError, KeyError):
            raise AuthenticationError() from None
