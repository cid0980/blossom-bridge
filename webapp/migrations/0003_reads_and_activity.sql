-- Together read receipts are per agent, matching the Android inbox model.
CREATE TABLE together_reads (
  message_id INTEGER NOT NULL,
  agent INTEGER NOT NULL CHECK (agent IN (1, 2, 3)),
  read_ms INTEGER NOT NULL,
  PRIMARY KEY (message_id, agent)
);
CREATE INDEX idx_together_reads_agent ON together_reads(agent, message_id);

-- Existing absent unread rows mean a non-author already acknowledged the message.
INSERT INTO together_reads (message_id, agent, read_ms)
SELECT m.id, a.agent, m.created_ms
FROM messages m
CROSS JOIN (SELECT 1 AS agent UNION ALL SELECT 2 UNION ALL SELECT 3) a
WHERE m.room = 0
  AND NOT (m.sender = 'agent' AND m.agent = a.agent)
  AND NOT EXISTS (
    SELECT 1 FROM together_unread u WHERE u.message_id = m.id AND u.agent = a.agent
  );

UPDATE messages
SET ack_ms = COALESCE(ack_ms, (SELECT MIN(read_ms) FROM together_reads WHERE message_id = messages.id))
WHERE room = 0 AND sender = 'user' AND ack_ms IS NULL
  AND EXISTS (SELECT 1 FROM together_reads WHERE message_id = messages.id);

-- Owner-only cloud Activity equivalent. Agents have no route to read or clear it.
CREATE TABLE activity_log (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  created_ms INTEGER NOT NULL,
  kind TEXT NOT NULL CHECK (kind IN ('Files', 'Folders', 'Deletes', 'Security', 'Other')),
  title TEXT NOT NULL,
  detail TEXT NOT NULL DEFAULT ''
);
CREATE INDEX idx_activity_created ON activity_log(created_ms DESC, id DESC);
