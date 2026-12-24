# A2A's JSON Schema, corrected

`a2a-1.0.json` is a corrected copy of A2A's JSON Schema for version 1.0. The contract's tests use it to check that
each example is valid A2A. `A2aSchemaCorrector`, beside the tests, made it from two inputs:

| Input | Where it comes from | Date | SHA-256 |
|---|---|---|---|
| A2A's published JSON Schema | `https://a2a-protocol.org/latest/spec/a2a.json` | last modified on 2026-12-15 | `1ead11c093cd0ea18d5a88f19a74107c887cffce2b6ca6988056066e7d933753` |
| A2A's proto | `specification/a2a.proto` in [a2aproject/A2A](https://github.com/a2aproject/A2A/blob/v1.0.0/specification/a2a.proto), at the tag v1.0.0 | 2026-03-12 | `4b74c0baa923ae0acb55474e548f1d6e5d3f83b80d757b65f8bf3e99a3c2257f` |

Both inputs are under the Apache License 2.0, as the A2A project is, and so is this copy.

## Why that published file

The website also serves a schema for v1.0.0 itself, but its 33 references point to files that don't exist. A2A's
build at v1.0.0 deleted each part's `$id` when it bundled them, and kept the references. A2A fixed that on 2026-08-17
(commit `2c3affc`), so the latest file's references resolve. Its 47 definitions match the v1.0.0 file in every field,
type and enum value (checked on 2026-12-24). Only the descriptions, the titles and the form of the references differ.

## The four corrections

A2A's generator doesn't read the proto's `google.api.field_behavior` marks, and writes no groups. So the published
file accepts `{}` as a message. The corrector closes four gaps:

| Correction | Count |
|---|---|
| Each message lists in `required` the fields that the proto marks REQUIRED, by their JSON names | 61 fields, in 28 definitions |
| Only JSON names: each `patternProperties` entry that accepts a proto name, such as `media_type`, goes | 73 entries, in 30 definitions |
| Enums accept only their names: the integer branch goes, with its number default | 3 enum fields |
| Each of the proto's `oneof` groups, such as a part's content, must have exactly one member | 5 groups |

A2A's JSON form requires JSON names and enum names, so the last three corrections remove forms that A2A forbids.

## How to rebuild it

Download both inputs, then run, from the repository's root:

```
./gradlew :coding-agent-contract:correctA2aSchema -Pa2aSchema=<a2a.json> -Pa2aProto=<a2a.proto>
```

The task writes `a2a-1.0.json` here, and prints the four counts. For a later A2A version, use that version's files,
and name the new copy for its version.
