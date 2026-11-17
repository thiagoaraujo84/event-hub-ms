from sqlalchemy import func
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.ext.asyncio import AsyncConnection, AsyncEngine

from eventhub_reports.events import Event
from eventhub_reports.models import (
    activities,
    capacity_conflicts,
    events,
    members,
    payment_rejections,
    payments,
    processed_events,
    registrations,
)


async def apply_event(engine: AsyncEngine, event: Event) -> bool:
    async with engine.begin() as connection:
        return await project_event(connection, event)


async def upsert_versioned(connection, table, values, version_column="source_version"):
    statement = insert(table).values(**values)
    await connection.execute(
        statement.on_conflict_do_update(
            index_elements=list(table.primary_key.columns),
            set_={key: statement.excluded[key] for key in values if key not in table.primary_key.columns},
            where=statement.excluded[version_column] > table.c[version_column],
        )
    )


async def project_event(connection: AsyncConnection, event: Event) -> bool:
    """The caller owns the transaction; commit before acknowledging the broker message."""
    inserted = await connection.scalar(
        insert(processed_events)
        .values(
            message_id=event.message_id,
            event_type=event.event_type,
            processed_at=func.clock_timestamp(),
        )
        .on_conflict_do_nothing()
        .returning(processed_events.c.message_id)
    )
    if inserted is None:
        return False

    payload = event.payload
    common = {
        "source_version": event.version,
        "occurred_at": event.occurred_at,
        "updated_at": func.clock_timestamp(),
    }
    if event.event_type == "event.published.v1":
        statement = insert(events).values(
            event_id=payload["eventId"],
            organization_id=payload["organizationId"],
            event_version=event.version,
            updated_at=func.clock_timestamp(),
        )
        await connection.execute(
            statement.on_conflict_do_update(
                index_elements=[events.c.event_id],
                set_={
                    "organization_id": statement.excluded.organization_id,
                    "event_version": statement.excluded.event_version,
                    "updated_at": statement.excluded.updated_at,
                },
                where=events.c.event_version.is_(None) | (events.c.event_version < event.version),
            )
        )
    elif event.event_type in ("activity.published.v1", "activity.updated.v1"):
        # The event and the activity have independent version sequences.
        await connection.execute(
            insert(events)
            .values(
                event_id=payload["eventId"],
                organization_id=payload["organizationId"],
                updated_at=func.clock_timestamp(),
            )
            .on_conflict_do_nothing()
        )
        await upsert_versioned(
            connection,
            activities,
            {
                "activity_id": payload["activityId"],
                "event_id": payload["eventId"],
                "organization_id": payload["organizationId"],
                "declared_capacity": payload["capacity"],
                **common,
            },
        )
    elif event.event_type.startswith("organization."):
        await upsert_versioned(
            connection,
            members,
            {
                "organization_id": payload["organizationId"],
                "user_id": payload["userId"],
                "active": event.event_type == "organization.member-added.v1",
                **common,
            },
        )
    elif event.event_type.startswith("registration."):
        status = {
            "registration.confirmed.v1": "CONFIRMED",
            "registration.cancelled.v1": "CANCELLED",
            "registration.expired.v1": "EXPIRED",
        }
        await upsert_versioned(
            connection,
            registrations,
            {
                "registration_id": payload["registrationId"],
                "activity_id": payload["activityId"],
                "status": status.get(event.event_type, payload.get("status")),
                **common,
            },
        )
    elif event.event_type == "payment.approved.v1":
        await upsert_versioned(
            connection,
            payments,
            {
                "payment_id": payload["paymentId"],
                "registration_id": payload["registrationId"],
                "status": "APPROVED",
                **common,
            },
        )
    elif event.event_type == "payment.rejected.v1":
        await upsert_versioned(
            connection,
            payment_rejections,
            {"registration_id": payload["registrationId"], "payment_id": payload["paymentId"], **common},
        )
    elif event.event_type == "activity.capacity-conflict.v1":
        await upsert_versioned(
            connection,
            capacity_conflicts,
            {
                "activity_id": payload["activityId"],
                "triggering_activity_version": event.version,
                "requested_capacity": payload["requestedCapacity"],
                "applied_capacity": payload["appliedCapacity"],
                "reserved_at_conflict": payload["reserved"],
                "occurred_at": event.occurred_at,
                "updated_at": func.clock_timestamp(),
            },
            version_column="triggering_activity_version",
        )
    else:
        raise ValueError("UNSUPPORTED_EVENT")
    return True
