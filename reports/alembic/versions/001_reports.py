"""Initial read projections. Applied migrations are immutable and roll-forward only."""

from alembic import op

revision = "001_reports"
down_revision = None
branch_labels = None
depends_on = None


def upgrade():
    op.execute("""
        CREATE TABLE event_projection (
            event_id uuid PRIMARY KEY, organization_id uuid NOT NULL,
            event_version bigint CHECK (event_version > 0), updated_at timestamptz NOT NULL
        )
    """)
    op.execute("""
        CREATE TABLE activity_projection (
            activity_id uuid PRIMARY KEY, event_id uuid NOT NULL, organization_id uuid NOT NULL,
            declared_capacity integer NOT NULL CHECK (declared_capacity > 0),
            source_version bigint NOT NULL CHECK (source_version > 0),
            occurred_at timestamptz NOT NULL, updated_at timestamptz NOT NULL
        )
    """)
    op.execute("CREATE INDEX ix_activity_projection_event_id ON activity_projection (event_id)")
    op.execute("""
        CREATE TABLE organization_member_projection (
            organization_id uuid NOT NULL, user_id uuid NOT NULL, active boolean NOT NULL,
            source_version bigint NOT NULL CHECK (source_version > 0),
            occurred_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
            PRIMARY KEY (organization_id, user_id)
        )
    """)
    op.execute("""
        CREATE TABLE registration_projection (
            registration_id uuid PRIMARY KEY, activity_id uuid NOT NULL,
            status text NOT NULL CHECK (status IN ('WAITLISTED','PENDING_PAYMENT','CONFIRMED','CANCELLED')),
            source_version bigint NOT NULL CHECK (source_version > 0),
            occurred_at timestamptz NOT NULL, updated_at timestamptz NOT NULL
        )
    """)
    op.execute("CREATE INDEX ix_registration_projection_activity_id ON registration_projection (activity_id)")
    op.execute("""
        CREATE TABLE payment_projection (
            payment_id uuid PRIMARY KEY, registration_id uuid NOT NULL,
            status text NOT NULL CHECK (status = 'APPROVED'),
            source_version bigint NOT NULL CHECK (source_version > 0),
            occurred_at timestamptz NOT NULL, updated_at timestamptz NOT NULL
        )
    """)
    op.execute("CREATE INDEX ix_payment_projection_registration_id ON payment_projection (registration_id)")
    op.execute("""
        CREATE TABLE capacity_conflict_projection (
            activity_id uuid PRIMARY KEY,
            triggering_activity_version bigint NOT NULL CHECK (triggering_activity_version > 0),
            requested_capacity integer NOT NULL CHECK (requested_capacity > 0),
            applied_capacity integer NOT NULL CHECK (applied_capacity > 0),
            reserved_at_conflict integer NOT NULL CHECK (reserved_at_conflict >= 0),
            occurred_at timestamptz NOT NULL, updated_at timestamptz NOT NULL
        )
    """)
    op.execute("""
        CREATE TABLE processed_events (
            message_id uuid PRIMARY KEY, event_type text NOT NULL, processed_at timestamptz NOT NULL
        )
    """)
    op.execute("""
        CREATE TABLE collection_metadata (
            id integer PRIMARY KEY CHECK (id = 1), collection_started_at timestamptz NOT NULL
        )
    """)
    op.execute("INSERT INTO collection_metadata VALUES (1, clock_timestamp())")


def downgrade():
    raise RuntimeError("ROLL_FORWARD_ONLY")
