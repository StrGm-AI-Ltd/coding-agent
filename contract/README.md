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

The URI's last part is the contract's major version. ACE refuses an agent whose card doesn't declare it.

## 2. The binding and the headers

Every agent supports A2A's JSON-RPC binding, with `protocolVersion` 1.0. Other bindings are optional.

ACE sends three HTTP headers with every request:

| Header | Value | Why |
|---|---|---|
| `A2A-Version` | `1.0` | A2A reads a request without it as version 0.3 |
| `A2A-Extensions` | `tag:strgm-ai.com,2026:coding-agent-contract:1` | It switches the profile on. An agent whose card marks the extension `required` refuses a request without it |
| `Authorization` | `Bearer <A2A_KEY>` | Section 5 |

ACE also lists the URI in its message's `extensions`, so the message says which profile its content follows.
[`examples/send-task.http`](examples/send-task.http) shows one whole request.

## 3. How ACE starts the agent

The agent comes as an image. An image's entry point is the program that the image starts by default. The sandbox
doesn't run it, so the image says how to start the agent, in a label. The label's value is a JSON list: the program,
then its arguments. No shell reads it.

```dockerfile
LABEL com.strgm-ai.agent.command='["java", "-jar", "/agent/coding-agent.jar"]'
```

ACE starts that command in the agent's own sandbox, with three environment variables:

| Variable | What it holds |
|---|---|
| `A2A_PORT` | The port where the agent's A2A server listens, inside its sandbox |
| `A2A_URL` | The address where ACE reaches the agent's JSON-RPC endpoint, such as `http://127.0.0.1:49213/a2a` |
| `A2A_KEY` | The key that ACE sends with every request (section 5) |

The agent serves JSON-RPC at the path `/a2a`, on `A2A_PORT`, on all of its sandbox's network interfaces. The sandbox
service connects that port to the sandbox's inbound port: the one port of the sandbox that the host machine reaches. It
opens only on the host's loopback address (127.0.0.1, which only programs on the same machine can use). The service
chooses the port number on the host, so the agent can't know it. That's why ACE passes `A2A_URL`.

## 4. When the agent is ready

ACE reads `/.well-known/agent-card.json` at the sandbox's inbound address until it answers, for at most 60 seconds. ACE
calls only that address, and follows no redirect. It refuses a card over 64 KiB. Then it checks the card:

- the profile, as section 1 says;
- a JSON-RPC interface whose `url` is exactly `A2A_URL`. ACE refuses a card that names any other address, because a
  hostile card could otherwise send ACE's task and keys anywhere;
- streaming, and the key's scheme, as section 5 says.

Last, ACE sends one request without the key, and refuses an agent that doesn't answer it with 401. If the agent fails
one of these steps, or isn't ready in time, the run ends with an agent failure. The reason says which step.

## 5. The agent's key

The card declares an HTTP bearer scheme: a key sent as `Authorization: Bearer <A2A_KEY>`. The rules:

- ACE makes a new key for each start of the agent: `a2ak_`, then 43 random base64url characters, which is 256 bits.
- ACE passes the key only in the environment, never in the command's arguments, and never records it.
- The agent won't start without a key. It compares keys in constant time, so the time of a refusal doesn't reveal the
  key.
- The agent refuses a request without the key, or with another key, with 401 and `WWW-Authenticate: Bearer`.
- Reading the card needs no key, since an A2A client reads it to find the agent.

What the key stops, and what it doesn't: other programs on the host can still connect to the inbound port. But they
can't make the agent act. Programs inside the agent's own sandbox run as the same user, so they can read the key. The
key doesn't protect the agent from its own sandbox.

## 6. The task

ACE calls `SendStreamingMessage` with one message. The message has one `data` part, of the media type
`application/json`. Its content follows [`schemas/coding-task-1.json`](schemas/coding-task-1.json):

| Field | What it holds |
|---|---|
| `run_id` | ACE's id of the run, which the agent may write in its logs |
| `statement` | What the task asks for, in Markdown |
| `task_sandbox` | The sandbox API's address, the task sandbox's id, and a sandbox key that works for that sandbox only |
| `model` | The recorded endpoint's address, the model's name, its context limit, and a key for this run |
| `limits` | The most turns, and the most seconds, that the agent may take |

The recorded endpoint is OpenAI-compatible. The agent sends the run's key to it as `Authorization: Bearer <api_key>`,
as OpenAI-compatible clients already do. The endpoint finds the run by its key, and checks the key against the address.
The key stops working when the run ends.

An unknown field is refused, so an agent never silently misses a part of the task. A task that fails its schema gets
the JSON-RPC error -32602, which names the failing field. No task is created, and the run ends with an agent failure.

## 7. Keys never reach a record

The task carries two keys: the sandbox key and the endpoint's key. The agent holds a third, `A2A_KEY`. Each one has a
prefix, so a recorder or a secret scanner can find it: `sbk_`, `rek_` and `a2ak_`.

- ACE asks for `"historyLength": 0` in the request's `configuration`. Then the stream's first event doesn't send ACE's
  own message back, with its keys.
- ACE removes every value with one of the three prefixes from what it records from the agent. That covers the stream,
  the artifacts, the command's output and the model's exchanges.
- The agent sends each key only in an `Authorization` header, to the address that it belongs to. It never writes a
  key in a status, an artifact, a log or a prompt.

## 8. Status

While it works, the agent streams status updates with the state `TASK_STATE_WORKING`. A status may carry a text message
about the agent's progress, such as "Running the existing tests". From M1 to M4, ACE acts only on changes of state, and
records the whole stream in the run's record. Later, M5 shows it live, and M7 reads it to explain failures.

## 9. The result

The task ends in one of A2A's final states:

| State | When | What it carries |
|---|---|---|
| `TASK_STATE_COMPLETED` | The agent finished, gave up, or reached a limit | One artifact, whose `data` part follows [`schemas/coding-result-1.json`](schemas/coding-result-1.json): an outcome (DONE, GAVE_UP or LIMIT_REACHED) and a summary |
| `TASK_STATE_FAILED` | Something went wrong in the agent | A status message that says what |
| `TASK_STATE_REJECTED` | The agent can't take the task, such as a profile version it doesn't know | A status message that says why |
| `TASK_STATE_CANCELED` | ACE cancelled the task | Nothing more |

An error is never a result: a task that went wrong ends FAILED. ACE records the summary, and never scores it.

## 10. Cancelling

ACE calls `CancelTask`. The agent reaches `TASK_STATE_CANCELED` within 30 seconds. If it doesn't, ACE kills its
command.

## 11. What version 1 leaves out

- **Questions:** a version 1 agent doesn't enter `TASK_STATE_INPUT_REQUIRED`. If it does, ACE cancels the task, and the
  run ends with an agent failure. A minor version adds answers in M5 (TK23).
- **Pausing:** A2A has no paused state, so version 1 has no pause. M5 decides how to pause (TK10).

## 12. Examples

The examples are what A2A sends, in its JSON-RPC binding. The build checks each `data` part against its schema.

| File | What it shows |
|---|---|
| [`examples/agent-card.json`](examples/agent-card.json) | An Agent Card that declares the profile, the binding and the key |
| [`examples/send-task.http`](examples/send-task.http) | ACE's whole HTTP request that starts the task, with its headers |
| [`examples/send-task.json`](examples/send-task.json) | The same request's body |
| [`examples/status-working.json`](examples/status-working.json) | A status update while the agent works |
| [`examples/result-artifact.json`](examples/result-artifact.json) | The artifact that holds the result |
| [`examples/status-completed.json`](examples/status-completed.json) | The final status |

`./gradlew build` runs those checks. It needs Java 21. The `agent-contract` jar holds the schemas, at the contract's
version.
