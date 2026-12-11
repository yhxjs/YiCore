# Support

## Documentation

Start with these resources:

- [README_EN.md](README_EN.md) for product scope, requirements, and project navigation
- [docs/quickstart_EN.md](docs/quickstart_EN.md) for Docker and local setup
- [docs/configuration_EN.md](docs/configuration_EN.md) for supported settings
- [docs/ir-model_EN.md](docs/ir-model_EN.md) for IR, nodes, variables, and limits
- [docs/spi-action-plugin_EN.md](docs/spi-action-plugin_EN.md) and [docs/spi-job-scheduler_EN.md](docs/spi-job-scheduler_EN.md) for integrations
- [docs/security_EN.md](docs/security_EN.md) for deployment controls

## Questions

Use [Issues in yhxjs/YiCore](https://github.com/yhxjs/YiCore/issues) for usage, design, deployment, and integration questions. GitHub Discussions is not enabled for this repository.

Include the YiCore version, deployment mode, relevant configuration with secrets removed, what you are trying to achieve, and what you have already tried.

## Bugs and Feature Requests

Use the [structured GitHub Issue forms](https://github.com/yhxjs/YiCore/issues/new/choose) for bugs and feature requests.

Issues should be reproducible and scoped. Search existing Issues first. Logs must not contain passwords, tokens, script source, personal data, internal hostnames, or production paths.

## Security

Do not use Discussions or public Issues for suspected vulnerabilities. Follow [SECURITY.md](SECURITY.md) and use only a private reporting channel confirmed by the maintainers.

## Support Expectations

YiCore is maintained as an open-source project. Public support is best effort, has no guaranteed response time, and does not include private consulting or production operation commitments.

## Publication Setup

The official repository is [yhxjs/YiCore](https://github.com/yhxjs/YiCore), with `master` as its default branch. Maven metadata, support links, and alert runbook URLs refer to this repository.

Private vulnerability reporting still needs configuration. Once maintainers enable and verify a private channel, update the [Security Policy](SECURITY.md) and [UI proxy](docker/ui/nginx.conf) together, including the security.txt endpoint.

Publishing source does not publish container images. The [release workflow](.github/workflows/release.yml) derives `ghcr.io/yhxjs/yicore-server` and `ghcr.io/yhxjs/yicore-ui` from the repository name. Follow the [deployment runbook](docs/deployment-verification-and-rollback_EN.md) only after a release succeeds, using its verified image digests.
