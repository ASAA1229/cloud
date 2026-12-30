-- CMP-01: the address a provider gave a resource (a machine's public or private IPv4). Purely additive; null for
-- simulated resources and for everything created before.
ALTER TABLE cloud_resource ADD COLUMN address TEXT;
