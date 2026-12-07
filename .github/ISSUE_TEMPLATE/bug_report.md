name: Bug report
description: Report a reproducible problem
labels: [bug]
body:
  - type: markdown
    attributes:
      value: |
        Thanks for reporting. Please fill in the sections below — it helps us reproduce the
        problem quickly. **Do not use this form for security reports**; see SECURITY.md.
  - type: input
    id: version
    attributes:
      label: Version
      description: Release tag or commit hash where you saw the problem.
    validations:
      required: true
  - type: dropdown
    id: profile
    attributes:
      label: Delivery profile
      options:
        - standalone (SQLite)
        - cluster (MySQL)
        - cluster (PostgreSQL + pgvector)
        - other / not sure
    validations:
      required: true
  - type: textarea
    id: what
    attributes:
      label: What happened
      description: What you observed, and what you expected instead.
    validations:
      required: true
  - type: textarea
    id: reproduce
    attributes:
      label: Steps to reproduce
      description: Concrete steps, commands or a minimal configuration.
    validations:
      required: true
  - type: textarea
    id: logs
    attributes:
      label: Logs / screenshots
      description: Redact credentials and personal data before pasting.
    validations:
      required: false
