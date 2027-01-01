-- JSONB preserves values but rewrites whitespace and object key order.
-- Retain the compiler's exact UTF-8 representation for new publications.
ALTER TABLE snapshots ADD COLUMN wire_payload text
    CHECK (wire_payload::jsonb = payload AND octet_length(wire_payload) <= 262144);
