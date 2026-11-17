import os

from pydantic import BaseModel, Field, SecretStr, field_validator
from sqlalchemy import URL


class Settings(BaseModel):
    db_host: str = "localhost"
    db_port: int = Field(default=5432, ge=1, le=65535)
    db_name: str = "notifications"
    db_user: str = "notifications"
    db_password: SecretStr
    rabbitmq_host: str = "localhost"
    rabbitmq_port: int = Field(default=5672, ge=1, le=65535)
    rabbitmq_user: str = "notifications"
    rabbitmq_password: SecretStr
    keycloak_base_url: str = "http://keycloak:8080/auth"
    keycloak_realm: str = "eventhub"
    keycloak_client_id: str = "notifications-service"
    keycloak_client_secret: SecretStr
    consumer_prefetch: int = Field(default=10, ge=1, le=100)
    retry_delays_ms: tuple[int, int, int] = (5000, 30000, 120000)
    http_timeout: float = Field(default=5, gt=0, le=60)
    publish_timeout: float = Field(default=5, gt=0, le=60)

    @field_validator("retry_delays_ms")
    @classmethod
    def positive_delays(cls, value):
        if any(delay < 1 or delay > 2_147_483_647 for delay in value):
            raise ValueError("retry delays must be positive AMQP millisecond integers")
        return value

    @classmethod
    def from_env(cls):
        values = {name: os.environ[name.upper()] for name in cls.model_fields if name.upper() in os.environ}
        if "retry_delays_ms" in values:
            values["retry_delays_ms"] = tuple(int(v) for v in values["retry_delays_ms"].split(","))
        return cls.model_validate(values)

    def database_url(self):
        return URL.create(
            "postgresql+psycopg",
            username=self.db_user,
            password=self.db_password.get_secret_value(),
            host=self.db_host,
            port=self.db_port,
            database=self.db_name,
        )
