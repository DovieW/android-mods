# Tasker export

Use Tasker's own backup action to capture an explicitly requested export. The Galaxy's existing remote access can provide an Android shell when wireless ADB has no connection port. Check `services/android-remote/README.md` in the user's Homelab checkout for that setup.

1. In Tasker's 2026 UI, use **Switch to old UI** in the toolbar. Open **More options**, **Data**, then **Backup**.
2. Choose a unique XML filename. Tasker's file field accepts a path relative to primary shared storage. Confirm the filename using the keyboard's Done or Enter action.
3. Pull the fresh file to a private directory outside the repo and verify its hash against the device. Treat backups as sensitive, since projects and user variables can contain credentials or personal data.
4. Inspect only the project names, triggers, and actions needed to answer the request. Tasker's compact XML can run quoted attributes together. Preserve the original bytes and normalize attributes only in a local parser. Disable external entity resolution and network access in that parser.

Use project patterns to identify candidate workflows. Keep original exports, private identifiers, and Tasker-specific credentials out of code, fixtures, and public documentation.
