# Changelog

All notable changes to Android-RootCore are documented in this file.

The format is based on Keep a Changelog.
This project uses semantic versioning.

## [0.10.0] - 2026-12-01

### Changed

- Advance the wire protocol to version 3.
- Remove the dedicated content-provider query and activity-launch operations.
- Remove extension value payloads and their policy configuration.
- Keep root functionality centered on the typed remote-object model and its
  nine protocol operations.
- Remove the provider and activity smoke-test fixtures.

## [0.9.1] - 2026-11-28

Initial documented pre-1.0 release.

### Included

- Typed Binder-based root execution bridge.
- Client-provided `RootCorePolicy` authorization.
- Protocol version 2 with eleven operation types.
- Typed request and response values.
- Provider query and activity launch operations.
- Constrained object creation and reflection operations.
- Binder client authentication with reverse callback.
- Session lifecycle and bounded timeout handling.
- Private short-lived bootstrap configuration.
- Android 10 (API 29) and newer as the target platform.

### Notes

- This is a pre-1.0 release.
- Compatibility across Android versions, devices, and root managers
  requires device-level verification.
- The public API and protocol may evolve before 1.0.0.
