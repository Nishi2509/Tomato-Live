-- One row per order: the latest delay verdict, upserted by the 60 s sweep (T-017).
-- first_detected_at is when the order was first classified late; classified_at is the latest sweep.
ALTER TABLE delay_classification ADD COLUMN first_detected_at timestamptz;

UPDATE delay_classification d
   SET first_detected_at = f.first_at
  FROM (SELECT order_id, min(classified_at) AS first_at FROM delay_classification GROUP BY order_id) f
 WHERE f.order_id = d.order_id;

-- keep only the newest row of each order
DELETE FROM delay_classification d
 USING (SELECT order_id, max(id) AS keep_id FROM delay_classification GROUP BY order_id) k
 WHERE d.order_id = k.order_id AND d.id <> k.keep_id;

ALTER TABLE delay_classification ALTER COLUMN first_detected_at SET NOT NULL;
ALTER TABLE delay_classification ALTER COLUMN first_detected_at SET DEFAULT now();

DROP INDEX ix_delay_class_order;
CREATE UNIQUE INDEX ux_delay_class_order ON delay_classification (order_id);
CREATE INDEX ix_delay_class_first ON delay_classification (first_detected_at DESC);
