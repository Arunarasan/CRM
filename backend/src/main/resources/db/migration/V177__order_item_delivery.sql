-- Orders: products can leave one at a time. An item is delivered once delivered_at is set.
ALTER TABLE bundle_items ADD COLUMN delivered_at DATETIME(6) NULL;
UPDATE bundle_items i JOIN bundles b ON b.id = i.bundle_id
   SET i.delivered_at = COALESCE(b.delivered_at, b.updated_at, b.created_at)
 WHERE b.status = 'DELIVERED';
