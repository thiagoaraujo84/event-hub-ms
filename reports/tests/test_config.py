import pytest

from eventhub_reports.config import Settings


def settings(**overrides):
    return Settings(
        db_password="test@/:password",
        rabbitmq_password="test-broker",
        jwt_issuer="https://issuer.example.invalid/realm",
        jwt_jwk_set_uri="https://keys.example.invalid/jwks",
        **overrides,
    )


def test_database_url_encodes_credentials_and_repr_hides_secrets():
    configured = settings()
    url = configured.database_url()
    assert url.password == "test@/:password"
    assert url.database == "reports"
    assert "test@/:password" not in repr(configured)
    assert "test-broker" not in repr(configured)


@pytest.mark.parametrize("delays", [(0, 1, 1), (1, 1), (1, 1, 2147483648)])
def test_invalid_retry_configuration_is_rejected(delays):
    with pytest.raises(ValueError):
        settings(retry_delays_ms=delays)
