# Security Policy

## Supported Versions

Until the first stable release, security fixes are applied to the latest 0.1.x release and the current default branch.

| Version | Supported |
| --- | --- |
| 0.1.x | Yes |
| Older snapshots | No |

## Reporting a Vulnerability

Do not report suspected vulnerabilities through public Issues, Discussions, or Pull Requests.

The official repository is [yhxjs/YiCore](https://github.com/yhxjs/YiCore). Its private reporting channel has not yet been enabled. Maintainers must enable and verify GitHub private vulnerability reporting on this repository, or provide another private contact, and update this policy. Until then, use only a private channel confirmed directly by the maintainers; do not send sensitive reports to an assumed address or publish them publicly.

The bundled UI proxy returns HTTP 404 for `/.well-known/security.txt` until a private channel is confirmed. When that channel is ready, update this policy and `docker/ui/nginx.conf` together: publish a UTF-8 security.txt response containing the verified `Contact`, a future `Expires` date, and supported languages, then verify the deployed endpoint and the private reporting flow before release. An advisory listing page alone does not establish a private reporting channel.

Include enough information for maintainers to reproduce and assess the report:

- affected version or exact source revision;
- affected module, API, IR, configuration, or deployment mode;
- prerequisites and minimal reproduction;
- expected and observed security impact;
- logs or proof of concept with credentials and personal data removed;
- suggested mitigation, if known.

Maintainers will review the report, request missing details when necessary, and coordinate remediation and disclosure through the private advisory. Response and release timing depends on severity, reproducibility, and maintainer availability.

## Scope

Security-sensitive areas include authentication, administrator reset, scripts and Worker isolation, webhooks, callbacks and outbound requests, action plugins, Redis coordination, persistence, trace redaction, dependency integrity, and deployment configuration.

Reports that only expose placeholder development credentials from tracked example configuration are not vulnerabilities unless those credentials remain active in a production deployment. Production operators are responsible for replacing all example secrets and applying the controls in [docs/security_EN.md](docs/security_EN.md).

## Disclosure

Please allow maintainers a reasonable opportunity to investigate and release a fix before public disclosure. Once remediation is available, the advisory should document affected versions, impact, mitigations, and credit when requested.
