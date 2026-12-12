# Workspace archive export

The next mobile-side transfer primitive is a bounded ZIP export of the app-private workspace.

The Kotlin exporter:
- excludes VCS metadata and common build caches;
- excludes local machine configuration and common credential-like filenames;
- rejects an archive destination inside the workspace;
- rejects paths resolving outside the workspace root;
- enforces file-count and uncompressed-size limits;
- deletes a partial archive if writing fails.

This is a convenience filter, not a secret scanner. Project contents must still be reviewed before upload.

The current GitHub Actions worker does **not** accept arbitrary workspace archives. It executes only allowlisted scripts already committed under `pee-scripts/`. App-side GitHub authorization, project upload, workflow dispatch, polling, and artifact retrieval remain separate work.
