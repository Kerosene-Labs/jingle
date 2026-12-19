# Feature backlog

Use [open GitHub issues](https://github.com/Kerosene-Labs/jingle/issues?q=is%3Aissue+is%3Aopen) for current status and discussion. This index groups proposals by the behavior they enable. The [language reference](reference.md) documents what you can run.

## Where to start

- **Review a change.** Start with [request tests](https://github.com/Kerosene-Labs/jingle/issues/2) so the examples in the [agent walkthrough](../README.md#replay-the-change) can become repeatable assertions.
- **Understand a service.** Start with the [route inventory and impact analysis](analysis.md). Use its output to [compare contracts](https://github.com/Kerosene-Labs/jingle/issues/6) across revisions.
- **Work on language tooling.** Start with the [formatter](https://github.com/Kerosene-Labs/jingle/issues/1) and verify a second pass produces no changes.
- **Work on HTTPS.** Start with [bounded request reads](https://github.com/Kerosene-Labs/jingle/issues/17). Follow the [upstream workflow](contributing.md#upstream-frameworks) for general transport changes.

## How to use the index

Pick one issue and check its prerequisites on GitHub. A dash means the feature can be explored independently. The board ID connects each issue to an [implementation area](implementation.md#development-priorities). The board sets integration requirements for the whole area. The issue lists the narrower dependencies for its own examples and tests.

For a handoff, record the behavior you changed, the commands you ran and a case that should still fail. Keep new language behavior directly interpretable. Track progress on GitHub so the next contributor can see who is working on it.

## Review and tooling

| Issue | Board | Prerequisites |
| --- | --- | --- |
| [#1 Format Jingle files and check formatting without rewriting them](https://github.com/Kerosene-Labs/jingle/issues/1) | L3 | — |
| [#2 Run request examples as tests with jingle test](https://github.com/Kerosene-Labs/jingle/issues/2) | T1 | — |
| [#3 List routes, access rules and input types from a checked project](https://github.com/Kerosene-Labs/jingle/issues/3) | T1 | — |
| [#4 Suggest a repair for unknown names in checker diagnostics](https://github.com/Kerosene-Labs/jingle/issues/4) | L3c | [Implemented for unique one-edit matches](analysis.md#fix-a-diagnostic) |
| [#5 Explain which source lines produced an evaluated response](https://github.com/Kerosene-Labs/jingle/issues/5) | T1 | [#3](https://github.com/Kerosene-Labs/jingle/issues/3) |
| [#6 Compare two service contracts before merging a change](https://github.com/Kerosene-Labs/jingle/issues/6) | T1 | [#3](https://github.com/Kerosene-Labs/jingle/issues/3) |

## Language

| Issue | Board | Prerequisites |
| --- | --- | --- |
| [#7 Allow local values and branches inside typed functions](https://github.com/Kerosene-Labs/jingle/issues/7) | L3 | — |
| [#8 Add short-circuit Boolean operators and grouped expressions](https://github.com/Kerosene-Labs/jingle/issues/8) | L3 | — |
| [#9 Support optional query inputs with explicit defaults](https://github.com/Kerosene-Labs/jingle/issues/9) | L4 | — |
| [#10 Add exact Decimal values for monetary fields](https://github.com/Kerosene-Labs/jingle/issues/10) | L4 | — |
| [#11 Validate UUID, Timestamp and Email at input boundaries](https://github.com/Kerosene-Labs/jingle/issues/11) | L4 | — |
| [#12 Represent immutable lists and nested JSON responses](https://github.com/Kerosene-Labs/jingle/issues/12) | L4 | — |
| [#13 Check exhaustive matches for success and failure results](https://github.com/Kerosene-Labs/jingle/issues/13) | L4 | — |

## Models and operations

| Issue | Board | Prerequisites |
| --- | --- | --- |
| [#14 Interpret model fields, construction and pure methods](https://github.com/Kerosene-Labs/jingle/issues/14) | J1 | [#7](https://github.com/Kerosene-Labs/jingle/issues/7), [#10](https://github.com/Kerosene-Labs/jingle/issues/10), [#11](https://github.com/Kerosene-Labs/jingle/issues/11) |
| [#15 Expand first-party model declarations into inspectable operations](https://github.com/Kerosene-Labs/jingle/issues/15) | L4 | [#14](https://github.com/Kerosene-Labs/jingle/issues/14) |
| [#16 Bind explicitly declared library methods to interpreted calls](https://github.com/Kerosene-Labs/jingle/issues/16) | J1 | [#13](https://github.com/Kerosene-Labs/jingle/issues/13), [#14](https://github.com/Kerosene-Labs/jingle/issues/14) |

## HTTPS and access

| Issue | Board | Prerequisites |
| --- | --- | --- |
| [#17 Adopt bounded HTTP reads and request deadlines from Kindling](https://github.com/Kerosene-Labs/jingle/issues/17) | K1 | — |
| [#18 Support protocol errors, allowed methods and empty responses over HTTPS](https://github.com/Kerosene-Labs/jingle/issues/18) | K1 | — |
| [#19 Drain in-flight HTTPS requests during shutdown](https://github.com/Kerosene-Labs/jingle/issues/19) | K1 | — |
| [#20 Authorize endpoint actions before invoking application code](https://github.com/Kerosene-Labs/jingle/issues/20) | H2 | [#18](https://github.com/Kerosene-Labs/jingle/issues/18) |
| [#21 Bind typed JSON bodies for write endpoints](https://github.com/Kerosene-Labs/jingle/issues/21) | H2 | [#17](https://github.com/Kerosene-Labs/jingle/issues/17), [#18](https://github.com/Kerosene-Labs/jingle/issues/18) |
| [#22 Correlate requests and errors without logging sensitive values](https://github.com/Kerosene-Labs/jingle/issues/22) | H2 | — |
| [#39 Apply application-wide policies, lifecycle hooks, error handling and middleware across resources](https://github.com/Kerosene-Labs/jingle/issues/39) | H2 | — |

## Storage and REST

| Issue | Board | Prerequisites |
| --- | --- | --- |
| [#23 Map checked models to PostgreSQL and preview schema changes](https://github.com/Kerosene-Labs/jingle/issues/23) | D1 | [#15](https://github.com/Kerosene-Labs/jingle/issues/15) |
| [#24 Apply reviewed migrations explicitly and detect schema drift](https://github.com/Kerosene-Labs/jingle/issues/24) | D1 | [#23](https://github.com/Kerosene-Labs/jingle/issues/23) |
| [#25 Execute repository calls in bounded transactions](https://github.com/Kerosene-Labs/jingle/issues/25) | D2 | [#24](https://github.com/Kerosene-Labs/jingle/issues/24) |
| [#26 Serve authorized customer lookups by UUID](https://github.com/Kerosene-Labs/jingle/issues/26) | R1 | [#20](https://github.com/Kerosene-Labs/jingle/issues/20), [#25](https://github.com/Kerosene-Labs/jingle/issues/25), [#11](https://github.com/Kerosene-Labs/jingle/issues/11) |
| [#27 Page customer collections in a stable order](https://github.com/Kerosene-Labs/jingle/issues/27) | R1 | [#26](https://github.com/Kerosene-Labs/jingle/issues/26), [#9](https://github.com/Kerosene-Labs/jingle/issues/9), [#12](https://github.com/Kerosene-Labs/jingle/issues/12) |
| [#28 Create customers with server-owned identifiers and versions](https://github.com/Kerosene-Labs/jingle/issues/28) | R1 | [#26](https://github.com/Kerosene-Labs/jingle/issues/26), [#21](https://github.com/Kerosene-Labs/jingle/issues/21) |
| [#29 Protect customer replacement and deletion against stale versions](https://github.com/Kerosene-Labs/jingle/issues/29) | R1 | [#28](https://github.com/Kerosene-Labs/jingle/issues/28) |
| [#30 Declare belongs-to relationships with restricted deletes](https://github.com/Kerosene-Labs/jingle/issues/30) | D2 | [#25](https://github.com/Kerosene-Labs/jingle/issues/25) |

## Clients and management

| Issue | Board | Prerequisites |
| --- | --- | --- |
| [#31 Declare typed HTTP clients and response mappings](https://github.com/Kerosene-Labs/jingle/issues/31) | C1 | [#13](https://github.com/Kerosene-Labs/jingle/issues/13), [#14](https://github.com/Kerosene-Labs/jingle/issues/14) |
| [#32 Execute client requests through a shared OkHttp transport](https://github.com/Kerosene-Labs/jingle/issues/32) | C1 | [#31](https://github.com/Kerosene-Labs/jingle/issues/31) |
| [#33 Handle upstream ratings failures in an authorized endpoint](https://github.com/Kerosene-Labs/jingle/issues/33) | R2 | [#32](https://github.com/Kerosene-Labs/jingle/issues/32), [#20](https://github.com/Kerosene-Labs/jingle/issues/20), [#26](https://github.com/Kerosene-Labs/jingle/issues/26) |
| [#34 Browse an allowlisted customer directory in a read-only management view](https://github.com/Kerosene-Labs/jingle/issues/34) | U1 | [#27](https://github.com/Kerosene-Labs/jingle/issues/27), [#29](https://github.com/Kerosene-Labs/jingle/issues/29) |

## Delivery and verification

| Issue | Board | Prerequisites |
| --- | --- | --- |
| [#35 Run the packaged Jingle CLI outside a source checkout](https://github.com/Kerosene-Labs/jingle/issues/35) | T1 | — |
| [#36 Exercise the customer directory from a clean installation through recovery](https://github.com/Kerosene-Labs/jingle/issues/36) | V1 | [#2](https://github.com/Kerosene-Labs/jingle/issues/2), [#19](https://github.com/Kerosene-Labs/jingle/issues/19), [#22](https://github.com/Kerosene-Labs/jingle/issues/22), [#30](https://github.com/Kerosene-Labs/jingle/issues/30), [#33](https://github.com/Kerosene-Labs/jingle/issues/33), [#34](https://github.com/Kerosene-Labs/jingle/issues/34), [#35](https://github.com/Kerosene-Labs/jingle/issues/35) |
| [#37 Publish a reproducible service review exercise for agents and humans](https://github.com/Kerosene-Labs/jingle/issues/37) | V2 | [#36](https://github.com/Kerosene-Labs/jingle/issues/36) |
| [#38 Verify distribution integrity and document upgrade and rollback steps](https://github.com/Kerosene-Labs/jingle/issues/38) | V2 | [#36](https://github.com/Kerosene-Labs/jingle/issues/36) |
