from sqlalchemy import and_, case, exists, func, select, text, union_all
from sqlalchemy.ext.asyncio import create_async_engine

from eventhub_reports.models import (
    activities,
    capacity_conflicts,
    collection_metadata,
    events,
    members,
    payment_rejections,
    payments,
    registrations,
)


class EventNotFound(Exception):
    pass


def make_engine(settings):
    return create_async_engine(
        settings.database_url(),
        hide_parameters=True,
        pool_pre_ping=True,
        pool_timeout=5,
        connect_args={"connect_timeout": 5, "options": "-c statement_timeout=5000"},
    )


class Repository:
    def __init__(self, engine):
        self.engine = engine

    async def healthy(self):
        async with self.engine.connect() as connection:
            revision = await connection.scalar(text("SELECT version_num FROM alembic_version"))
            started = await connection.scalar(select(collection_metadata.c.collection_started_at))
            return revision == "002_s5_outcomes" and started is not None

    async def report(self, event_id, user_id, limit=50, offset=0):
        async with self.engine.connect() as connection:
            await connection.execution_options(isolation_level="REPEATABLE READ")
            async with connection.begin():
                await connection.execute(text("SET TRANSACTION READ ONLY"))
                return await self.read_snapshot(connection, event_id, user_id, limit, offset)

    async def read_snapshot(self, connection, event_id, user_id, limit, offset):
        event = (
            (
                await connection.execute(
                    select(events)
                    .join(members, members.c.organization_id == events.c.organization_id)
                    .where(
                        events.c.event_id == event_id,
                        members.c.user_id == user_id,
                        members.c.active.is_(True),
                    )
                )
            )
            .mappings()
            .first()
        )
        if event is None:
            raise EventNotFound()

        event_activities = select(activities.c.activity_id).where(activities.c.event_id == event_id)
        # PAYMENT_REJECTED não tem evento de inscrição (S5): deriva-se da rejeição do pagamento sobre uma
        # inscrição ainda PENDING_PAYMENT, o que independe da ordem de chegada dos eventos.
        effective_status = case(
            (
                and_(
                    registrations.c.status == "PENDING_PAYMENT",
                    exists().where(payment_rejections.c.registration_id == registrations.c.registration_id),
                ),
                "PAYMENT_REJECTED",
            ),
            else_=registrations.c.status,
        )
        event_registrations = select(registrations.c.registration_id).where(
            registrations.c.activity_id.in_(event_activities)
        )
        counts = dict(
            (
                await connection.execute(
                    select(effective_status, func.count())
                    .where(registrations.c.activity_id.in_(event_activities))
                    .group_by(effective_status)
                )
            ).all()
        )
        by_status = {
            status: counts.get(status, 0)
            for status in (
                "WAITLISTED",
                "PENDING_PAYMENT",
                "CONFIRMED",
                "CANCELLED",
                "EXPIRED",
                "PAYMENT_REJECTED",
            )
        }
        approved = await connection.scalar(
            select(func.count())
            .select_from(payments)
            .where(payments.c.registration_id.in_(event_registrations))
        )
        occupancy = (
            select(
                registrations.c.activity_id,
                func.count().filter(effective_status.in_(["CONFIRMED", "PENDING_PAYMENT"])).label("occupied"),
                func.count().filter(effective_status == "WAITLISTED").label("waitlisted"),
            )
            .group_by(registrations.c.activity_id)
            .subquery()
        )
        page = (
            (
                await connection.execute(
                    select(
                        activities.c.activity_id,
                        activities.c.declared_capacity,
                        func.coalesce(occupancy.c.occupied, 0).label("occupied"),
                        func.coalesce(occupancy.c.waitlisted, 0).label("waitlisted"),
                    )
                    .outerjoin(occupancy, occupancy.c.activity_id == activities.c.activity_id)
                    .where(activities.c.event_id == event_id)
                    .order_by(activities.c.activity_id)
                    .limit(limit)
                    .offset(min(offset, 9223372036854775807))
                )
            )
            .mappings()
            .all()
        )
        updated = union_all(
            select(events.c.updated_at).where(events.c.event_id == event_id),
            select(activities.c.updated_at).where(activities.c.event_id == event_id),
            select(registrations.c.updated_at).where(registrations.c.activity_id.in_(event_activities)),
            select(payments.c.updated_at).where(payments.c.registration_id.in_(event_registrations)),
            select(payment_rejections.c.updated_at).where(
                payment_rejections.c.registration_id.in_(event_registrations)
            ),
            select(capacity_conflicts.c.updated_at).where(
                capacity_conflicts.c.activity_id.in_(event_activities)
            ),
        ).subquery()
        last_updated = await connection.scalar(select(func.max(updated.c.updated_at)))
        total_activities = await connection.scalar(
            select(func.count()).select_from(activities).where(activities.c.event_id == event_id)
        )
        return {
            "eventId": event_id,
            "organizationId": event["organization_id"],
            "collectionStartedAt": await connection.scalar(
                select(collection_metadata.c.collection_started_at)
            ),
            "lastUpdatedAt": last_updated,
            "generatedAt": await connection.scalar(select(func.now())),
            "coverage": {
                "history": "OBSERVED_EVENTS",
                "registrationFailures": True,
                "paymentFailures": False,
                "attendance": False,
            },
            "registrations": {
                "totalObserved": sum(by_status.values()),
                "byStatus": by_status,
            },
            "payments": {"approved": approved, "refused": None, "expired": None, "failed": None},
            "checkedIn": None,
            "activities": [
                {
                    "activityId": row["activity_id"],
                    "declaredCapacity": row["declared_capacity"],
                    "occupiedSeats": row["occupied"],
                    "waitlisted": row["waitlisted"],
                    "exceedsDeclaredCapacity": row["occupied"] > row["declared_capacity"],
                }
                for row in page
            ],
            "page": {"limit": limit, "offset": offset, "totalActivities": total_activities},
        }
