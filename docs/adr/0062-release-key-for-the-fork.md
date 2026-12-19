# ADR-0062: Sign the fork's releases with the fork's own key

- **Status:** Accepted (owner, 2026-12-20: "Signed, with a new key")
- **Date:** 2026-12-20
- **Deciders:** product owner, lead engineer
- **Phase:** maintenance

## Context

The fork `MarkMad/FlowFolio` publishes its own releases, and its in-app update check reads them. It holds neither
upstream's release key (ADR-0049) nor the Actions secrets, so the release workflow could not build there.

## Options considered

1. **A new release key for the fork.** Signed releases from the existing workflow. Cannot update an install of
   upstream's `com.flowfolio`, and does not update the `com.flowfolio.dev` build.
2. **A release with notes only.** Nothing to keep safe, but nothing to install.
3. **Attach a debug APK.** Would update a dev install signed with the same key, but breaks ADR-0042's rule that a
   release is never signed with a development key.

## Decision

Option 1. The key is `~/.flowfolio/flowfolio-release.jks` (PKCS12, RSA 4096, alias `flowfolio-release`,
`CN=FlowFolio Release, O=MarkMad`, certificate SHA-256
`1c4e319f1eedba2f356ebf16bb2c54e2a8c5240c2e0132e22cd1203402e314dd`), with its passwords in
`~/.gradle/gradle.properties` and a copy of all four values in the fork's Actions secrets.
`tools/release/collect-apks.sh` accepts only this certificate on the fork. That change stays on the fork.

## Consequences

- Positive: the fork releases through the same workflow as upstream.
- Negative / accepted risks: a phone with upstream's release must uninstall it (losing its library) before it can
  install the fork's. Losing this key means the same for the fork's installs.
- Follow-ups (owner): back up the keystore and its password outside this PC; Actions secrets cannot be read back.
