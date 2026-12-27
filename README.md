# Coding agent

StrGm AI's coding agent: a separate solution that ACE and other products use through a versioned contract, MCP
and A2A.

It's designed as part of ACE v2: see [ACE v2 Domain Model][design].

## The agent contract

How ACE gives this agent, or any other, a task and gets its result. It's a profile of A2A 1.0, described in
[`contract/README.md`](contract/README.md), with its JSON Schemas and examples. `./gradlew build` checks every example
against the contract's schemas, and against a corrected copy of A2A's JSON Schema. It needs Java 21.

## Build and coverage

`./gradlew build` also runs JaCoCo's coverage gate: 90% of lines and 80% of branches. Generated code doesn't count,
and the agent's code isn't written yet, so the gate measures nothing until its first class. CI sends the coverage
report to Codecov. Its `codecov/patch` check needs 90% of each pull request's new and changed lines covered. Codecov
refuses a report that holds no class, so until the first class, CI posts `codecov/patch` as passing with Codecov's
`empty-upload` command.

The gate also runs for a module without tests, and counts each of its classes as missed.
So once the agent has its first class, `./gradlew build -x test` fails the gate.
`./gradlew assemble` is the build without tests. CI fails when a passing build wrote no coverage report.

## License

The coding agent is source-available under [the Prosperity Public License 3.0.0](LICENSE.md). It isn't open source.

- **Free for noncommercial use:** personal research, study, hobby projects and amateur pursuits, and use by charities,
  educational institutions, public research organizations and government institutions, as the license lists them.
- **A thirty-day trial for commercial use:** one trial per company, for all its personnel.
- **After the trial, commercial use needs a commercial license:** see [strgm-ai.com](https://strgm-ai.com).

Third-party files keep their own licenses. Gradle's wrapper (`gradlew`, `gradlew.bat` and `gradle/wrapper/`) and the
corrected copy of A2A's JSON Schema (`contract/src/test/resources/a2a/`) are under the Apache License 2.0. Each
dependency is under its own license.

[design]: https://github.com/StrGm-AI-Ltd/agentic-coding-evaluation/wiki/ACE-v2-Domain-Model
