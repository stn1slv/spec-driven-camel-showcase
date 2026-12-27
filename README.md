# spec-driven-camel-showcase

A demo of Spec-Driven Development (SDD) with Apache Camel and Spring Boot. Each integration case starts with a written specification. The plan then adds an OpenAPI contract, and the Camel routes and tests are written from both. The Git tags show every step.

> **This is a demo.** It is not hardened for production, so do not use it there.

## Technology

- Apache Camel and Spring Boot
- OpenAPI contracts for the API that a case exposes and the APIs that it calls
- Maven

The contracts are in `specs/<case>/contracts`. The code is not generated from them during the build, and the REST endpoints do not validate requests against them.

## Workflow and tags

The commit history follows the SDD process step by step, and each step has a tag. Check out a tag to see the project at that stage.

### Repository tags

These tags show the repository before the first integration case.

* **[`00-initial`](https://github.com/stn1slv/spec-driven-camel-showcase/tree/00-initial)**: Only the repository structure, Spec-Kit templates, and scripts.
* **[`01-constitution`](https://github.com/stn1slv/spec-driven-camel-showcase/tree/01-constitution)**: The Spring Boot and Camel skeleton and the project guidelines (e.g., [`CLAUDE.md`](./CLAUDE.md)) generated during the constitution phase.

### Case tags

Each integration case ([`i.001`](./docs/i.001.md), [`i.002`](./docs/i.002.md)) has its own tags, one for each SDD phase. For `i.001` they are:

* **[`i.001/02-specify`](https://github.com/stn1slv/spec-driven-camel-showcase/tree/i.001/02-specify)**: The functional specification ([`docs/i.001.md`](./docs/i.001.md)) is defined.
* **[`i.001/03-clarify`](https://github.com/stn1slv/spec-driven-camel-showcase/tree/i.001/03-clarify)**: (Optional) Q&A and clarifications are documented.
* **[`i.001/04-plan`](https://github.com/stn1slv/spec-driven-camel-showcase/tree/i.001/04-plan)**: The technical design and implementation plan are created.
* **[`i.001/05-tasks`](https://github.com/stn1slv/spec-driven-camel-showcase/tree/i.001/05-tasks)**: The implementation tasks are broken down.
* **[`i.001/06-analyze`](https://github.com/stn1slv/spec-driven-camel-showcase/tree/i.001/06-analyze)**: (Optional) Implementation analysis results.
* **[`i.001/07-implement`](https://github.com/stn1slv/spec-driven-camel-showcase/tree/i.001/07-implement)**: The result of the implementation step (Camel routes, tests, etc.). It does not include the fixes made after this step. The current code is on `main`.

To list the tags of a case, run `git tag -l "i.001/*"`.

## Commit conventions

Commits follow the [Conventional Commits](https://www.conventionalcommits.org/) format.

* **Global changes** (like the constitution) have no scope (e.g., `build: generate project constitution...`).
* **Case-specific changes** include the case ID in the scope (e.g., `docs(i.001): add functional specification...` or `feat(i.001): implement Base Price Retrieval interface`).
