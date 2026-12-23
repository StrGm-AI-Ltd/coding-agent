# The agent contract, version 1.0.0

How ACE gives a coding agent a task, follows its work, and gets its result. Any agent can follow it, in any language:
ACE's own coding agent, and an agent that a harness developer brings.

The contract is a profile of [A2A](https://a2a-protocol.org), version 1.0. It doesn't change A2A. It says which parts
of A2A an agent uses, and what ACE puts in them. ACE is the A2A client, and the agent is the A2A server.

ACE still measures everything itself, at its recorded endpoint and in the task's sandbox. It never takes an agent's own
report as a measurement.

## 1. The agent declares the profile

The agent's Agent Card lists this extension in `capabilities.extensions`, with `required: true`:

```
tag:strgm-ai.com,2026:coding-agent-contract:1
```

The URI's last part is the contract's major version. ACE refuses an agent whose card doesn't declare it. ACE also puts
the URI in its message's `extensions`, so the agent knows which version a task follows.

## 2. The binding

Every agent supports A2A's JSON-RPC binding, with `protocolVersion` 1.0. Other bindings are optional. All three
official A2A SDKs support JSON-RPC: Java, Python and JavaScript.

## 3. How ACE starts the agent

The agent comes as an image. The sandbox doesn't run an image's entry point, so the image says how to start the agent,
in a label. The label's value is a JSON list: the program, then its arguments. No shell reads it.

```dockerfile
LABEL com.strgm-ai.agent.command='["java", "-jar", "/agent/coding-agent.jar"]'
```

ACE starts that command in the agent's own sandbox, with two environment variables:

| Variable | What it holds |
|---|---|
| `A2A_PORT` | The port where the agent's A2A server listens. It's the sandbox's inbound port, which only the host machine reaches |
| `A2A_KEY` | The key that ACE sends with every request. Only ACE has it |

## 4. When the agent is ready

ACE reads `/.well-known/agent-card.json` on the agent's port until it answers, for at most 60 seconds. Then it checks
the card: the profile, the JSON-RPC binding, streaming, and the bearer scheme. An agent that isn't ready in time ends
the run with an agent failure, and the reason says so.

## 5. Only ACE's requests count

The card declares an HTTP bearer scheme. The agent refuses any request without `Authorization: Bearer <A2A_KEY>`, with
401. Other programs on the host machine can still connect to the port, but they can't make the agent act.

## 6. The task

ACE calls `SendStreamingMessage` with one message. The message has one `data` part, of the media type
`application/json`. Its content follows [`schemas/coding-task-1.json`](schemas/coding-task-1.json):

| Field | What it holds |
|---|---|
| `run_id` | ACE's id of the run, which the agent may write in its logs |
| `statement` | What the task asks for, in Markdown |
| `task_sandbox` | The sandbox API's address, the task sandbox's id, and a sandbox key that works for that sandbox only |
| `model` | The recorded endpoint's address, which is OpenAI-compatible, the model's name, and its context limit |
| `limits` | The most turns, and the most seconds, that the agent may take |

An unknown field is refused, so an agent never silently misses a part of the task. The sandbox key travels in this
message, and ACE removes it from the run's record.

## 7. Status

While it works, the agent streams status updates with the state `TASK_STATE_WORKING`. A status may carry a text message
about the agent's progress, such as "Running the existing tests". From M1 to M4, ACE acts only on changes of state, and
records the whole stream in the run's record. Later, M5 shows it live, and M7 reads it to explain failures.

## 8. The result

The task ends in one of A2A's final states:

| State | When | What it carries |
|---|---|---|
| `TASK_STATE_COMPLETED` | The agent finished, gave up, or reached a limit | One artifact, whose `data` part follows [`schemas/coding-result-1.json`](schemas/coding-result-1.json): an outcome (DONE, GAVE_UP or LIMIT_REACHED) and a summary |
| `TASK_STATE_FAILED` | Something went wrong in the agent | A status message that says what |
| `TASK_STATE_REJECTED` | The agent can't take the task, such as a profile version it doesn't know | A status message that says why |
| `TASK_STATE_CANCELED` | ACE cancelled the task | Nothing more |

An error is never a result: a task that went wrong ends FAILED. ACE records the summary, and never scores it.

## 9. Cancelling

ACE calls `CancelTask`. The agent reaches `TASK_STATE_CANCELED` within 30 seconds. If it doesn't, ACE kills its
command.

## 10. What version 1 leaves out

- **Questions:** a version 1 agent doesn't enter `TASK_STATE_INPUT_REQUIRED`. If it does, ACE cancels the task, and the
  run ends with an agent failure. A minor version adds answers in M5 (TK23).
- **Pausing:** A2A has no paused state, so version 1 has no pause. M5 decides how to pause (TK10).

## 11. Examples

The examples are what A2A sends, in its JSON-RPC binding. The build checks each `data` part against its schema.

| File | What it shows |
|---|---|
| [`examples/agent-card.json`](examples/agent-card.json) | An Agent Card that declares the profile, the binding and the key |
| [`examples/send-task.json`](examples/send-task.json) | ACE's request that starts the task |
| [`examples/status-working.json`](examples/status-working.json) | A status update while the agent works |
| [`examples/result-artifact.json`](examples/result-artifact.json) | The artifact that holds the result |
| [`examples/status-completed.json`](examples/status-completed.json) | The final status |

`./gradlew build` runs those checks. It needs Java 21. The `agent-contract` jar holds the schemas, at the contract's
version.
