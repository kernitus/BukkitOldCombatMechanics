---
name: pr-draft-summary
description: Draft PR titles, descriptions, change summaries, reviewer notes, risks and validation sections for completed work.
---

# Pull request summaries

Use British English and lead with the affected behaviour. Ground the title and description in the actual changes. Keep unresolved design choices separate from completed work. Drafting does not authorise posting.

- **Summary**. Explain the effect on players, server owners or integrators before the implementation. Distinguish behaviour changes from configuration and documentation changes.
- **Validation**. Give the commands actually run and their outcomes. Identify versions exercised, skips and missing coverage. Explain omitted checks.
- **Risks and follow-up**. Call out compatibility limits, migration requirements and decisions reviewers need to make. Keep local paths and private diagnostics out of shared prose.

Use [integration testing](../integration-test-verification/SKILL.md) to investigate unclear results, [commit preparation](../commit-preparation/SKILL.md) for commit subjects, [user-facing changelog](../user-facing-changelog/SKILL.md) for release prose and [release readiness](../release-readiness-review/SKILL.md) for publishing checks.
