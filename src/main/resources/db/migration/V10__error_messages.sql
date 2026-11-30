-- Mensaje de error del worker (TaskResultEvent.errorMessage) para mostrarlo en la UI:
-- lint_error cuando el lint termina FAILED, last_error cuando un test termina FAILED.
-- NULL en cualquier otro estado.
ALTER TABLE snippet ADD COLUMN lint_error TEXT;
ALTER TABLE snippet_test ADD COLUMN last_error TEXT;
