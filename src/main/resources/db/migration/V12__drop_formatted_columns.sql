-- El formateo asíncrono pisa el original (D21): ya no hay copia formateada aparte.
-- formatted_content quedó sin uso desde V11 (el formateado pasó a Assets) y
-- formatted_source_hash era solo la guardia de esa copia.
ALTER TABLE snippet DROP COLUMN IF EXISTS formatted_source_hash;
ALTER TABLE snippet DROP COLUMN IF EXISTS formatted_content;
