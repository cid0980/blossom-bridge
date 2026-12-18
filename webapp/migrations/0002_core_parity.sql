-- Core chat parity: urgent user messages and owner-wide saved prompts.
ALTER TABLE messages ADD COLUMN urgent INTEGER NOT NULL DEFAULT 0;

-- Supports the per-agent Together turn counter without scanning other rooms.
CREATE INDEX idx_messages_together_turns ON messages(room, sender, agent, id);

-- Saved prompts belong to the single owner and are shared by all four rooms.
CREATE TABLE saved_prompts (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  name TEXT NOT NULL COLLATE NOCASE UNIQUE,
  text TEXT NOT NULL,
  created_ms INTEGER NOT NULL,
  updated_ms INTEGER NOT NULL
);
