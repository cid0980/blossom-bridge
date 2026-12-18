-- Passkeys of the single owner.
CREATE TABLE credentials (
  id TEXT PRIMARY KEY,               -- base64url credential id
  public_key TEXT NOT NULL,          -- base64url COSE public key
  counter INTEGER NOT NULL DEFAULT 0,
  transports TEXT,                   -- JSON array
  name TEXT NOT NULL DEFAULT 'Passkey',
  created_ms INTEGER NOT NULL
);

-- Browser sessions. Only the SHA-256 of the session token is stored.
CREATE TABLE sessions (
  id_hash TEXT PRIMARY KEY,
  csrf TEXT NOT NULL,
  created_ms INTEGER NOT NULL,
  expires_ms INTEGER NOT NULL
);
CREATE INDEX idx_sessions_expires ON sessions(expires_ms);

-- WebAuthn challenges, single use, short lived.
CREATE TABLE challenges (
  id TEXT PRIMARY KEY,
  challenge TEXT NOT NULL,
  kind TEXT NOT NULL CHECK (kind IN ('register', 'recover', 'login')),
  expires_ms INTEGER NOT NULL
);

-- One agent token per private chat. Only the SHA-256 hash is stored.
CREATE TABLE agent_tokens (
  chat INTEGER PRIMARY KEY CHECK (chat IN (1, 2, 3)),
  token_hash TEXT NOT NULL UNIQUE,
  created_ms INTEGER NOT NULL
);

-- room 0 = Together (shared), rooms 1-3 = private chats.
CREATE TABLE messages (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  room INTEGER NOT NULL CHECK (room IN (0, 1, 2, 3)),
  sender TEXT NOT NULL CHECK (sender IN ('user', 'agent')),
  agent INTEGER CHECK (agent IN (1, 2, 3)),
  text TEXT NOT NULL,
  choices TEXT,                      -- JSON array of up to 4 strings
  reply_to INTEGER,
  created_ms INTEGER NOT NULL,
  edited_ms INTEGER,
  ack_ms INTEGER,                    -- private chats: when the agent acknowledged a user message
  read_before_edit INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX idx_messages_room_id ON messages(room, id);
CREATE INDEX idx_messages_unacked ON messages(room, sender, ack_ms, id);
CREATE INDEX idx_messages_room_edited ON messages(room, edited_ms) WHERE edited_ms IS NOT NULL;

-- Together: which messages each agent has not acknowledged yet.
CREATE TABLE together_unread (
  agent INTEGER NOT NULL CHECK (agent IN (1, 2, 3)),
  message_id INTEGER NOT NULL,
  PRIMARY KEY (agent, message_id)
);

CREATE TABLE agent_status (
  chat INTEGER PRIMARY KEY CHECK (chat IN (1, 2, 3)),
  state TEXT NOT NULL DEFAULT 'idle',
  message TEXT NOT NULL DEFAULT '',
  tasks TEXT NOT NULL DEFAULT '[]',
  updated_ms INTEGER,
  seen_ms INTEGER
);
INSERT INTO agent_status (chat) VALUES (1), (2), (3);

-- Failed authentication attempts per bucket (for example 'agent:<ip>').
CREATE TABLE auth_failures (
  bucket TEXT PRIMARY KEY,
  count INTEGER NOT NULL,
  window_start_ms INTEGER NOT NULL,
  locked_until_ms INTEGER
);
