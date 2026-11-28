-- =====================================================================
-- The Blast Beast — categorías base
-- PostgreSQL 16+
-- =====================================================================
-- Producción solo aplica classpath:db/migration y no ejecuta el seed de
-- desarrollo. Estas cuatro categorías son necesarias para que el editor
-- pueda guardar artículos, porque la categoría es obligatoria.
--
-- Idempotente: si una categoría ya existe (por ejemplo, en local por el
-- seed), se conserva tal cual y no se sobrescribe.

insert into categories (slug, name, description, sort_order) values
    ('noticias', 'Noticias', 'El Rugido de la Escena.', 1),
    ('conciertos', 'Conciertos', 'Giras, festivales y fechas confirmadas.', 2),
    ('lanzamientos', 'Lanzamientos', 'Discos, singles y adelantos.', 3),
    ('entrevistas', 'Entrevistas', 'Conversaciones largas con quien hace la música.', 4)
on conflict (slug) do nothing;
