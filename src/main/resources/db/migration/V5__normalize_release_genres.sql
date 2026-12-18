-- =====================================================================
-- The Blast Beast — catálogo de géneros del radar de lanzamientos
-- PostgreSQL 16+
-- =====================================================================
-- Normaliza los géneros heredados del radar a las etiquetas y slugs del
-- catálogo de 16 géneros que usa la web pública. Es idempotente.

update releases
set genre = 'Heavy Metal', genre_slug = 'heavy-metal'
where genre_slug = 'heavy-metal' or lower(genre) = 'heavy metal';

update releases
set genre = 'Thrash Metal', genre_slug = 'thrash-metal'
where genre_slug = 'thrash-metal' or lower(genre) = 'thrash metal';

update releases
set genre = 'Metal Progresivo', genre_slug = 'metal-progresivo'
where genre_slug in ('progressive-metal', 'metal-progresivo')
   or lower(genre) in ('progressive metal', 'metal progresivo');

update releases
set genre = 'Metal Sinfónico', genre_slug = 'metal-sinfonico'
where genre_slug in ('symphonic-metal', 'metal-sinfonico')
   or lower(genre) in ('symphonic metal', 'metal sinfónico', 'metal sinfonico');

update releases
set genre = 'Death Metal', genre_slug = 'death-metal'
where genre_slug in ('progressive-death-metal', 'death-metal')
   or lower(genre) in ('progressive death metal', 'death metal');

update releases
set genre = 'Power Metal', genre_slug = 'power-metal'
where genre_slug = 'power-metal' or lower(genre) = 'power metal';
