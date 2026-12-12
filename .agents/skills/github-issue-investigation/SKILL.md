---
name: github-issue-investigation
description: Investigate GitHub issues locally, select a fresh report, reproduce a bug or identify durable regression coverage before implementation.
---

# GitHub issue investigation

Use GitHub read-only for investigation. Keep findings in chat unless the user requests a file. An actionable report alone does not authorise a fix or any external action.

## Select the report

For a supplied number or URL, inspect that issue with `gh issue view`. Summarise the expected and observed behaviour, relevant environment and configuration, missing information, affected code and existing tests. Flag duplicates, support requests, feature requests and reports awaiting more information. Explain whether local reproduction is worthwhile.

When asked to find a fresh issue, use `gh issue list` and offer about three to five candidates with numbers, titles, affected areas, feasibility and obstacles. Prefer observable failures with enough detail to reproduce. No positive label is required. Exclude issues awaiting testing or reporter feedback, duplicates, support and feature requests, assigned or active work, and cases that require unavailable private infrastructure, clients or GitHub changes.

## Reproduce and report

Trace the smallest failing case and reproduce it before changing production code where practical. Distinguish the reported symptoms, observed results and hypotheses. Recommend a regression test that can stay in the repository. Explain any limits of a synthetic event, unit test or manual check.

- For server events, plugin interaction, fake players or version differences, prefer [integration testing](../integration-test-verification/SKILL.md). Use [compatibility strategy](../compatibility-strategy/SKILL.md) when the failure depends on a server capability.
- For a configuration-dependent report, check [module configuration](../module-config-change/SKILL.md) before assuming a module was active.
- If the user authorises a fix, follow the [implementation and skill routing rules](../../../AGENTS.md) for the affected behaviour. Treat posting, labelling, assigning, closing or otherwise changing an issue as separate actions requiring explicit authorisation.
