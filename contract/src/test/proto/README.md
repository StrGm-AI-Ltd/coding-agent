# A2A's proto, for the envelope test

`a2a.proto` is A2A's normative definition, copied byte for byte from
[a2aproject/A2A](https://github.com/a2aproject/A2A/blob/v1.0.0/specification/a2a.proto) at the tag v1.0.0 (commit
`173695755607e884aa9acf8ce4feed90e32727a1`). Its SHA-256 is
`4b74c0baa923ae0acb55474e548f1d6e5d3f83b80d757b65f8bf3e99a3c2257f`. It's under the Apache License 2.0, as the A2A
project is.

The build compiles it for the tests only. `AgentContractTest` parses each example's A2A part with the classes it
generates, and refuses unknown fields and missing REQUIRED fields. A2A doesn't commit a JSON Schema of its own
(`specification/json/README.md` calls it "intentionally not committed"), so the proto is the source to check against.
