# Identity

Authority: Account, role, token/session.

Database: identity_db.

Dependencies: BuildingBlocks only; never another deployable service.

Owner: C with A.

Production authentication remains deferred. A clearly Development-only demo
issuer/session path exists behind `Identity:DevelopmentDemo:Enabled` and only in
the Development host environment. It uses configured demo accounts, an
environment-supplied password and signing key, and process-memory sessions. See
`docs/identity-demo.md` for the contract, configuration, and limitations. It is
not a production identity provider.
