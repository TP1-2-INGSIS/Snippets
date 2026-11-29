-- Tests automaticos asincronos (US16): last_status admite PENDING (la columna es VARCHAR sin
-- constraint). task_id es la ultima tarea TEST encolada (un resultado con otro taskId es viejo);
-- requested_at y attempts los usa el reaper para re-encolar o dar por FAILED lo que quedo colgado.
ALTER TABLE snippet_test ADD COLUMN task_id      UUID;
ALTER TABLE snippet_test ADD COLUMN requested_at TIMESTAMPTZ;
ALTER TABLE snippet_test ADD COLUMN attempts     INT NOT NULL DEFAULT 0;

CREATE INDEX idx_snippet_test_task_id ON snippet_test (task_id);
CREATE INDEX idx_snippet_test_pending ON snippet_test (requested_at) WHERE last_status = 'PENDING';
