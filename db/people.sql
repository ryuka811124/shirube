-- Organisations, and the read-only role of the map server. Names are invented.
INSERT INTO org VALUES ('hq','汐浜市 災害対策本部','本部',1), ('fire','汐浜消防局','消防',2), ('police','汐浜警察署','警察',3),
  ('welfare','汐浜市 福祉避難課','避難所',4), ('road','汐浜道路管理事務所','道路',5), ('volunteer','汐浜市消防団','消防団',6);

DO $$ BEGIN CREATE ROLE shirube_map LOGIN; EXCEPTION WHEN duplicate_object THEN NULL; END $$;
GRANT USAGE ON SCHEMA pub TO shirube_map;
GRANT SELECT ON ALL TABLES IN SCHEMA pub TO shirube_map;
ALTER ROLE shirube_map SET default_transaction_read_only = on;
