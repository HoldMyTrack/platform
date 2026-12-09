-- The postgis image's first start installed postgis_tiger_geocoder, which nothing here uses and
-- which the 3.7 image no longer ships: a dump that still creates it fails to restore
-- (docs/DEPLOY.md §11). Its schemas stay behind when it goes, empty.
DROP EXTENSION IF EXISTS postgis_tiger_geocoder;
DROP SCHEMA IF EXISTS tiger_data;
DROP SCHEMA IF EXISTS tiger;
