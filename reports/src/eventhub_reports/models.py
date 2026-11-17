import sqlalchemy as sa

metadata = sa.MetaData()
UUID = sa.Uuid(as_uuid=False)
TIMESTAMP = sa.DateTime(timezone=True)


def version_columns():
    return (
        sa.Column("source_version", sa.BigInteger, nullable=False),
        sa.Column("occurred_at", TIMESTAMP, nullable=False),
        sa.Column("updated_at", TIMESTAMP, nullable=False),
        sa.CheckConstraint("source_version > 0"),
    )


events = sa.Table(
    "event_projection",
    metadata,
    sa.Column("event_id", UUID, primary_key=True),
    sa.Column("organization_id", UUID, nullable=False),
    sa.Column("event_version", sa.BigInteger),
    sa.Column("updated_at", TIMESTAMP, nullable=False),
    sa.CheckConstraint("event_version > 0"),
)
activities = sa.Table(
    "activity_projection",
    metadata,
    sa.Column("activity_id", UUID, primary_key=True),
    sa.Column("event_id", UUID, nullable=False, index=True),
    sa.Column("organization_id", UUID, nullable=False),
    sa.Column("declared_capacity", sa.Integer, nullable=False),
    *version_columns(),
    sa.CheckConstraint("declared_capacity > 0"),
)
members = sa.Table(
    "organization_member_projection",
    metadata,
    sa.Column("organization_id", UUID, primary_key=True),
    sa.Column("user_id", UUID, primary_key=True),
    sa.Column("active", sa.Boolean, nullable=False),
    *version_columns(),
)
registrations = sa.Table(
    "registration_projection",
    metadata,
    sa.Column("registration_id", UUID, primary_key=True),
    sa.Column("activity_id", UUID, nullable=False, index=True),
    sa.Column("status", sa.Text, nullable=False),
    *version_columns(),
    sa.CheckConstraint("status IN ('WAITLISTED', 'PENDING_PAYMENT', 'CONFIRMED', 'CANCELLED', 'EXPIRED')"),
)
payments = sa.Table(
    "payment_projection",
    metadata,
    sa.Column("payment_id", UUID, primary_key=True),
    sa.Column("registration_id", UUID, nullable=False, index=True),
    sa.Column("status", sa.Text, nullable=False),
    *version_columns(),
    sa.CheckConstraint("status = 'APPROVED'"),
)
# Rejeição de pagamento por inscrição. É um fato à parte: uma aprovação tardia grava `payment_projection`
# mas não desfaz a rejeição, e a inscrição continua PAYMENT_REJECTED em Inscrições.
payment_rejections = sa.Table(
    "payment_rejection_projection",
    metadata,
    sa.Column("registration_id", UUID, primary_key=True),
    sa.Column("payment_id", UUID, nullable=False),
    *version_columns(),
)
capacity_conflicts = sa.Table(
    "capacity_conflict_projection",
    metadata,
    sa.Column("activity_id", UUID, primary_key=True),
    sa.Column("triggering_activity_version", sa.BigInteger, nullable=False),
    sa.Column("requested_capacity", sa.Integer, nullable=False),
    sa.Column("applied_capacity", sa.Integer, nullable=False),
    sa.Column("reserved_at_conflict", sa.Integer, nullable=False),
    sa.Column("occurred_at", TIMESTAMP, nullable=False),
    sa.Column("updated_at", TIMESTAMP, nullable=False),
    sa.CheckConstraint("triggering_activity_version > 0"),
    sa.CheckConstraint("requested_capacity > 0 AND applied_capacity > 0 AND reserved_at_conflict >= 0"),
)
processed_events = sa.Table(
    "processed_events",
    metadata,
    sa.Column("message_id", UUID, primary_key=True),
    sa.Column("event_type", sa.Text, nullable=False),
    sa.Column("processed_at", TIMESTAMP, nullable=False),
)
collection_metadata = sa.Table(
    "collection_metadata",
    metadata,
    sa.Column("id", sa.Integer, primary_key=True),
    sa.Column("collection_started_at", TIMESTAMP, nullable=False),
    sa.CheckConstraint("id = 1"),
)
