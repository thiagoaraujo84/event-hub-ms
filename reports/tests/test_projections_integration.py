import asyncio
from pathlib import Path
from uuid import uuid4

import pytest
from sqlalchemy import func, select, text

from eventhub_reports.models import (
    activities,
    capacity_conflicts,
    collection_metadata,
    events,
    members,
    metadata,
    payment_rejections,
    payments,
    processed_events,
    registrations,
)
from eventhub_reports.projections import apply_event

pytestmark = pytest.mark.integration
ROOT = Path(__file__).resolve().parents[1]


async def one(engine, table, predicate):
    async with engine.connect() as connection:
        return (await connection.execute(select(table).where(predicate))).mappings().one()


async def test_duplicate_and_older_versions_preserve_latest_state(engine, make_event, decode):
    confirmed = make_event()
    cancelled = make_event(
        "registration.cancelled.v1",
        3,
        {
            **confirmed["payload"],
            "reason": "PARTICIPANT_REQUEST",
        },
    )
    await apply_event(engine, decode(cancelled))
    before = await one(engine, registrations, registrations.c.registration_id == cancelled["aggregateId"])
    await apply_event(engine, decode(confirmed))
    await apply_event(engine, decode(cancelled))
    after = await one(engine, registrations, registrations.c.registration_id == cancelled["aggregateId"])
    assert after == before
    assert after["status"] == "CANCELLED"
    async with engine.connect() as connection:
        count = await connection.scalar(
            select(func.count())
            .select_from(processed_events)
            .where(processed_events.c.message_id.in_([confirmed["messageId"], cancelled["messageId"]]))
        )
        assert count == 2


async def test_removed_member_cannot_be_restored_by_old_event(engine, make_event, decode):
    payload = {"organizationId": str(uuid4()), "userId": str(uuid4())}
    await apply_event(engine, decode(make_event("organization.member-removed.v1", 4, payload)))
    await apply_event(engine, decode(make_event("organization.member-added.v1", 3, payload)))
    row = await one(engine, members, members.c.organization_id == payload["organizationId"])
    assert row["active"] is False
    assert row["source_version"] == 4


async def test_concurrent_duplicates_and_versions_choose_the_newest(engine, make_event, decode):
    confirmed = make_event()
    cancelled = make_event(
        "registration.cancelled.v1",
        3,
        {
            **confirmed["payload"],
            "reason": "PARTICIPANT_REQUEST",
        },
    )
    await asyncio.gather(
        *[apply_event(engine, decode(event)) for event in [confirmed, cancelled, confirmed, cancelled]]
    )
    row = await one(engine, registrations, registrations.c.registration_id == confirmed["aggregateId"])
    assert row["source_version"] == 3
    assert row["status"] == "CANCELLED"


async def test_payment_before_registration_has_independent_version(engine, make_event, decode):
    registration = make_event("registration.created.v1", 1)
    registration["payload"]["status"] = "PENDING_PAYMENT"
    payment = make_event(
        "payment.approved.v1",
        9,
        {
            "paymentId": str(uuid4()),
            "registrationId": registration["aggregateId"],
            "amount": "10.00",
        },
    )
    await apply_event(engine, decode(payment))
    await apply_event(engine, decode(registration))
    row = await one(engine, registrations, registrations.c.registration_id == registration["aggregateId"])
    assert row["status"] == "PENDING_PAYMENT"
    assert row["source_version"] == 1
    payment_row = await one(engine, payments, payments.c.payment_id == payment["aggregateId"])
    assert payment_row["source_version"] == 9
    assert payment_row["registration_id"] == row["registration_id"]
    assert "participant_id" not in row


async def test_activity_and_conflict_versions_are_independent(engine, make_event, decode):
    payload = {
        "activityId": str(uuid4()),
        "eventId": str(uuid4()),
        "organizationId": str(uuid4()),
        "capacity": 2,
        "price": "0.00",
        "startsAt": "2027-01-01T12:00:00Z",
        "endsAt": "2027-01-01T13:00:00Z",
        "registrationOpensAt": "2026-12-01T12:00:00Z",
        "registrationClosesAt": "2026-12-31T12:00:00Z",
        "waitlistEnabled": True,
    }
    conflict = make_event(
        "activity.capacity-conflict.v1",
        5,
        {
            "activityId": payload["activityId"],
            "requestedCapacity": 2,
            "appliedCapacity": 3,
            "reserved": 3,
        },
    )
    await apply_event(engine, decode(conflict))
    await apply_event(engine, decode(make_event("activity.updated.v1", 5, payload)))
    row = await one(engine, activities, activities.c.activity_id == payload["activityId"])
    assert row["declared_capacity"] == 2
    assert row["source_version"] == 5
    conflict_row = await one(
        engine, capacity_conflicts, capacity_conflicts.c.activity_id == payload["activityId"]
    )
    assert conflict_row["applied_capacity"] == 3
    # A late event.published has its own version and still establishes its event version.
    await apply_event(
        engine,
        decode(
            make_event(
                "event.published.v1",
                1,
                {
                    "eventId": payload["eventId"],
                    "organizationId": payload["organizationId"],
                },
            )
        ),
    )
    event = await one(engine, events, events.c.event_id == payload["eventId"])
    assert event["event_version"] == 1


async def test_projection_error_rolls_back_deduplication(engine, make_event, decode):
    event = decode(make_event())
    from eventhub_reports.projections import project_event

    with pytest.raises(RuntimeError, match="simulated crash"):
        async with engine.begin() as connection:
            await project_event(connection, event)
            raise RuntimeError("simulated crash")
    async with engine.connect() as connection:
        assert (
            await connection.scalar(
                select(processed_events.c.message_id).where(processed_events.c.message_id == event.message_id)
            )
            is None
        )
    await apply_event(engine, event)
    row = await one(engine, registrations, registrations.c.registration_id == event.aggregate_id)
    assert row["status"] == "CONFIRMED"


async def test_migration_and_collection_metadata_are_present(engine):
    async with engine.connect() as connection:
        assert await connection.scalar(text("SELECT version_num FROM alembic_version")) == "002_s5_outcomes"
        rows = (await connection.execute(select(collection_metadata))).mappings().all()
        assert len(rows) == 1
        assert rows[0]["collection_started_at"].tzinfo is not None


async def test_migration_matches_the_application_models(engine):
    from alembic.autogenerate import compare_metadata
    from alembic.migration import MigrationContext

    async with engine.connect() as connection:
        differences = await connection.run_sync(
            lambda sync: compare_metadata(MigrationContext.configure(sync), metadata)
        )
    assert differences == []


@pytest.mark.parametrize(
    "event_type,status",
    [
        ("registration.created.v1", "WAITLISTED"),
        ("registration.created.v1", "PENDING_PAYMENT"),
        ("registration.created.v1", "CONFIRMED"),
        ("registration.promoted.v1", "PENDING_PAYMENT"),
        ("registration.promoted.v1", "CONFIRMED"),
    ],
)
async def test_created_and_promoted_project_the_explicit_status(
    engine,
    make_event,
    decode,
    event_type,
    status,
):
    event = make_event(event_type)
    event["payload"]["status"] = status
    await apply_event(engine, decode(event))
    row = await one(engine, registrations, registrations.c.registration_id == event["aggregateId"])
    assert row["status"] == status


async def test_equal_version_with_new_message_id_does_not_overwrite(engine, make_event, decode):
    confirmed = make_event()
    equal_version = make_event(
        "registration.cancelled.v1",
        confirmed["aggregateVersion"],
        {
            **confirmed["payload"],
            "reason": "PARTICIPANT_REQUEST",
        },
    )
    await apply_event(engine, decode(confirmed))
    before = await one(engine, registrations, registrations.c.registration_id == confirmed["aggregateId"])
    await apply_event(engine, decode(equal_version))
    after = await one(engine, registrations, registrations.c.registration_id == confirmed["aggregateId"])
    assert after == before


async def test_expired_registration_is_projected_and_older_versions_are_ignored(engine, make_event, decode):
    payload = {"registrationId": str(uuid4()), "activityId": str(uuid4()), "participantId": str(uuid4())}
    await apply_event(
        engine, decode(make_event("registration.created.v1", 1, {**payload, "status": "PENDING_PAYMENT"}))
    )
    await apply_event(engine, decode(make_event("registration.expired.v1", 3, payload)))
    await apply_event(
        engine, decode(make_event("registration.created.v1", 1, {**payload, "status": "PENDING_PAYMENT"}))
    )
    row = await one(engine, registrations, registrations.c.registration_id == payload["registrationId"])
    assert (row["status"], row["source_version"]) == ("EXPIRED", 3)


async def test_payment_rejection_is_kept_even_after_a_late_approval(engine, make_event, decode):
    registration_id, payment_id = str(uuid4()), str(uuid4())
    rejected = {"paymentId": payment_id, "registrationId": registration_id, "reason": "REFUSED"}
    await apply_event(engine, decode(make_event("payment.rejected.v1", 2, rejected)))
    await apply_event(
        engine,
        decode(
            make_event(
                "payment.approved.v1",
                3,
                {"paymentId": payment_id, "registrationId": registration_id, "amount": "10.00"},
            )
        ),
    )
    fact = await one(engine, payment_rejections, payment_rejections.c.registration_id == registration_id)
    assert (fact["payment_id"], fact["source_version"]) == (payment_id, 2)
    approved = await one(engine, payments, payments.c.payment_id == payment_id)
    assert approved["status"] == "APPROVED"
