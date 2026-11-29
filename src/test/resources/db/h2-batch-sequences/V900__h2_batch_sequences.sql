-- Test only. Spring Batch picks its id generator from the product name; H2 in MySQL mode still says "H2", so it
-- wants sequences instead of MySQL's sequence tables. A real MySQL server never runs this.
CREATE SEQUENCE BATCH_STEP_EXECUTION_SEQ;
CREATE SEQUENCE BATCH_JOB_EXECUTION_SEQ;
CREATE SEQUENCE BATCH_JOB_INSTANCE_SEQ;
