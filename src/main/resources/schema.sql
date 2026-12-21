CREATE TABLE IF NOT EXISTS show_session (
  id BIGINT PRIMARY KEY,
  title VARCHAR(100) NOT NULL,
  category VARCHAR(32) NOT NULL,
  venue VARCHAR(100) NOT NULL,
  summary VARCHAR(500) NOT NULL,
  artwork VARCHAR(30) NOT NULL,
  starts_at TIMESTAMP NOT NULL,
  sale_starts_at TIMESTAMP NOT NULL,
  sale_ends_at TIMESTAMP NOT NULL
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS ticket_tier (
  id BIGINT PRIMARY KEY,
  session_id BIGINT NOT NULL,
  name VARCHAR(50) NOT NULL,
  price DECIMAL(8,2) NOT NULL,
  capacity INT NOT NULL,
  stock INT NOT NULL,
  FOREIGN KEY (session_id) REFERENCES show_session(id),
  CHECK (stock >= 0 AND stock <= capacity)
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS ticket_order (
  id VARCHAR(36) PRIMARY KEY,
  buyer VARCHAR(48) NOT NULL,
  session_id BIGINT NOT NULL,
  tier_id BIGINT NOT NULL,
  status VARCHAR(12) NOT NULL,
  created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  successful_buyer VARCHAR(48) GENERATED ALWAYS AS (
    CASE WHEN status = 'CONFIRMED' THEN buyer ELSE NULL END
  ) STORED,
  UNIQUE KEY one_success_per_session (session_id, successful_buyer),
  INDEX buyer_orders (buyer, created_at),
  FOREIGN KEY (tier_id) REFERENCES ticket_tier(id),
  FOREIGN KEY (session_id) REFERENCES show_session(id)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE IF NOT EXISTS cache_outbox (
  id VARCHAR(36) PRIMARY KEY,
  session_id BIGINT NOT NULL,
  created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  next_attempt_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  INDEX outbox_due (next_attempt_at)
) CHARACTER SET utf8mb4;
