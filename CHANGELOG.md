## [0.12.0] - 2026-12-01

- Expand remote class resolution to application, dependency, Java and Android
  framework classes, while reserving RootCore's own API and implementation.
- Add class-name overloads for object creation, static class handles and typed
  argument parameter declarations.
- Allow reflective access to private and inherited members where the Android
  runtime permits it; final-field and hidden-API restrictions remain runtime
  dependent.
- Add device coverage for platform class creation, named static invocation and
  private instance members.

## [0.11.0] - 2026-12-01

- Add session-scoped client callbacks to the object model.
- Add callback references as a Protocol v4 value kind.
- Add reverse Binder callback dispatch with bounded execution, deadlines,
  explicit release, and callback-by-value payload validation.
- Avoid retaining released callback proxies in a session-wide root-side cache.
- Verify callback registration and release churn beyond 256 references in one session.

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
- Return arrays (except `byte[]`), lists, sets, maps and other object results as live session-scoped handles.
- Add remote array length, element read and element write APIs.
- Allow safe `java.util` collection contract methods through remote handles.
- Remove the unused `STRUCT` wire value and compact Protocol v3 value-kind codes.

### Fixed

- Use one canonical type name for remote array references, lookup and release.
- Enforce exact scalar argument types without reflection-based numeric widening.
- Reject malformed object references and invalid array access requests.
- Prevent re-exporting an object instance after its final remote handle is released.
- Distinguish null object results from void method results.
- Prevent RootCore API, implementation and IPC classes from being remote targets.
- Apply the session-open timeout across bootstrap preparation and Binder connection.
- Ensure interrupted cleanup still terminates the root process.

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
