---
name: commit-preparation
description: Prepare commits, run formatting or linting, handle Spotless and pre-commit hooks, validate changes, stage files and write Conventional Commit subjects.
---

# Commit preparation

## Check the change

- Inspect `git status`, the staged and unstaged diffs, untracked files in scope and recent subjects. Preserve unrelated edits.
- Run `./gradlew spotlessCheck` before committing. Spotless uses Google Java Format for Java and ktlint for Kotlin. Inspect any changes made by `./gradlew spotlessApply`.
- Run `./gradlew check` before committing unless a narrower check is clearly justified. Explain narrowed validation and outstanding risks in chat before committing. For behaviour, compatibility, module or bug fixes, use [integration testing](../integration-test-verification/SKILL.md) to select and run relevant live checks. Follow the [test safeguards](../../../AGENTS.md).
- For changes to build performance, keep the Gradle task output cache and parallel Kotlin code generation enabled. The formatting hook uses the configuration cache separately. Compare task cache hits, `setup-gradle` transfer times and total job time across similar builds.

## Prepare the commit

Stage only intended paths and inspect `git diff --cached` before committing. Use a single Conventional Commit subject with a scope where useful. Include the ticket number for issue-driven changes. Explain the outcome clearly enough for Release Please to use the subject without its prefix. Avoid vague summaries about adding support, migrating or covering something.

Keep validation details in chat. For requested reviewer-facing prose, use [PR summaries](../pr-draft-summary/SKILL.md). A request to prepare a commit does not authorise pushing it.
