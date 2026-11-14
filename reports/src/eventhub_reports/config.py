import os
from pathlib import Path

from pydantic import BaseModel, Field, SecretStr, field_validator, model_validator
from sqlalchemy import URL


class Settings(BaseModel):
    database_dsn: SecretStr | None = None
    db_host: str = "localhost"
    db_port: int = Field(default=5432, ge=1, le=65535)
    db_name: str = "reports"
    db_user: str = "reports"
    db_password: SecretStr | None = None
    rabbitmq_host: str = "localhost"
    rabbitmq_port: int = Field(default=5672, ge=1, le=65535)
    rabbitmq_user: str = "reports"
    rabbitmq_password: SecretStr
    jwt_issuer: str
    jwt_jwk_set_uri: str
    contracts_dir: Path = Path(__file__).resolve().parents[3] / "contracts/events"
    consumer_prefetch: int = Field(default=10, ge=1, le=100)
    retry_delays_ms: tuple[int, int, int] = (5000, 30000, 120000)
    publish_timeout: float = Field(default=5, gt=0, le=60)

    @field_validator("retry_delays_ms")
    @classmethod
    def positive_delays(cls, value):
        if any(delay < 1 or delay > 2147483647 for delay in value):
            raise ValueError("INVALID_RETRY_DELAYS")
        return value

    @model_validator(mode="after")
    def database_credentials(self):
        if self.database_dsn is None and self.db_password is None:
            raise ValueError("DATABASE_CREDENTIALS_REQUIRED")
        return self

    @classmethod
    def from_env(cls):
        values = {name: os.environ[name.upper()] for name in cls.model_fields if name.upper() in os.environ}
        if "REPORTS_DATABASE_URL" in os.environ:
            values["database_dsn"] = os.environ["REPORTS_DATABASE_URL"]
        if "retry_delays_ms" in values:
            values["retry_delays_ms"] = tuple(int(value) for value in values["retry_delays_ms"].split(","))
        return cls.model_validate(values)

    def database_url(self):
        if self.database_dsn is not None:
            return self.database_dsn.get_secret_value()
        return URL.create(
            "postgresql+psycopg",
            username=self.db_user,
            password=self.db_password.get_secret_value(),
            host=self.db_host,
            port=self.db_port,
            database=self.db_name,
        )
