-- V0223 validates what V0222 added NOT VALID (separate transaction, squawk rule). Every existing row satisfies it: no version has a `cross_sku` rule member yet.
SET lock_timeout = '5s';
ALTER TABLE app.offer_version VALIDATE CONSTRAINT offer_version_cross_sku_shape;
