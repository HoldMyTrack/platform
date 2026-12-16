-- §3.33 a notification that only pops up, such as a saved route edit, isn't listed in the bell.
ALTER TABLE notifications ADD COLUMN listed boolean NOT NULL DEFAULT true;
