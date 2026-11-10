from datetime import datetime
from typing import Annotated, Literal
from uuid import UUID

from pydantic import AwareDatetime, BaseModel, ConfigDict, Field, StrictInt, field_validator


class Payload(BaseModel):
    model_config = ConfigDict(extra="ignore")
    registrationId: UUID
    activityId: UUID
    participantId: UUID


class Confirmation(BaseModel):
    model_config = ConfigDict(extra="ignore")
    messageId: UUID
    type: Literal["registration.confirmed.v1"]
    occurredAt: AwareDatetime
    correlationId: UUID
    aggregateId: UUID
    aggregateVersion: Annotated[StrictInt, Field(ge=1)]
    payload: Payload

    @field_validator("occurredAt", mode="before")
    @classmethod
    def timestamp_not_epoch(cls, value):
        if not isinstance(value, (str, datetime)):
            raise ValueError("occurredAt must be an RFC3339 timestamp")
        return value
