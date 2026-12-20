-- Allow icon requests (merchant or bank logos) on the feedback board.
ALTER TABLE feedback_items DROP CONSTRAINT IF EXISTS feedback_items_item_type_check;
ALTER TABLE feedback_items ADD CONSTRAINT feedback_items_item_type_check
    CHECK (item_type IN ('BUG', 'FEATURE', 'ICON'));
