-- §4.37 place search's fallback matches the start of a place's name, in English and in each other app
-- language, on every outline level. The cities are the only level large enough to need an index:
-- without one a search reads all 380,000 rows. A new app language adds its own index here.
CREATE INDEX idx_admin_cities_search_name ON admin_cities (lower(name) text_pattern_ops) WHERE kind = 'city';
CREATE INDEX idx_admin_cities_search_name_ru ON admin_cities (lower(names ->> 'ru') text_pattern_ops) WHERE kind = 'city';
