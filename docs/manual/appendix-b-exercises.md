# Appendix B — Exercises and suggested answers

[Contents](README.md) · [Previous: Desk reference](appendix-a-reference.md)

The purpose of these exercises is active recall. Read the question, write your own answer, inspect the actual Jingle source and only then consult the suggested answer. Use scratch copies and disposable databases for every modification. Do not copy an answer into deployed code without checking it.

## B.1 Foundations and project structure

**Exercise 1.** Describe the difference between a Jingle resource with explicit endpoints and a persistent resource. Find both in the repository.

Suggested answer: an ordinary resource declares its own operation behavior; a persistent resource declares a record schema and licenses generated CRUD operations through access rules. The Catalog report and Directory Customer are examples. Web visibility is separate from persistence and permissions.

**Exercise 2.** Given the definition in `resources/sales/deals/deal.jgl`, predict the prefix for a Deal endpoint whose relative path is `/tools/quote`.

Suggested answer: `/api/sales/deals/tools/quote`. Verify by reading the CRM and evaluating a valid request.

**Exercise 3.** In a copied Catalog example, remove the helper import from the report source. Predict the diagnostic. Repair it manually.

Suggested answer: the helper name ceases to be visible to that file; JGL108 can provide the canonical import. Restore the import and check again. Mere physical proximity in the directory does not grant name visibility.

## B.2 Expressions, decisions and failure

**Exercise 4.** Explain why the greeting endpoint accepts `visits=0` as a decoded Number but returns an error.

Suggested answer: type correctness is distinct from a business rule. Zero is a valid Number, but the application rejects nonpositive visits. For a query value of `two`, decoding fails instead, before the business branch.

**Exercise 5.** Trace `(7 times 1000) divided by 100` and explain the kind of result. What happens when multiplying numbers outside the signed 64-bit range?

Suggested answer: 70, an integer Number. Arithmetic is checked and overflow fails; no silent wrapping or implicit promotion to floating point. Ensure intermediate values fit as well as the final result.

**Exercise 6.** Write by hand a helper with a Number parameter that returns "standard" for a count below 10, and "bulk" otherwise. Put it in an appropriate scratch resource or helper file and verify with the checker.

One suggested solution:

```jingle
function category returns Text
    accepts count as Number
    if count is less than 10
        return "standard"
    else
        return "bulk"
```

Test where count equals 9 and 10 using a small calling endpoint. The type checker verifies the return types, not whether the threshold is the correct business policy.

**Exercise 7.** What does Optional add that an empty Text string cannot express? Where does the CRM use it?

Suggested answer: an explicit present or absent alternative, with corresponding match branches. Stage guidance can be absent for a stage with no active guidance; returning empty text would obscure the distinction between absence and present-but-empty content.

**Exercise 8.** Read Numbers and identify the Java failure alternative. Predict valid and invalid results without running it, then test.

Suggested answer: a valid numeric string is parsed; failed parsing is translated through the named Java exception mapping and handled by the failure arm. Check the precise success and error responses in the source. An unexpected Java exception is not equivalent to a declared failure.

## B.3 Persistence, access and operations

**Exercise 9.** Design a test for an order's customer relationship using the Directory schema.

Suggested answer: initialize scratch storage, create a Customer, create an Order referencing it, and try a nonexistent UUID. Attempt parent deletion while the relationship exists. Inspect the response and remaining records after each operation. Test over HTTP for actual permission behavior.

**Exercise 10.** A developer adds `web` to an otherwise protected resource. Can an anonymous caller read the records now?

Suggested answer: no; `web` controls generated-console participation. Permissions remain defined by the endpoint or persistent access policy. Prove the boundary using an anonymous HTTP request, not eval.

**Exercise 11.** Suppose a colleague proposes replacing an optional field with a required one. What is your review plan?

Suggested answer: inspect existing missing values, run the schema sync plan on a safe copy, design explicit migration and recovery if unsupported, back up, test restore, and validate application compatibility before approval. A source check alone proves none of those data conditions.

**Exercise 12.** Why does an admin-only request return a response under eval when ordinary HTTP users should not be allowed?

Suggested answer: the evaluator uses a trusted CLI principal. Real access verification requires signing in as the ordinary user, issuing the actual request over HTTPS and observing permission denial. Compare with an administrator and a disposable record.

**Exercise 13.** A job runs daily at "08:00". What happens when the service is stopped? What if two instances run concurrently?

Suggested answer: the time is UTC, and the scheduler is process-local. A stopped service cannot be assumed to catch up; multiple instances can trigger their own jobs. The per-job overlap guard is local, not a distributed exactly-once guarantee.

## B.4 Review workshop

**Exercise 14.** Trace the CRM quote function without using an assistant. Add the threshold from the capstone and test both sides of each changed boundary. Explain the result to another developer.

Suggested answer: place the 50-seat/15% check below the 100-seat/20% check and above the 25-seat/10% check. A descending order avoids inadvertently capturing 100-seat orders in the 50-seat branch. Run original and new cases. The helper change propagates to the quote endpoint; no persisted field changes.

**Exercise 15.** An assistant proposes a patch that changes a helper, a field type, and an access block. What evidence do you request?

Suggested answer: a source-grounded statement of the intended business change, call and route impact, before/after schema plans, data recovery and compatibility, explicit permission changes and HTTP tests, checker and formatting results, and concrete boundary cases. Review external Java effects and explain uncertainty separately.

**Exercise 16.** Choose a resource and prepare a five-minute demonstration for someone who has never coded. Read its declarations together and show a valid and invalid request in the console. Ask the person to predict who can change the record.

Suggested answer: success is measured by the person's ability to explain the actual behavior and identify ambiguity, not by how quickly the demonstration runs. Record misunderstandings and discover whether clearer names, types, rules, documentation or framework behavior can help.

## B.5 Personal practice plan

- **First session:** type and check a small helper and endpoint manually. Intentionally induce one syntax error and one type error.
- **Second session:** create a persistent resource in a scratch project. Test a default, unique field and missing relationship.
- **Third session:** use two accounts and exercise the permission boundary over HTTPS.
- **Fourth session:** study an existing route, change one rule by hand and record predicted versus observed outcomes.
- **Fifth session:** trace the rule with semantic tooling and complete the capstone review.

Repeat individual exercises until the syntax and execution model become familiar. Keep notes on what you did not understand, then use the reference and source to resolve those questions. The aim is to own the decisions, not to memorize every keyword immediately.

[Return to the table of contents](README.md)
