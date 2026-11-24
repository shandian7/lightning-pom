# Security Policy

## Supported versions

| Version | Supported |
|---|---|
| `v0.1.0` and later | Yes |
| `v0.0.x` | No — pre-release, no security fixes |

## Reporting a vulnerability

**Do not open a public issue for security reports.** Report privately to the maintainers
at [2369381988@qq.com](mailto:2369381988@qq.com).

Please include:

- the affected version and configuration (standalone or cluster);
- a description of the impact and the attacker's required position (unauthenticated,
  enrolled agent, tenant member, platform administrator);
- steps to reproduce, or a proof of concept;
- any logs or stack traces, with credentials and personal data redacted.

We will acknowledge the report within a reasonable time, investigate promptly, and keep
you informed. If the report is accepted we will prepare a fix, coordinate a release and
credit you unless you prefer to remain anonymous.

## Scope and expectations

LightningPom is a remote-execution platform. Its security model assumes the control plane
is deployed on infrastructure you operate and that enrolled agents run on machines you are
authorised to manage. The following are **out of scope** by design:

- attacks that require shell access to the host running the control plane or an agent;
- a malicious platform administrator (they can already act with full authority);
- tampering with the machine that stores the database or the asset credential key.

## Authorized use

Deploy LightningPom only on machines you own or are explicitly authorised to manage.
Using it to access systems without authorization is prohibited and may be illegal.
