-- El formateado pasa a guardarse en el storage (Assets en modo assets), no en Postgres.
-- La base solo guarda el hash del original del que salió, para detectar divergencias.
ALTER TABLE snippet ADD COLUMN formatted_source_hash VARCHAR(64);

-- formatted_content es caché y se regenera: la descarga formatea al vuelo,
-- o se vuelve a llenar con el próximo cambio de reglas de formato.
UPDATE snippet SET formatted_content = NULL;
