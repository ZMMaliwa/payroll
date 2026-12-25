-- Money is whole cents.
CREATE TABLE company (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  key_hash text NOT NULL UNIQUE,
  name text NOT NULL,
  last_seen timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE employee (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  company_id uuid NOT NULL REFERENCES company ON DELETE CASCADE,
  name text NOT NULL,
  job text NOT NULL,
  born date NOT NULL,
  started date NOT NULL,
  ended date CHECK (ended >= started),
  hours_per_week numeric(4,1) NOT NULL CHECK (hours_per_week BETWEEN 1 AND 45),
  retirement_percent numeric(4,2) NOT NULL DEFAULT 0 CHECK (retirement_percent BETWEEN 0 AND 100),
  medical_members int NOT NULL DEFAULT 0 CHECK (medical_members BETWEEN 0 AND 20),
  -- Only what's needed to recognise the account. The demo has no use for the whole number.
  bank_last4 char(4),
  UNIQUE (company_id, name)
);
-- A raise is a new row, so an old payslip can always be explained.
CREATE TABLE salary (
  employee_id uuid NOT NULL REFERENCES employee ON DELETE CASCADE,
  from_month date NOT NULL CHECK (extract(day FROM from_month) = 1),
  monthly_cents bigint NOT NULL CHECK (monthly_cents BETWEEN 1 AND 1000000000),
  PRIMARY KEY (employee_id, from_month)
);
CREATE TABLE pay_run (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  company_id uuid NOT NULL REFERENCES company ON DELETE CASCADE,
  month date NOT NULL CHECK (extract(day FROM month) = 1),
  status text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'SUBMITTED', 'APPROVED', 'PAID')),
  submitted_by text,
  approved_by text,
  UNIQUE (company_id, month),
  CONSTRAINT two_people CHECK (approved_by IS NULL OR approved_by <> submitted_by),
  CHECK (status = 'DRAFT' OR submitted_by IS NOT NULL),
  CHECK (status NOT IN ('APPROVED', 'PAID') OR approved_by IS NOT NULL)
);
CREATE UNIQUE INDEX one_open_run ON pay_run (company_id) WHERE status <> 'PAID';
CREATE TABLE extra (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  run_id uuid NOT NULL REFERENCES pay_run ON DELETE CASCADE,
  employee_id uuid NOT NULL REFERENCES employee ON DELETE CASCADE,
  kind text NOT NULL,
  quantity numeric(6,2) NOT NULL DEFAULT 0 CHECK (quantity >= 0),
  cents bigint NOT NULL DEFAULT 0 CHECK (cents >= 0),
  note text NOT NULL
);
CREATE INDEX extra_run ON extra (run_id);
CREATE TABLE payslip (
  run_id uuid NOT NULL REFERENCES pay_run ON DELETE CASCADE,
  employee_id uuid NOT NULL REFERENCES employee ON DELETE CASCADE,
  gross bigint NOT NULL, bonus bigint NOT NULL, retirement bigint NOT NULL, medical_credit bigint NOT NULL,
  paye bigint NOT NULL, net bigint NOT NULL,
  document jsonb NOT NULL,
  PRIMARY KEY (run_id, employee_id)
);
CREATE INDEX payslip_employee ON payslip (employee_id);
-- Each record includes the fingerprint of the one before, so a changed or missing record shows.
CREATE TABLE audit (
  company_id uuid NOT NULL REFERENCES company ON DELETE CASCADE,
  n int NOT NULL,
  at timestamptz NOT NULL,
  who text NOT NULL,
  what text NOT NULL,
  hash text NOT NULL,
  PRIMARY KEY (company_id, n)
);

-- Once a run is submitted its figures are fixed, whatever the application tries.
CREATE FUNCTION keep_run_fixed() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE run uuid := CASE WHEN TG_OP = 'DELETE' THEN OLD.run_id ELSE NEW.run_id END;
BEGIN
  IF EXISTS (SELECT 1 FROM pay_run WHERE id = run AND status <> 'DRAFT') THEN
    RAISE EXCEPTION 'This pay run is locked' USING ERRCODE = 'restrict_violation';
  END IF;
  RETURN CASE WHEN TG_OP = 'DELETE' THEN OLD ELSE NEW END;
END $$;
CREATE TRIGGER fixed BEFORE INSERT OR UPDATE OR DELETE ON payslip FOR EACH ROW EXECUTE FUNCTION keep_run_fixed();
CREATE TRIGGER fixed BEFORE INSERT OR UPDATE OR DELETE ON extra FOR EACH ROW EXECUTE FUNCTION keep_run_fixed();
CREATE FUNCTION keep_paid() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.status = 'PAID' THEN RAISE EXCEPTION 'A paid run can''t be changed' USING ERRCODE = 'restrict_violation'; END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER paid BEFORE UPDATE ON pay_run FOR EACH ROW EXECUTE FUNCTION keep_paid();
