-- V0298 supervisor (AMO) call targets (lane target-portal, D-TARGET-PORTAL-02; contract listSupervisorTargets/putSupervisorTargets, SupervisorTarget).
-- app.supervisor_target: per AMO user and month the total, control-call and joint-call targets and an optional daily figure. The write is the
-- PUT /v1/admin/supervisor-targets (idempotent through app.route_target_batch, the shared record of the target uploads). A per-user row WINS over the
-- cfg.amo.* chain (cfg.amo.call_target_month, control_call_target_month, joint_call_target_month); a user without a row keeps reading the chain, so
-- nothing changes until a target is entered. The phone reads the resolved figure through GET /v1/supervisor/call-targets (CallTargetsApi).
SET lock_timeout = '5s';

CREATE TABLE app.supervisor_target (
  user_id             bigint NOT NULL REFERENCES app.app_user(id),
  month               date   NOT NULL CHECK (extract(day FROM month) = 1),
  total_call_target   int    NOT NULL CHECK (total_call_target BETWEEN 0 AND 100000),
  control_call_target int    NOT NULL CHECK (control_call_target BETWEEN 0 AND 100000),
  joint_call_target   int    NOT NULL CHECK (joint_call_target BETWEEN 0 AND 100000),
  daily_call_target   int    CHECK (daily_call_target BETWEEN 0 AND 100000),
  batch_uuid          uuid   NOT NULL REFERENCES app.route_target_batch(batch_uuid),
  created_at          timestamptz NOT NULL DEFAULT now(),
  updated_at          timestamptz NOT NULL DEFAULT now(),
  updated_by          bigint REFERENCES app.app_user(id),
  PRIMARY KEY (user_id, month)
);
CREATE INDEX supervisor_target_month ON app.supervisor_target (month, user_id);
CREATE INDEX supervisor_target_batch ON app.supervisor_target (batch_uuid);
CREATE INDEX supervisor_target_updated_by ON app.supervisor_target (updated_by);

COMMENT ON TABLE app.supervisor_target IS 'Call targets of an AMO for a month: total, control-call, joint-call and an optional daily figure; a row wins over the cfg.amo.* chain.
owner: backend:admin | capture: ONLINE | retention: master | pii: none';
COMMENT ON COLUMN app.supervisor_target.user_id IS 'The AMO user (app.app_user) the targets are for.';
COMMENT ON COLUMN app.supervisor_target.month IS 'Target month: the first day of the Asia/Dhaka month.';
COMMENT ON COLUMN app.supervisor_target.total_call_target IS 'Number of calls (all kinds) the AMO should make in the month.';
COMMENT ON COLUMN app.supervisor_target.control_call_target IS 'Number of control calls (amo_control_call visits) the AMO should make in the month.';
COMMENT ON COLUMN app.supervisor_target.joint_call_target IS 'Number of joint calls (amo_joint_call visits) the AMO should make in the month.';
COMMENT ON COLUMN app.supervisor_target.daily_call_target IS 'Optional daily call figure; null = today''s share is the total divided by the working days.';
COMMENT ON COLUMN app.supervisor_target.batch_uuid IS 'Write batch that last wrote the row (app.route_target_batch).';
COMMENT ON COLUMN app.supervisor_target.created_at IS 'UTC instant the row was first inserted.';
COMMENT ON COLUMN app.supervisor_target.updated_at IS 'UTC instant of the last write.';
COMMENT ON COLUMN app.supervisor_target.updated_by IS 'User whose write last changed the row (the maker of an approved request).';

SELECT app.apply_db_role_grants();
