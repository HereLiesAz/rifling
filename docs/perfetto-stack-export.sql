-- Export one authorized process and one perf stream from an existing Perfetto trace.
-- Replace the two -1 selectors with the chosen trace-local UPID and perf_session_id.
-- Count only samples with a callsite and no reported unwind error.
-- No raw addresses, paths, process names, timestamps or other event payloads are exported.
WITH RECURSIVE
selected AS (
  SELECT s.callsite_id AS leaf_id, COUNT(*) AS sample_count
  FROM perf_sample s
  JOIN thread t ON t.utid = s.utid
  WHERE t.upid = -1 AND s.perf_session_id = -1
    AND s.callsite_id IS NOT NULL AND s.unwind_error IS NULL
  GROUP BY s.callsite_id
),
chain(leaf_id, parent_id, stack_hex, depth, sample_count, valid) AS (
  SELECT s.leaf_id, c.parent_id, hex(f.name), 1, s.sample_count,
         c.id IS NOT NULL AND f.name IS NOT NULL AND length(f.name) > 0
  FROM selected s
  LEFT JOIN stack_profile_callsite c ON c.id = s.leaf_id
  LEFT JOIN stack_profile_frame f ON f.id = c.frame_id
  UNION ALL
  SELECT ch.leaf_id, c.parent_id, hex(f.name) || ';' || ch.stack_hex,
         ch.depth + 1, ch.sample_count,
         ch.valid AND c.id IS NOT NULL AND f.name IS NOT NULL AND length(f.name) > 0
  FROM chain ch
  LEFT JOIN stack_profile_callsite c ON c.id = ch.parent_id
  LEFT JOIN stack_profile_frame f ON f.id = c.frame_id
  WHERE ch.parent_id IS NOT NULL AND ch.depth < 64 AND ch.valid
)
-- Missing frames and over-depth chains intentionally produce an invalid empty stack,
-- so Rifling rejects the import rather than silently losing sample counts.
SELECT CASE WHEN valid AND parent_id IS NULL THEN stack_hex ELSE '' END AS rifling_stack_hex,
       sample_count
FROM chain
WHERE parent_id IS NULL OR depth = 64 OR NOT valid
ORDER BY leaf_id;
