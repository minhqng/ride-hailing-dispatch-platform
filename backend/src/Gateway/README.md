# Gateway

Authority: authenticated API edge and correlation; no business aggregate.

Database: None.

Dependencies: BuildingBlocks only; never another deployable service.

Owner: C. [Mobile routes](MobileAuthorityRoutes.cs) forward `/rides` and `/driver/rides` to
Trip and other `/driver` mobile routes to Driver. Internal service APIs are not proxied.
The edge validates the existing JWT mechanism, permits Rider/Driver roles, forwards the
original Authorization and idempotency/correlation headers, and leaves resource ownership
to the backend. Client identity headers are not forwarded as authority.

Configure `Authentication:Issuer`, `Authentication:Audience`, `Authentication:SigningKey`,
`Services:TripBaseUrl` and `Services:DriverBaseUrl` from approved deployment configuration.
No Identity issuance or credential fallback is provided. Backend URLs require HTTPS in
Production; disable redirects. External TLS termination and private backend ingress remain
deployment prerequisites. Request/response bodies stream with a bounded transport deadline;
lost outcomes require canonical reconciliation. Health/info behavior is retained. A proxy
framework and rate-limiting rollout remain separate decisions.
