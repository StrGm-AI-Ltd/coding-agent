# The agent contract, version 1.0.0

This page says how ACE gives a coding agent a task, follows its work, and gets its result. Any agent can follow it,
in any language: ACE's own coding agent, and an agent that a harness developer brings.

The contract is a profile of [A2A](https://a2a-protocol.org), version 1.0. It doesn't change A2A. It says which parts
of A2A an agent uses, and what ACE puts in them. ACE is the A2A client, and the agent is the A2A server.

ACE still measures everything itself, at its recorded endpoint and in the task's sandbox. It never takes an agent's own
report as a measurement.

ACE is one client of the agent. From M2, a coding factory's orchestrator calls the agent too (AD7), so "the client"
means any caller. Where a rule is ACE's alone, this page names ACE.

## 1. The agent declares the profile

The agent's Agent Card lists this extension in `capabilities.extensions`, with `required: true`:

```
tag:strgm-ai.com,2026:coding-agent-contract:1
```

The URI's last part is the contract's major version. ACE refuses an agent whose card doesn't declare it.

## 2. Versions

The URI carries the major version. Minor versions add to it without breaking older agents. Both sides negotiate the
minor version that they use:

- The card lists the minor versions that the agent supports, in the extension's `params`: `{"versions": ["1.0"]}`.
- The client uses the highest version that both sides support. It names that version in the message's `metadata`,
  under the profile's URI: `{"version": "1.0"}`.
- Each side sends a field, a state or an outcome only in a version that the other side declared.
- The card's `params.versions` is a list of `1.n` strings that shares at least one version with ACE. Otherwise the
  run fails before ACE sends the task.
- Versions compare by number, so 1.10 is higher than 1.9. An agent that supports 1.n supports every lower 1.m.
- A message without a version means 1.0.
- The schemas carry the minor version in their names, such as `coding-task-1.0.json`.
- The task's schema refuses unknown fields. The result's schema accepts them, and ACE records an unknown outcome as it
  is.
- ACE records the version in the run.
- A patch version, such as 1.0.1, changes only this page's text and the examples.

## 3. The binding and the headers

Every agent supports A2A's JSON-RPC binding, with `protocolVersion` 1.0. Other bindings are optional, and ACE doesn't
use them. A2A's README
lists five SDKs at v1.0.0: Python, Go, JavaScript, Java and .NET. The Java SDK's client speaks JSON-RPC.

The addresses use plain `http`, because the traffic never leaves the host machine. A2A requires TLS in production (its
section 7.1). If a later milestone moves an address off the host, that address needs TLS.

The client sends three HTTP headers with every request:

| Header | Value | Why |
|---|---|---|
| `A2A-Version` | `1.0` | A2A reads a request without it as version 0.3 |
| `A2A-Extensions` | `tag:strgm-ai.com,2026:coding-agent-contract:1` | It switches the profile on. An agent whose card marks the extension `required` refuses a request without it |
| `Authorization` | `Bearer <A2A_KEY>` | Section 6 |

The client also lists the URI in its message's `extensions`, so the message says which profile its content follows.
[`examples/send-task.http`](examples/send-task.http) shows one whole request.

## 4. How ACE starts the agent

The agent comes as an image. An image's entry point is the program that the image starts by default. The sandbox
doesn't run it, so the image says how to start the agent, in a label. The label's value is a JSON list: the program,
then its arguments. No shell reads it.

```dockerfile
LABEL com.strgm-ai.agent.command='["java", "-jar", "/agent/coding-agent.jar"]'
```

ACE reads the label from the sandbox API. It reads the label of the exact image that the sandbox runs, named by its
digest: the hash that names one version of an image. The value must be a JSON list of one or more strings. It holds at
most 65,536 characters in all, the sandbox API's limit for a label's value. Each string must also be within the sandbox
API's limits for a command. Anything else ends the run with an agent failure, and the failure detail says so. The label
gives the image's author no new power, since that author already controls everything that the sandbox runs.

ACE starts that command in the agent's own sandbox, with three environment variables:

| Variable | What it holds |
|---|---|
| `A2A_PORT` | The port where the agent's A2A server listens, inside its sandbox |
| `A2A_URL` | The address where ACE reaches the agent's JSON-RPC endpoint, such as `http://127.0.0.1:49213/a2a` |
| `A2A_KEY` | The key that the client sends with every request (section 6) |

The agent serves JSON-RPC at the path `/a2a`, on `A2A_PORT`, on all of its sandbox's network interfaces. ACE asks for
`A2A_PORT` as the sandbox's inbound port: the one port of the sandbox that the host machine reaches. The sandbox service
opens a port on the host's loopback address, which leads to it. Only programs on the same machine can use that address,
127.0.0.1. The service chooses the port number on the host, so the agent can't know it. That's why ACE passes `A2A_URL`.

The agent's own sandbox reaches only the recorded endpoint and the sandbox API, and every other connection is refused.
Through the task sandbox's commands, the agent also reaches the hosts on that sandbox's allowlist (the hosts that it
may reach). So confidential work needs that allowlist closed too.

## 5. When the agent is ready

ACE reads `/.well-known/agent-card.json` at the sandbox's inbound address until it answers, for at most 60 seconds. ACE
reads the card with its own client: it follows no redirect, and refuses a card over 64 KiB. The Java SDK's card
reader follows a redirect and has no size limit, so ACE doesn't use it. Then ACE checks the card:

- the profile, as section 1 says;
- a JSON-RPC interface whose `url` is exactly `A2A_URL`. Any other interface must have `A2A_URL`'s scheme, host and
  port. ACE refuses any other card;
- streaming, and the key's scheme, as section 6 says.

**ACE never uses an address from the card.** It builds its client on `A2A_URL`, and calls only the sandbox's inbound
address. A hostile card could otherwise send ACE's task and keys anywhere. For example, the A2A Java SDK uses the first
JSON-RPC interface on a card, so a card with two could choose the address.

Last, ACE sends two probes, both `GetTask` for a random id, so neither starts any work. The first has no key, and the
second has a wrong key of the right form. ACE refuses an agent that doesn't answer both with 401. If the agent fails
one of these steps, or isn't ready in time, the run ends with an agent failure. The failure detail says which step.

## 6. The agent's key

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

## 7. The task

The client calls `SendStreamingMessage` with one message. The message has one `data` part, of the media type
`application/json`. Its content follows [`schemas/coding-task-1.0.json`](schemas/coding-task-1.0.json):

| Field | What it holds |
|---|---|
| `correlation_id` | The client's id for the task, which the agent may write in its logs. ACE sends its run's id |
| `statement` | What the task asks for, in Markdown |
| `task_sandbox` | The sandbox API's address, the task sandbox's id, and a sandbox key that works for that sandbox only |
| `model` | The recorded endpoint's address, the model's name, its context limit, and a key for this run |
| `limits` | The most turns, and the most seconds, that the agent may take |

The recorded endpoint is OpenAI-compatible. The agent sends the run's key to it as `Authorization: Bearer <api_key>`,
as OpenAI-compatible clients already do. The endpoint finds the run by its key, and checks the key against the address.
The key works only while the run is RUNNING. It stops other programs from using the run's model, but not programs in
the agent's own sandbox, which can read the task.

The schema gives each field a description, an example and its limits, with the reason for each limit. An unknown field
is refused, so an agent never silently misses a part of the task. A task that fails its schema gets the JSON-RPC error
-32602, which names the failing field, never its value. No task is created, and the run ends with an agent failure.

## 8. Keys never reach a record

The task carries two keys: the sandbox key and the endpoint's key. The agent holds a third, `A2A_KEY`. Each one has a
prefix, so a recorder or a secret scanner can find it: `sbk_`, `rek_` and `a2ak_`.

- ACE asks for `"historyLength": 0` in the request's `configuration`. Then the stream's first event doesn't send ACE's
  own message back, with its keys.
- `historyLength` doesn't trim the replies to `SubscribeToTask` and `CancelTask`. So ACE drops its own message, found
  by its `messageId`, from every task that it receives.
- The recorded endpoint removes the `Authorization` header before it records an exchange.
- ACE removes the three exact keys that it issued from every string that it records, and uses the prefixes as a backup.
  That covers every event, reply and error from the agent, the artifacts, the command's output, the model's exchanges,
  and ACE's own failure detail.
- The agent sends each key only in an `Authorization` header, to the address that it belongs to. It never writes a
  key in a status, an artifact, a log or a prompt.

## 9. Limits

**Turns.** A turn is one request that the agent sends to a model through the recorded endpoint, failed requests
included. A request for the list of models isn't a turn. The endpoint counts the turns, so it counts every agent's turns
the same way. After the last turn, the endpoint refuses every request to a model. A refused request reaches no model,
so it isn't a turn. The agent then ends its task with LIMIT_REACHED (section 11). ACE's API defines the refusal's error
([#758](https://github.com/StrGm-AI-Ltd/agentic-coding-evaluation/issues/758)).

**Time.** The agent's deadline is the moment when ACE sends the task, plus `time_limit_seconds`. Every other limit
counts from that one moment:

1. At the agent's deadline, the agent has 30 seconds more to end its task with LIMIT_REACHED and its summary.
2. After those 30 seconds, ACE calls `CancelTask`.
3. If the task hasn't ended 30 seconds later, ACE kills the agent's command, and the run fails with TIME_LIMIT. A task
   that ends CANCELED after that cancel gives TIME_LIMIT too.

The agent's command, and both sandboxes, live at least until the agent's deadline plus 60 seconds. They start earlier,
so ACE sets each one's limit from that moment, not as a plain duration. The sandbox key expires then too. That's why
`time_limit_seconds` is at most 172,680: the sandbox API's longest command, 172,800 seconds, less two margins. The
first is 60 seconds of waiting for the card, and the second is the 60 seconds after the deadline.

## 10. Status

While it works, the agent streams status updates with the state `TASK_STATE_WORKING`. A status may carry a text message
about the agent's progress, such as "Running the existing tests". From M1 to M4, ACE acts only on changes of state, and
records the whole stream in the run's record. Later, M5 shows it live, and M7 reads it to explain failures. From M2, the
stream's form is a promise to every client, such as an orchestrator (AD7).

**What ACE records.** A status message carries only `text` parts, of at most 4,000 characters in all. A character is a
Unicode code point. From a status message that breaks this rule, ACE keeps the text parts, cut to 4,000 characters,
and marks the record. ACE records at most 1 MiB from an agent's stream in each run. Past that, ACE keeps only the
changes of state, and marks the record as cut. The run doesn't fail, so its work is still scored.

**What ACE reads.** A stream event is at most 1 MiB, a reply at most 4 MiB, and an error at most 64 KiB. Past a
limit, ACE stops reading, and the run fails with an agent failure. ACE reconnects at most 5 times in a run, after 1,
2, 4, 8 and 16 seconds.

**Everything that the agent sends is untrusted:** the card, every event, every reply and every error. A model writes
the status messages and the summary, and the scored agent may have a reason to mislead whoever reads them. So:

- ACE never fetches a `url` part, and never fetches or shows a URL from the card.
- ACE never uses a name or a file name from the agent as a path.
- ACE serves a `raw` part only as a download, with `Content-Disposition: attachment` and
  `X-Content-Type-Options: nosniff`, or as plain text.
- ACE shows the agent's text as plain text, never as Markdown or HTML.
- ACE's logs hold ids, states, lengths and the "cut" mark, never the agent's text. A string from the agent that must
  reach a log escapes Unicode's control, format and separator characters, so it can't fake a log line.
- In M7, a model reads the stream only as marked-off data. That model never sets a score or a failure mode alone.

## 11. The result

The task ends in one of A2A's final states:

| State | When | What it carries |
|---|---|---|
| `TASK_STATE_COMPLETED` | The agent believes that the task is done | The result artifact, with the outcome DONE and a summary |
| `TASK_STATE_REJECTED` | The agent gave up, or reached a limit | The result artifact, with the outcome GAVE_UP or LIMIT_REACHED and a summary |
| `TASK_STATE_REJECTED` | The agent refuses the task at the start, such as for a version that it doesn't support | No artifact. A status message says why |
| `TASK_STATE_FAILED` | Something went wrong in the agent | A status message says what |
| `TASK_STATE_CANCELED` | ACE cancelled the task | Nothing more |

A2A defines COMPLETED as "finished successfully", so only DONE ends it. A client that knows only A2A then reads each
state right. An error is never a result: a task that went wrong ends FAILED.

**ACE scores only one valid result that matches its state:** COMPLETED with DONE, or REJECTED with GAVE_UP or
LIMIT_REACHED. Every other end fails the run with an agent failure, and ACE records what it got. Examples: no result,
or a result that fails its schema. A state and an outcome that disagree, or an outcome that the agreed version doesn't
define. Two results, a result in chunks, or a result after the final status. ACE records the agent's summary, and
never scores it.

**The run's cause comes from ACE's own evidence,** whatever the agent's end. The causes come in this order:

1. SERVING_FAILURE: the recorded endpoint saw the model server crash, run out of memory or restart (TK54). One exchange
   that ended with an error isn't enough.
2. SANDBOX_FAILURE: a sandbox ended FAILED, or the agent's command was LOST. One exception: the agent's sandbox
   failed with `IMAGE_LABELS_TOO_LARGE`. Then the agent image's author is at fault, so the run fails with AGENT_FAILURE.
   On the task sandbox, whose image comes with the scenario, that reason stays a SANDBOX_FAILURE.
3. ACE_FAILURE: ACE itself failed, for example when a sandbox stopped because its lease lapsed.
4. TIME_LIMIT, as section 9 says.
5. AGENT_FAILURE: the agent failed, as this page says.

So a run whose model server crashed isn't scored, even if the agent then reported GAVE_UP.

**The result artifact** is the artifact whose `extensions` holds the profile's URI. Its one `data` part follows
[`schemas/coding-result-1.0.json`](schemas/coding-result-1.0.json). It comes whole, in one event, with
`lastChunk: true`, before the final status. The agent may send other artifacts. ACE records them, and doesn't read them
in version 1.0.

## 12. Every state and reply

The agent answers `SendStreamingMessage` with a task. The stream's first event is that task, and ACE stores the task's
id from it ([`examples/task-created.json`](examples/task-created.json)). Then:

| What ACE sees | What ACE does |
|---|---|
| A reply with only a message, and no task | The run fails with an agent failure |
| `TASK_STATE_SUBMITTED` or `TASK_STATE_WORKING` | Waits. No other state may come before the end |
| `TASK_STATE_INPUT_REQUIRED` or `TASK_STATE_AUTH_REQUIRED`, where a task waits for input | Cancels the task. The run fails with an agent failure |
| `TASK_STATE_UNSPECIFIED`, or a state that ACE doesn't know | Cancels the task. The run fails with an agent failure |
| A final state | Ends the run, as section 11 says. The first final state wins |
| Anything after a final state | Ignores it |
| The agent's command ends by itself, at any time | The run fails with an agent failure, unless section 11's evidence names another cause |
| The stream closes before a final state | Section 14 |

## 13. Cancelling, and the end of the keys

ACE calls `CancelTask`, and the agent reaches `TASK_STATE_CANCELED` within 30 seconds. If it doesn't, ACE kills its
command. If the cancel gets `TaskNotCancelableError`, the task has already ended. ACE then reads it with `GetTask`, and
keeps its final state.

When ACE cancels the task, it revokes the sandbox key and the endpoint key at once. At any end of the agent, ACE stops
both sandboxes, which ends every process in them and revokes their keys. Then it takes the workspace from the stopped
task sandbox. So neither the agent nor a command that it started can change the workspace after its end. ACE also issues
the sandbox key with an expiry at the agent's deadline plus 60 seconds.

## 14. Recovery

A stream can break. So:

- ACE stores the message's `messageId` before it sends the task. The agent treats a repeated `messageId` as the same
  task. It streams that task again, from its current state, and never starts a second task. A2A leaves this optional,
  and this profile makes it a duty.
- The agent keeps every task, with its status messages and artifacts, readable through `GetTask` until its command
  ends. A closed stream never cancels a task.
- **The agent's command keeps running after its task's final state,** and keeps answering `GetTask`, until the client
  ends it. ACE ends the command after it stores the final state and the result. So a command that ends by itself is
  always an agent failure, unless section 11's evidence names another cause.
- The agent keeps every status message in the task's history, in order.
- After a lost stream, ACE asks the sandbox API about the agent's command, then acts:

| What ACE knows | What ACE does |
|---|---|
| The agent's command has ended | The run fails, with section 11's cause |
| No task id is stored yet | Sends the same message again, with the stored `messageId` |
| A task id is stored | `SubscribeToTask`. Its first event is a snapshot of the task, as A2A requires |
| `SubscribeToTask` answers `UnsupportedOperationError` | The task has ended, so ACE reads it with `GetTask` |
| The agent answers `TaskNotFoundError` | The run fails with an agent failure |

ACE fills a gap in the status messages from `GetTask`'s history, and removes its own message's keys there. When it
can't fill a gap, it marks the record. Every agent supports `SendStreamingMessage`, `GetTask`, `CancelTask` and
`SubscribeToTask`.

**A restart of ACE:** in M1, it fails the runs in flight, with ACE_FAILURE. Recovery after a restart comes in M5 (TK10,
TK51), when ACE keeps `A2A_KEY` encrypted. The agent's duties don't change for it. Recovery after a lost stream works
in M1, because ACE still holds the key.

## 15. What version 1.0 leaves out

- **Questions:** a version 1.0 agent doesn't ask questions (section 12). A minor version adds answers in M5 (TK23).
- **Pausing:** A2A has no paused state, so version 1.0 has no pause. M5 decides how to pause (TK10). M14 then lets an
  operator change a paused job's next tasks (HD23).

## 16. Examples

The examples are what A2A sends, in its JSON-RPC binding. The build checks each one, as the end of this section
says.

| File | What it shows |
|---|---|
| [`examples/agent-card.json`](examples/agent-card.json) | An Agent Card that declares the profile, the binding and the key |
| [`examples/send-task.http`](examples/send-task.http) | ACE's whole HTTP request that starts the task, with its headers |
| [`examples/task-created.json`](examples/task-created.json) | The stream's first event: the task |
| [`examples/status-working.json`](examples/status-working.json) | A status update while the agent works |
| [`examples/result-artifact.json`](examples/result-artifact.json) | The artifact that holds the result |
| [`examples/status-completed.json`](examples/status-completed.json) | The final status |
| [`examples/result-gave-up.json`](examples/result-gave-up.json) | The result of an agent that gave up |
| [`examples/status-rejected.json`](examples/status-rejected.json) | The final status after GAVE_UP |

`./gradlew build` checks every example. It checks each `data` part against its schema. It checks each A2A part
against a corrected copy of A2A 1.0's JSON Schema, kept in [`src/test/resources/a2a`](src/test/resources/a2a) with
the reasons for each correction. It needs Java 21. The `coding-agent-contract` jar
holds this page, the schemas and the examples, at the contract's version, which comes from this page's title.
